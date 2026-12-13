"""Phase 5: routine, prompts, missed steps, stool colour, wet diapers, SOS, summaries."""
from __future__ import annotations

import asyncio
import uuid
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from conftest import now, register

from noema_backend import routine
from noema_backend.db import get_database
from noema_backend.ingest import Fanout

IST = ZoneInfo("Asia/Kolkata")


def nanny(client, f):
    n = register(client, "Sunita")
    client.post(f"/v1/babies/{f['baby_id']}/members", headers=f["parent"]["h"], json={"email": n["email"], "role": "caregiver"})
    client.post("/v1/me/push-tokens", headers=n["h"], json={"token": "tok-sunita-0001"})
    client.post("/v1/me/push-tokens", headers=f["parent"]["h"], json={"token": "tok-priya-00001"})
    return n


def care(client, f, who, payload, when=None):
    t = (when or datetime.now(timezone.utc)).isoformat()
    env = {"type": "care_log", "id": str(uuid.uuid4()), "baby_id": f["baby_id"], "source": "family", "ts": now(),
           "payload": {"occurred_at": t, **payload}}
    r = client.post(f"/v1/babies/{f['baby_id']}/envelopes", headers=who["h"], json=env)
    assert r.status_code == 200, r.text


def tick(client, at):
    st = client.app.state

    async def run():
        async with get_database().sessionmaker() as s:
            return await routine.tick(s, Fanout(st.hub, st.notifier), at)
    return asyncio.run(run())


def alerts(client, f):
    return client.get(f"/v1/babies/{f['baby_id']}/alerts", headers=f["parent"]["h"]).json()


def test_routine_prompt_done_and_permissions(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    n = nanny(client, family)
    due = (datetime.now(IST) - timedelta(minutes=5)).replace(second=0, microsecond=0)
    body = {"time_of_day": due.strftime("%H:%M"), "kind": "feed", "title": "Bottle", "details": "150 ml formula"}
    assert client.post(f"/v1/babies/{b}/routine", headers=n["h"], json=body).status_code == 403
    item = client.post(f"/v1/babies/{b}/routine", headers=h, json=body).json()

    today = client.get(f"/v1/babies/{b}/routine/today", headers=n["h"]).json()
    assert today[0]["status"] == "due"
    sent = client.app.state.notifier.sent
    tick(client, datetime.now(timezone.utc))
    prompt = [m for m in sent if m.data.get("kind") == "routine"]
    assert len(prompt) == 1 and prompt[0].tokens == ["tok-sunita-0001"] and prompt[0].title == "Time for: Bottle"
    tick(client, datetime.now(timezone.utc))  # only once
    assert len([m for m in sent if m.data.get("kind") == "routine"]) == 1

    care(client, family, n, {"kind": "feed", "method": "bottle", "amount_ml": 150, "note": f"routine:{item['id']}"})
    done = client.get(f"/v1/babies/{b}/routine/today", headers=h).json()[0]
    assert done["status"] == "done" and done["done_by"] == "Sunita"


def test_missed_step_alerts_parents_and_resolves_when_logged(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    n = nanny(client, family)
    due = (datetime.now(IST) - timedelta(minutes=50)).replace(second=0, microsecond=0)
    client.post(f"/v1/babies/{b}/routine", headers=h, json={"time_of_day": due.strftime("%H:%M"), "kind": "bath", "title": "Bath"})
    tick(client, datetime.now(timezone.utc))
    missed = [a for a in alerts(client, family) if a["category"] == "routine:missed"]
    assert len(missed) == 1 and missed[0]["title"] == "Bath not logged yet"
    care(client, family, n, {"kind": "activity", "activity": "bath", "duration_min": 10}, when=due.astimezone(timezone.utc))
    assert [a for a in alerts(client, family) if a["category"] == "routine:missed"][0]["status"] == "resolved"


def test_stool_colour_and_wet_diapers(client, family):
    n = nanny(client, family)
    care(client, family, n, {"kind": "diaper", "wet": False, "dirty": True, "stool_color": "white"})
    a = next(x for x in alerts(client, family) if x["category"] == "health:stool")
    assert a["severity"] == "urgent" and "liver" in a["message"]
    care(client, family, n, {"kind": "diaper", "wet": False, "dirty": True, "stool_color": "yellow"})
    assert len([x for x in alerts(client, family) if x["category"] == "health:stool"]) == 1

    start = datetime.now(timezone.utc) - timedelta(hours=22)
    for hrs in (0, 10):  # only two wet diapers logged in 22 hours
        care(client, family, n, {"kind": "diaper", "wet": True, "dirty": False}, when=start + timedelta(hours=hrs))
    tick(client, datetime.now(timezone.utc))
    d = next(x for x in alerts(client, family) if x["category"] == "health:dehydration")
    assert d["severity"] == "urgent" and "Only 2 wet diapers" in d["message"]


def test_sos_and_summaries(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    n = nanny(client, family)
    r = client.post(f"/v1/babies/{b}/sos", headers=n["h"], json={"note": "Baby fell from the sofa"})
    assert r.status_code == 201
    a = alerts(client, family)[0]
    assert a["severity"] == "emergency" and a["title"] == "SOS from Sunita" and "fell from the sofa" in a["message"]
    assert set(client.app.state.notifier.sent[-1].tokens) == {"tok-sunita-0001", "tok-priya-00001"}

    client.post(f"/v1/babies/{b}/envelopes", headers=n["h"], json={
        "type": "alert_update", "id": str(uuid.uuid4()), "baby_id": b, "source": "family", "ts": now(),
        "payload": {"alert_id": a["alert_id"], "action": "with_baby"}})
    care(client, family, n, {"kind": "feed", "method": "bottle", "amount_ml": 120})
    care(client, family, n, {"kind": "feed", "method": "solids", "food": "ragi porridge"})
    care(client, family, n, {"kind": "diaper", "wet": True, "dirty": True, "stool_color": "yellow"})
    s = client.get(f"/v1/babies/{b}/care-summary", headers=n["h"]).json()
    assert (s["feeds"], s["bottle_ml"], s["solids"], s["wet_diapers"], s["dirty_diapers"]) == (2, 120, ["ragi porridge"], 1, 1)

    ins = client.get(f"/v1/babies/{b}/caregiver-insights", headers=h).json()
    sunita = next(p for p in ins["people"] if p["name"] == "Sunita")
    assert sunita["alerts_answered"] == 1 and sunita["logs"]["feed"] == 2
    assert client.get(f"/v1/babies/{b}/caregiver-insights", headers=n["h"]).status_code == 403
