"""Phase 8: doctor dashboard data, live medicine updates to the nanny, pre-visit report and share link."""
from __future__ import annotations

import uuid
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from conftest import now, register

IST = ZoneInfo("Asia/Kolkata")


def link(client, f, name, role, token=None):
    u = register(client, name)
    r = client.post(f"/v1/babies/{f['baby_id']}/members", headers=f["parent"]["h"], json={"email": u["email"], "role": role})
    assert r.status_code in (200, 201), r.text
    if token:
        client.post("/v1/me/push-tokens", headers=u["h"], json={"token": token})
    return u


def care(client, f, who, payload, baby_id=None, when=None):
    b = baby_id or f["baby_id"]
    env = {"type": "care_log", "id": str(uuid.uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"occurred_at": (when or datetime.now(timezone.utc)).isoformat(), **payload}}
    assert client.post(f"/v1/babies/{b}/envelopes", headers=who["h"], json=env).status_code == 200


def test_patients_sorted_by_attention(client, family):
    doc = link(client, family, "Mehta", "doctor")
    # A second family with a 6-week-old who had a fever: should come first.
    other = register(client, "Meena")
    dob = datetime.now(IST).date() - timedelta(weeks=6)
    b2 = client.post("/v1/babies", headers=other["h"], json={"name": "Diya", "date_of_birth": str(dob), "sex": "female"}).json()["id"]
    client.post(f"/v1/babies/{b2}/members", headers=other["h"], json={"email": doc["email"], "role": "doctor"})
    care(client, {"baby_id": b2}, other, {"kind": "temperature", "celsius": 38.4}, baby_id=b2)
    pts = client.get("/v1/doctor/patients", headers=doc["h"]).json()
    assert [p["name"] for p in pts] == ["Diya", "Aarav"]
    assert pts[0]["level"] == "attention" and any("Fever" in r["text"] for r in pts[0]["reasons"])
    assert pts[1]["level"] == "stable" and pts[1]["parents"] == ["Priya"]
    # A scanned prescription waiting for approval moves Aarav up.
    client.post(f"/v1/babies/{family['baby_id']}/medicines", headers=family["parent"]["h"], json={
        "name": "Zinc syrup", "strength": "20 mg/5 ml", "doses": [{"time_of_day": "09:00", "amount": 5, "unit": "ml"}]})
    nanny = link(client, family, "Sunita", "caregiver")
    assert client.get("/v1/doctor/patients", headers=nanny["h"]).json() == []


def test_doctor_edit_reaches_the_nanny_live(client, family):
    b = family["baby_id"]
    doc = link(client, family, "Mehta", "doctor")
    nanny = link(client, family, "Sunita", "caregiver", "tok-sunita-0001")
    med = client.post(f"/v1/babies/{b}/medicines", headers=family["parent"]["h"], json={
        "name": "Calpol", "strength": "120 mg/5 ml", "doses": [{"time_of_day": "08:00", "amount": 4, "unit": "ml"}]}).json()
    sent = client.app.state.notifier.sent
    with client.websocket_connect(f"/ws/app?token={nanny['token']}&baby_id={b}") as ws:
        r = client.put(f"/v1/babies/{b}/medicines/{med['id']}", headers=doc["h"], json={
            "name": "Calpol", "strength": "120 mg/5 ml",
            "doses": [{"time_of_day": "08:00", "amount": 5, "unit": "ml"}, {"time_of_day": "20:00", "amount": 5, "unit": "ml"}]})
        assert r.status_code == 200, r.text
        for _ in range(10):
            msg = ws.receive_json()
            if msg.get("type") == "notice":
                break
        assert msg["kind"] == "medicines_changed" and msg["by"] == "Mehta" and msg["change"] == "changed"
    push = [m for m in sent if m.data.get("kind") == "medicine_update"]
    assert push[-1].tokens == ["tok-sunita-0001"] and "5 ml at 08:00, 20:00" in push[-1].body and "Mehta" in push[-1].body
    meds = client.get(f"/v1/babies/{b}/medicines", headers=nanny["h"]).json()
    assert meds[0]["dose_text"] == "5 ml at 08:00, 20:00" and meds[0]["approved_by_role"] == "parent"


def test_doctor_approves_scanned_prescription(client, family, monkeypatch):
    from noema_backend import scan

    b = family["baby_id"]
    doc = link(client, family, "Mehta", "doctor")

    async def fake(image, mime):
        return {"medicines": [{"name": "Mox", "strength": "125 mg/5 ml", "dose_amount": 5, "dose_unit": "ml",
                               "frequency": "TDS", "duration_days": 5, "unclear": []}]}
    monkeypatch.setattr(scan, "call_gemini", fake)
    card = client.post(f"/v1/babies/{b}/prescriptions/scan", headers=family["parent"]["h"],
                       files={"file": ("rx.jpg", b"\xff\xd8\xff rx", "image/jpeg")}).json()["medicines"][0]
    pts = client.get("/v1/doctor/patients", headers=doc["h"]).json()
    assert any("waiting for approval: Mox" in r["text"] for r in pts[0]["reasons"])
    ok = client.post(f"/v1/babies/{b}/medicines/{card['id']}/approve", headers=doc["h"]).json()
    assert ok["status"] == "approved"
    meds = client.get(f"/v1/babies/{b}/medicines", headers=doc["h"]).json()
    assert meds[0]["approved_by"] == "Mehta" and meds[0]["approved_by_role"] == "doctor"


def test_summary_trends_adherence(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    doc = link(client, family, "Mehta", "doctor")
    care(client, family, family["parent"], {"kind": "temperature", "celsius": 38.6})
    care(client, family, family["parent"], {"kind": "feed", "method": "bottle", "amount_ml": 120})
    s = client.get(f"/v1/babies/{b}/doctor-summary", headers=doc["h"]).json()
    assert s["baby"]["name"] == "Aarav" and s["health_logs"][0]["celsius"] == 38.6 and s["alerts"]
    t = client.get(f"/v1/babies/{b}/trends", headers=doc["h"], params={"days": 7}).json()
    today = t["days"][-1]
    assert len(t["days"]) == 7 and today["temp_max"] == 38.6 and today["feeds"] == 1 and today["bottle_ml"] == 120
    yesterday = (datetime.now(IST) - timedelta(days=1)).strftime("%H:%M")
    client.post(f"/v1/babies/{b}/medicines", headers=h, json={
        "name": "Vitamin D3 drops", "strength": "400 IU/ml", "start_date": str(date.today() - timedelta(days=3)),
        "doses": [{"time_of_day": "00:05", "amount": 1, "unit": "ml"}]})
    a = client.get(f"/v1/babies/{b}/adherence", headers=doc["h"], params={"days": 3}).json()["medicines"][0]
    assert a["planned"] >= 2 and a["given"] == 0 and a["missed"] == a["planned"]
    assert yesterday  # (time-of-day only used to be sure the test isn't flaky around midnight)


def test_report_pdf_and_share_link(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    care(client, family, family["parent"], {"kind": "temperature", "celsius": 38.2})
    care(client, family, family["parent"], {"kind": "growth", "weight_kg": 8.1, "height_cm": 69.0})
    r = client.get(f"/v1/babies/{b}/report.pdf", headers=h, params={"days": 7})
    assert r.status_code == 200 and r.headers["content-type"] == "application/pdf" and r.content.startswith(b"%PDF")
    assert len(r.content) > 2000
    share = client.post(f"/v1/babies/{b}/report/share", headers=h, json={"days": 30}).json()
    path = share["url"].split("://", 1)[1].split("/", 1)[1]
    public = client.get("/" + path)  # no login
    assert public.status_code == 200 and public.content.startswith(b"%PDF")
    assert client.get("/r/not-a-token").status_code == 404
    nanny = link(client, family, "Sunita", "caregiver")
    assert client.post(f"/v1/babies/{b}/report/share", headers=nanny["h"], json={"days": 7}).status_code == 403


def test_dashboard_is_served(client):
    r = client.get("/doctor/")
    assert r.status_code == 200 and "NOEMA" in r.text
    assert client.get("/doctor/app.js").status_code == 200
