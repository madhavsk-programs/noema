"""Everything the family app's home screen shows, in one call.

    GET /v1/babies/{id}/home  ->  state, headline, rings, next-up chips, latest snapshot

Kept small and fast: the home screen polls it and refreshes it on live events.
"""

from __future__ import annotations

from datetime import datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_session
from .ingest import to_utc
from .reasoning import lang_of
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["home"])

HEADLINES = {
    "en": {"calm": "Calmer than usual today", "fussy": "Fussier than usual today", "typical": "A typical day so far",
           "new": "NOEMA is still learning {name}'s normal"},
    "hi": {"calm": "आज आम दिनों से ज़्यादा शांत", "fussy": "आज आम दिनों से ज़्यादा बेचैन", "typical": "आज का दिन आम दिनों जैसा",
           "new": "NOEMA अभी {name} का सामान्य सीख रहा है"},
    "ta": {"calm": "இன்று வழக்கத்தை விட அமைதியாக", "fussy": "இன்று வழக்கத்தை விட அதிக அழுகை", "typical": "இன்று வழக்கமான நாள்",
           "new": "NOEMA இன்னும் {name}-இன் வழக்கத்தைக் கற்கிறது"},
}


def _hm(t: datetime) -> str:
    return to_utc(t).astimezone(tz()).strftime("%H:%M")


@router.get("/babies/{baby_id}/home")
async def home(lang: str | None = None, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    from .insights import next_nap
    from .medicines import doses_today
    from .reasoning import _usual_cry, day_facts
    from .vaccines import status_list

    lang = lang_of(lang or access.user.language)
    baby = await session.get(m.Baby, access.baby_id)
    now = datetime.now(timezone.utc)
    local = now.astimezone(tz())
    today = local.date()
    midnight = datetime.combine(today, time(0), tz())

    # ---- right now: the newest reading from any room phone
    r = (await session.execute(select(m.Reading).where(m.Reading.baby_id == baby.id, m.Reading.ts >= now - timedelta(minutes=5))
                               .order_by(m.Reading.ts.desc()).limit(1))).scalar_one_or_none()
    state = {"state": "unknown", "online": r is not None}
    if r is not None:
        # Asleep/awake only when the camera actually sees the baby; otherwise say so (matches NOEMA Eye).
        st = ("crying" if (r.cry_seconds or 0) >= 20
              else "unknown" if r.camera_blocked or (r.baby_in_view or 0) < 0.5
              else r.sleep_state)
        state |= {"state": st, "adult_present": (r.adult_present or 0) >= 0.5, "breathing_rpm": r.breathing_rpm}
        dev = await session.get(m.Device, r.device_id)
        state["room"] = dev.room if dev else None
        if st in ("asleep", "awake"):
            other = (await session.execute(select(m.Reading.ts).where(
                m.Reading.baby_id == baby.id, m.Reading.ts >= now - timedelta(hours=8), m.Reading.sleep_state != st)
                .order_by(m.Reading.ts.desc()).limit(1))).scalar_one_or_none()
            if other:
                state["since"] = to_utc(other + timedelta(minutes=1)).isoformat()

    # ---- today against his usual
    facts = await day_facts(session, baby, today, now)
    usual = await _usual_cry(session, baby.id, today, until=local.time())
    words = HEADLINES[lang]
    if usual is None:
        headline = words["new"].format(name=baby.name)
    else:
        cry = facts.get("cry_minutes", 0)
        headline = words["calm"] if cry < usual * 0.7 - 2 else words["fussy"] if cry > usual * 1.5 + 5 else words["typical"]

    doses = [d for d in await doses_today(session, baby.id, now) if d["kind"] == "scheduled"]
    rings = [
        {"key": "sleep", "value": facts.get("sleep_hours", 0), "target": 14, "unit": "h"},
        {"key": "feeds", "value": facts.get("feeds", 0), "target": 8, "unit": ""},
        {"key": "diapers", "value": facts.get("wet_diapers", 0), "target": 6, "unit": ""},
        {"key": "meds", "value": sum(1 for d in doses if d["status"] == "given"), "target": max(1, len(doses)), "unit": ""},
    ]

    # ---- next up
    nxt = []
    nap = await next_nap(session, baby.id, now)
    if nap:
        nxt.append({"kind": nap["kind"], "time": _hm(datetime.fromisoformat(nap["from"]) + timedelta(minutes=15))})
    d = next((d for d in doses if d["status"] in ("due", "missed", "upcoming")), None)
    if d:
        nxt.append({"kind": "dose", "time": d["time_of_day"], "name": d["name"], "status": d["status"]})
    v = next((v for v in await status_list(session, baby, today) if v["status"] in ("overdue", "due", "soon")), None)
    if v:
        nxt.append({"kind": "vaccine", "date": v["due"], "name": v["visit"], "status": v["status"]})

    snap = (await session.execute(select(m.Clip.id).where(
        m.Clip.baby_id == baby.id, m.Clip.kind == "snapshot", m.Clip.ts >= now - timedelta(minutes=30))
        .order_by(m.Clip.ts.desc()).limit(1))).scalar_one_or_none()
    return {"name": baby.name, "state": state, "headline": headline, "rings": rings, "next": nxt,
            "snapshot_id": str(snap) if snap else None, "time": local.isoformat()}
