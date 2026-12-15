"""Phase 6: medicines (dose check, scan, reminders, dose proof, missed doses), fever and
symptoms, vaccines, growth, milestones and the emergency card."""
from __future__ import annotations

import asyncio
import uuid
from datetime import date, datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest
from conftest import now, reading, register

from noema_backend import dosecheck, medicines, scan, vaccines
from noema_backend.db import get_database
from noema_backend.growth import percentile, z_score
from noema_backend.ingest import Fanout

IST = ZoneInfo("Asia/Kolkata")


def nanny(client, f):
    n = register(client, "Sunita")
    client.post(f"/v1/babies/{f['baby_id']}/members", headers=f["parent"]["h"], json={"email": n["email"], "role": "caregiver"})
    client.post("/v1/me/push-tokens", headers=n["h"], json={"token": "tok-sunita-0001"})
    client.post("/v1/me/push-tokens", headers=f["parent"]["h"], json={"token": "tok-priya-00001"})
    return n


def care(client, f, who, payload, when=None, baby_id=None):
    b = baby_id or f["baby_id"]
    t = (when or datetime.now(timezone.utc)).isoformat()
    env = {"type": "care_log", "id": str(uuid.uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"occurred_at": t, **payload}}
    r = client.post(f"/v1/babies/{b}/envelopes", headers=who["h"], json=env)
    assert r.status_code == 200, r.text
    return env["id"]


def run_tick(client, fn, at):
    st = client.app.state

    async def go():
        async with get_database().sessionmaker() as s:
            return await fn(s, Fanout(st.hub, st.notifier), at)
    return asyncio.run(go())


def alerts(client, f, baby_id=None):
    return client.get(f"/v1/babies/{baby_id or f['baby_id']}/alerts", headers=f["parent"]["h"]).json()


def hhmm(delta_min: int) -> str:
    t = datetime.now(IST) + timedelta(minutes=delta_min)
    if t.date() != datetime.now(IST).date():
        pytest.skip("too close to midnight for a same-day dose test")
    return t.strftime("%H:%M")


# ------------------------------------------------------------------ dose check


def test_strength_parsing():
    s = dosecheck.parse_strength("120 mg/5 ml")
    assert (s.amount, s.unit, s.per, s.per_unit) == (120, "mg", 5, "ml")
    assert dosecheck.dose_in_units(5, "ml", s, "mg") == 120
    d = dosecheck.parse_strength("400 IU per ml")
    assert d.unit == "IU" and dosecheck.dose_in_units(1, "ml", d, "IU") == 400
    assert dosecheck.parse_strength("250 mg").per_unit is None
    assert dosecheck.find_ref("Calpol 120").ingredient == "paracetamol"
    assert dosecheck.find_ref("Crocin drops", None).ingredient == "paracetamol"
    assert dosecheck.find_ref("Augmentin duo").ingredient == "amoxicillin"
    assert dosecheck.find_ref("Something else") is None


def _levels(res):
    return [f.level for f in res.findings]


def test_dose_check_rules():
    para = dosecheck.DoseInput("Calpol", None, "120 mg/5 ml", [(4, "ml")] * 3)
    ok = dosecheck.check(para, 7, 8.0, [], [])
    assert _levels(ok) == ["ok"]  # 96 mg = 12 mg/kg, 3 a day
    high = dosecheck.check(dosecheck.DoseInput("Calpol", None, "120 mg/5 ml", [(10, "ml")] * 4), 7, 8.0, [], [])
    assert "check" in _levels(high) and any("above the usual" in f.message for f in high.findings)
    no_weight = dosecheck.check(para, 7, None, [], [])
    assert any("weight" in f.message for f in no_weight.findings)
    young = dosecheck.check(dosecheck.DoseInput("Ibugesic", None, "100 mg/5 ml", [(2, "ml")]), 2, 5.5, [], [])
    assert any("not usually given under 3 months" in f.message for f in young.findings)
    allergy = dosecheck.check(dosecheck.DoseInput("Mox", "amoxicillin", "125 mg/5 ml", [(5, "ml")] * 3), 7, 8, ["Penicillin"], [])
    assert any("Allergy" in f.message for f in allergy.findings)
    dup = dosecheck.check(dosecheck.DoseInput("Crocin", None, "120 mg/5 ml", [(4, "ml")]), 7, 8, [], [("Calpol", "paracetamol")])
    assert any("same medicine" in f.message for f in dup.findings)
    vit = dosecheck.check(dosecheck.DoseInput("Vitamin D3 drops", None, "400 IU/ml", [(1, "ml")]), 7, 8, [], [])
    assert _levels(vit) == ["ok"]
    unknown = dosecheck.check(dosecheck.DoseInput("Mystery syrup", None, None, [(5, "ml")]), 7, 8, [], [])
    assert _levels(unknown) == ["info"]


def test_frequency_to_times():
    assert scan.times_for("1-0-1", None)[:2] == (["08:00", "20:00"], False)
    assert scan.times_for("TDS", None)[0] == ["08:00", "14:00", "20:00"]
    assert scan.times_for("SOS if fever", None)[1] is True
    assert scan.times_for("every 6 hours", None)[0] == ["08:00", "12:00", "16:00", "20:00"]
    assert scan.times_for("at night", None)[0] == ["20:00"]
    assert scan.times_for("scribble", None)[0] is None
    assert scan.times_for(None, 2)[0] == ["09:00", "21:00"]


# ------------------------------------------------------------------ medicines end to end


def _add(client, f, who, **body):
    return client.post(f"/v1/babies/{f['baby_id']}/medicines", headers=who["h"], json=body)


def test_reminder_dose_proof_and_missed_dose(client, family):
    b, h = family["baby_id"], family["parent"]
    n = nanny(client, family)
    care(client, family, h, {"kind": "growth", "weight_kg": 8.0})
    body = {"name": "Calpol", "strength": "120 mg/5 ml", "form": "syrup",
            "doses": [{"time_of_day": hhmm(-5), "amount": 4, "unit": "ml"}]}
    assert _add(client, family, n, **body).status_code == 403  # nanny can't add medicines
    med = _add(client, family, h, **body).json()
    assert med["status"] == "approved" and med["ingredient"] == "paracetamol"
    assert [c["level"] for c in med["check"]] == ["ok"]

    doses = client.get(f"/v1/babies/{b}/doses/today", headers=n["h"]).json()
    assert doses[0]["status"] == "due" and doses[0]["measure"]["tool"] == "syringe"
    assert "4 ml line" in doses[0]["measure"]["text"]

    sent = client.app.state.notifier.sent
    run_tick(client, medicines.tick, datetime.now(timezone.utc))
    run_tick(client, medicines.tick, datetime.now(timezone.utc))  # once only
    prompts = [m for m in sent if m.data.get("kind") == "dose"]
    assert len(prompts) == 1 and prompts[0].tokens == ["tok-sunita-0001"] and prompts[0].title == "Medicine time: Calpol"

    # Dose proof: a photo, the room camera saw an adult.
    photo = client.post(f"/v1/babies/{b}/photos", headers=n["h"], data={"kind": "dose"},
                        files={"file": ("p.jpg", b"\xff\xd8\xff fake jpeg", "image/jpeg")}).json()
    t = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    client.post("/v1/device/envelopes", headers=family["dh"], json=[reading(family, (t - timedelta(minutes=1)).isoformat(), adult_present=0.9)])
    care(client, family, n, {"kind": "medicine", "medicine_name": "Calpol", "medicine_id": med["id"],
                             "dose_id": med["doses"][0]["id"], "amount": 4, "unit": "ml", "status": "given",
                             "photo_id": photo["photo_id"]})
    d = client.get(f"/v1/babies/{b}/doses/today", headers=h["h"]).json()[0]
    assert d["status"] == "given" and d["by"] == "Sunita" and d["photo_id"] == photo["photo_id"]
    assert d["camera_saw_adult"] is True
    assert client.get(f"/v1/babies/{b}/photos/{photo['photo_id']}", headers=h["h"]).status_code == 200

    # A second dose an hour earlier was never given -> missed-dose alert, closed by a late log.
    vit = _add(client, family, h, name="Vitamin D3 drops", strength="400 IU/ml",
               doses=[{"time_of_day": hhmm(-45), "amount": 1, "unit": "ml"}]).json()
    run_tick(client, medicines.tick, datetime.now(timezone.utc))
    missed = [a for a in alerts(client, family) if a["category"] == "medicine:missed"]
    assert len(missed) == 1 and missed[0]["status"] == "open" and "Vitamin D3" in missed[0]["title"]
    care(client, family, n, {"kind": "medicine", "medicine_name": "Vitamin D3 drops", "dose_id": vit["doses"][0]["id"],
                             "status": "given", "note": "given late"})
    missed = [a for a in alerts(client, family) if a["category"] == "medicine:missed"]
    assert missed[0]["status"] == "resolved"


def test_too_soon_refused_and_double(client, family):
    b, h = family["baby_id"], family["parent"]
    n = nanny(client, family)
    care(client, family, h, {"kind": "growth", "weight_kg": 8.0})
    prn = _add(client, family, h, name="Crocin drops", strength="100 mg/ml", as_needed=True, as_needed_amount=1,
               as_needed_unit="ml", max_per_day=4).json()
    assert prn["min_hours_between"] == 4  # filled in from the reference
    t0 = datetime.now(timezone.utc) - timedelta(hours=1)
    care(client, family, n, {"kind": "medicine", "medicine_name": "Crocin drops", "medicine_id": prn["id"], "status": "given"}, t0)
    item = next(d for d in client.get(f"/v1/babies/{b}/doses/today", headers=n["h"]).json() if d["kind"] == "as_needed")
    assert item["can_give"] is False and "Wait until" in item["why_not"]
    care(client, family, n, {"kind": "medicine", "medicine_name": "Crocin drops", "medicine_id": prn["id"], "status": "given"})
    soon = [a for a in alerts(client, family) if a["category"] == "medicine:too_soon"]
    assert len(soon) == 1 and soon[0]["severity"] == "urgent"

    sched = _add(client, family, h, name="Zinc syrup", strength="20 mg/5 ml",
                 doses=[{"time_of_day": hhmm(-10), "amount": 5, "unit": "ml"}]).json()
    dose = sched["doses"][0]["id"]
    care(client, family, n, {"kind": "medicine", "medicine_name": "Zinc syrup", "dose_id": dose, "status": "given"})
    care(client, family, h, {"kind": "medicine", "medicine_name": "Zinc syrup", "dose_id": dose, "status": "given"})
    assert [a for a in alerts(client, family) if a["category"] == "medicine:double"]

    care(client, family, n, {"kind": "medicine", "medicine_name": "Zinc syrup", "status": "refused", "note": "spat it out"})
    refused = [a for a in alerts(client, family) if a["category"] == "medicine:not_given"]
    assert refused and "spat it out" in refused[0]["message"]


def test_prescription_scan_needs_review(client, family, monkeypatch):
    b, h = family["baby_id"], family["parent"]
    care(client, family, h, {"kind": "growth", "weight_kg": 8.0})

    async def fake(image, mime):
        assert image.startswith(b"\xff\xd8")
        return {"doctor_name": "Dr. Meera Iyer", "date": "12/12/2026", "patient_name": "Aarav", "weight_kg": 8.1,
                "medicines": [
                    {"name": "Calpol 120", "strength": "120 mg/5 ml", "form": "syrup", "dose_amount": 4, "dose_unit": "ml",
                     "frequency": "SOS if fever > 100F", "as_needed": True, "unclear": []},
                    {"name": "Mox", "ingredient": "amoxicillin", "strength": "125 mg/5 ml", "dose_amount": 5,
                     "dose_unit": "ml", "frequency": "TDS", "duration_days": 5, "instructions": "after food", "unclear": []},
                    {"name": "Cetzine", "strength": None, "dose_amount": None, "frequency": "1-0-?",
                     "unclear": ["dose_amount"], "unclear_notes": "smudged"},
                ]}
    monkeypatch.setattr(scan, "call_gemini", fake)
    r = client.post(f"/v1/babies/{b}/prescriptions/scan", headers=h["h"],
                    files={"file": ("rx.jpg", b"\xff\xd8\xff rx photo", "image/jpeg")})
    assert r.status_code == 201, r.text
    out = r.json()
    cards = {c["name"]: c for c in out["medicines"]}
    assert all(c["status"] == "pending_review" for c in cards.values())
    assert cards["Calpol 120"]["as_needed"] and cards["Calpol 120"]["min_hours_between"] == 4
    mox = cards["Mox"]
    assert [d["time_of_day"] for d in mox["doses"]] == ["08:00", "14:00", "20:00"] and mox["ends_on"]
    assert any(u["field"] == "times" for u in mox["unclear"])
    cet = cards["Cetzine"]
    assert {u["field"] for u in cet["unclear"]} >= {"dose_amount", "strength", "frequency"}
    # Nothing reaches the caregiver before approval.
    assert client.get(f"/v1/babies/{b}/doses/today", headers=h["h"]).json() == []
    assert client.post(f"/v1/babies/{b}/medicines/{cet['id']}/approve", headers=h["h"]).status_code == 422
    ok = client.post(f"/v1/babies/{b}/medicines/{mox['id']}/approve", headers=h["h"]).json()
    assert ok["status"] == "approved" and ok["unclear"] == []
    assert len([d for d in client.get(f"/v1/babies/{b}/doses/today", headers=h["h"]).json() if d["name"] == "Mox"]) == 3
    assert client.delete(f"/v1/babies/{b}/medicines/{cet['id']}", headers=h["h"]).status_code == 204


def test_scan_without_key_is_clear(client, family):
    r = client.post(f"/v1/babies/{family['baby_id']}/prescriptions/scan", headers=family["parent"]["h"],
                    files={"file": ("rx.jpg", b"\xff\xd8\xff", "image/jpeg")})
    assert r.status_code == 503 and "typing" in r.json()["detail"]


# ------------------------------------------------------------------ fever and symptoms


def _young_baby(client, f, days_old: int) -> str:
    dob = datetime.now(IST).date() - timedelta(days=days_old)
    return client.post("/v1/babies", headers=f["parent"]["h"], json={"name": "Tiny", "date_of_birth": str(dob)}).json()["id"]


def test_fever_rules_by_age(client, family):
    h = family["parent"]
    care(client, family, h, {"kind": "temperature", "celsius": 37.2})
    assert not [a for a in alerts(client, family) if a["category"] == "health:fever"]
    care(client, family, h, {"kind": "temperature", "celsius": 38.4})
    fever = [a for a in alerts(client, family) if a["category"] == "health:fever"]
    assert len(fever) == 1 and fever[0]["severity"] == "watch"
    care(client, family, h, {"kind": "temperature", "celsius": 38.5})  # same level within 4 h: no repeat
    assert len([a for a in alerts(client, family) if a["category"] == "health:fever"]) == 1
    care(client, family, h, {"kind": "temperature", "celsius": 40.2})
    assert [a for a in alerts(client, family) if a["category"] == "health:fever" and a["severity"] == "urgent"]

    tiny = _young_baby(client, family, 40)
    care(client, family, h, {"kind": "temperature", "celsius": 38.1}, baby_id=tiny)
    a = [x for x in alerts(client, family, tiny) if x["category"] == "health:fever"]
    assert a and a[0]["severity"] == "urgent" and "under 3 months" in a[0]["title"]


def test_fever_for_three_days_and_symptoms(client, family):
    h = family["parent"]
    start = datetime.now(timezone.utc) - timedelta(days=3, hours=1)
    for i in range(4):
        care(client, family, h, {"kind": "temperature", "celsius": 38.3}, start + timedelta(hours=20 * i))
    care(client, family, h, {"kind": "temperature", "celsius": 38.2})
    assert [a for a in alerts(client, family) if a["title"].startswith("Fever for 3 days")], [(a["title"], a["severity"]) for a in alerts(client, family)]

    care(client, family, h, {"kind": "symptom", "symptom": "rash"})
    assert [a for a in alerts(client, family) if a["category"] == "health:rash" and a["severity"] == "urgent"]
    for _ in range(3):
        care(client, family, h, {"kind": "symptom", "symptom": "vomit"})
    assert len([a for a in alerts(client, family) if a["category"] == "health:vomiting"]) == 1
    care(client, family, h, {"kind": "symptom", "symptom": "breathing"})
    assert [a for a in alerts(client, family) if a["category"] == "health:breathing" and a["severity"] == "emergency"]


# ------------------------------------------------------------------ vaccines, growth, milestones, card


def test_vaccines_status_reminder_and_overdue(client, family):
    h = family["parent"]
    today = datetime.now(IST).date()
    # A baby whose 6-week visit became overdue 2 days ago and whose 10-week visit is tomorrow.
    dob = today - timedelta(weeks=6, days=30)
    b = client.post("/v1/babies", headers=h["h"], json={"name": "Mira", "date_of_birth": str(dob)}).json()["id"]
    client.post("/v1/me/push-tokens", headers=h["h"], json={"token": "tok-priya-00001"})
    for code in ("bcg", "opv0", "hepb1"):
        assert client.put(f"/v1/babies/{b}/vaccines/{code}", headers=h["h"], json={"given_on": str(dob)}).status_code == 200
    v = client.get(f"/v1/babies/{b}/vaccines", headers=h["h"]).json()
    st = {i["code"]: i["status"] for i in v["items"]}
    assert st["bcg"] == "given" and st["dtp1"] == "overdue" and st["mmr1"] == "upcoming"
    run_tick(client, vaccines.tick, datetime.now(timezone.utc))
    run_tick(client, vaccines.tick, datetime.now(timezone.utc))
    over = [a for a in client.get(f"/v1/babies/{b}/alerts", headers=h["h"]).json() if a["category"] == "health:vaccine"]
    assert len(over) == 1 and "6 weeks" in over[0]["title"]

    dob2 = today - timedelta(weeks=10) + timedelta(days=1)  # 10-week visit tomorrow
    b2 = client.post("/v1/babies", headers=h["h"], json={"name": "Kabir", "date_of_birth": str(dob2)}).json()["id"]
    client.put(f"/v1/babies/{b2}/vaccines/bcg", headers=h["h"], json={"given_on": str(dob2)})
    evening = datetime.combine(today, time(19, 0), IST)
    sent = client.app.state.notifier.sent
    run_tick(client, vaccines.tick, evening)
    rem = [m for m in sent if m.data.get("kind") == "vaccine" and m.data.get("baby_id") == b2]
    assert len(rem) == 1 and rem[0].title == "Vaccines tomorrow: 10 weeks"


def test_growth_percentiles_and_alert(client, family):
    h, b = family["parent"], family["baby_id"]
    assert round(percentile(z_score("weight", "male", 12, 9.6479))) == 50
    assert round(percentile(z_score("length", "female", 0, 49.1477))) == 50
    dob = date(2026, 5, 10)
    four = datetime.combine(dob + timedelta(days=122), time(11), IST)
    care(client, family, h, {"kind": "growth", "weight_kg": 7.0, "height_cm": 63.9, "head_cm": 41.6}, four)
    g = client.get(f"/v1/babies/{b}/growth", headers=h["h"]).json()
    assert len(g["curves"]["weight"]) == 25 and g["points"][0]["weight_percentile"] > 40
    assert not [a for a in alerts(client, family) if a["category"] == "health:growth"]
    seven = datetime.combine(dob + timedelta(days=213), time(11), IST)
    care(client, family, h, {"kind": "growth", "weight_kg": 6.6}, seven)  # falls from ~50th to below the 3rd
    grow = [a for a in alerts(client, family) if a["category"] == "health:growth"]
    assert len(grow) == 1 and "dropped" in grow[0]["message"]


def test_milestones(client, family):
    h, b = family["parent"], family["baby_id"]
    ms = client.get(f"/v1/babies/{b}/milestones", headers=h["h"]).json()
    codes = {i["code"]: i for i in ms["items"]}
    assert "m24_runs" not in codes and codes["m2_smile"]["status"] == "talk_to_doctor"
    assert client.put(f"/v1/babies/{b}/milestones/m2_smile", headers=h["h"], json={}).status_code == 200
    ms = client.get(f"/v1/babies/{b}/milestones", headers=h["h"]).json()
    assert {i["code"]: i for i in ms["items"]}["m2_smile"]["status"] == "done"
    assert client.put(f"/v1/babies/{b}/milestones/nope", headers=h["h"], json={}).status_code == 404


def test_emergency_card(client, family):
    h, b = family["parent"], family["baby_id"]
    n = nanny(client, family)
    prof = {"blood_group": "B+", "allergies": ["Penicillin"], "conditions": ["Mild eczema"], "doctor_name": "Dr. Meera Iyer",
            "doctor_phone": "+91 90000 00000", "hospital": "Rainbow Children's Hospital",
            "contacts": [{"name": "Priya", "phone": "+91 90000 00001"}]}
    assert client.put(f"/v1/babies/{b}/health-profile", headers=n["h"], json=prof).status_code == 403
    assert client.put(f"/v1/babies/{b}/health-profile", headers=h["h"], json=prof).status_code == 200
    care(client, family, h, {"kind": "growth", "weight_kg": 8.0})
    _add(client, family, h, name="Vitamin D3 drops", strength="400 IU/ml", doses=[{"time_of_day": "09:00", "amount": 1, "unit": "ml"}])
    card = client.get(f"/v1/babies/{b}/emergency-card", headers=n["h"]).json()
    assert card["blood_group"] == "B+" and card["allergies"] == ["Penicillin"] and card["weight_kg"] == 8.0
    assert card["medicines"] == [{"name": "Vitamin D3 drops", "dose": "1 ml at 09:00"}]
    assert card["doctor_phone"] == "+91 90000 00000" and card["parents"] == ["Priya"]
    # Allergy now shows up in the dose check for amoxicillin.
    mox = _add(client, family, h, name="Mox", strength="125 mg/5 ml", doses=[{"time_of_day": "09:00", "amount": 5, "unit": "ml"}]).json()
    assert any("Allergy" in c["message"] for c in mox["check"])
