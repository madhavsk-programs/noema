"""Vaccination tracker: India's IAP immunisation schedule (IAP ACVIP 2023, birth to 6 years).

Due dates come from the date of birth. Parents mark doses as given (with a certificate
photo if they like). Once they've started the record, NOEMA reminds them the evening before
a visit, and once if a visit becomes overdue. Doctors may change timings (catch-up schedules, combination vaccines): the doctor's
plan always wins.
"""

from __future__ import annotations

import uuid
from datetime import date, datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertReason, Severity

from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_session
from .health import make_alert, once
from .ingest import Fanout, ingest, to_utc
from .notify import PushMessage
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["vaccines"])

SOURCE = "IAP ACVIP immunisation schedule 2023 (summary). Follow your paediatrician's plan."
OVERDUE_AFTER = timedelta(days=28)

# (visit label, age as (weeks, months, years), [(code, name)])
SCHEDULE: tuple[tuple[str, tuple[int, int, int], tuple[tuple[str, str], ...]], ...] = (
    ("Birth", (0, 0, 0), (("bcg", "BCG"), ("opv0", "OPV 0"), ("hepb1", "Hepatitis B 1"))),
    ("6 weeks", (6, 0, 0), (("dtp1", "DTwP/DTaP 1"), ("ipv1", "IPV 1"), ("hib1", "Hib 1"), ("hepb2", "Hepatitis B 2"),
                            ("rota1", "Rotavirus 1"), ("pcv1", "PCV 1"))),
    ("10 weeks", (10, 0, 0), (("dtp2", "DTwP/DTaP 2"), ("ipv2", "IPV 2"), ("hib2", "Hib 2"), ("hepb3", "Hepatitis B 3"),
                              ("rota2", "Rotavirus 2"), ("pcv2", "PCV 2"))),
    ("14 weeks", (14, 0, 0), (("dtp3", "DTwP/DTaP 3"), ("ipv3", "IPV 3"), ("hib3", "Hib 3"), ("hepb4", "Hepatitis B 4"),
                              ("rota3", "Rotavirus 3"), ("pcv3", "PCV 3"))),
    ("6 months", (0, 6, 0), (("flu1", "Influenza 1"), ("opv1", "OPV 1"))),
    ("7 months", (0, 7, 0), (("flu2", "Influenza 2"),)),
    ("6-9 months", (0, 6, 0), (("tcv", "Typhoid conjugate (TCV)"),)),
    ("9 months", (0, 9, 0), (("mmr1", "MMR 1"), ("opv2", "OPV 2"))),
    ("12 months", (0, 12, 0), (("hepa1", "Hepatitis A 1"),)),
    ("15 months", (0, 15, 0), (("mmr2", "MMR 2"), ("var1", "Varicella 1"), ("pcvb", "PCV booster"))),
    ("16-18 months", (0, 16, 0), (("dtpb1", "DTwP/DTaP booster 1"), ("hibb1", "Hib booster"), ("ipvb1", "IPV booster"))),
    ("18-19 months", (0, 18, 0), (("hepa2", "Hepatitis A 2"), ("var2", "Varicella 2"))),
    ("4-6 years", (0, 0, 4), (("dtpb2", "DTwP/DTaP booster 2"), ("opv3", "OPV 3"), ("mmr3", "MMR 3"))),
)
CODES = {code: (visit, age, name) for visit, age, items in SCHEDULE for code, name in items}


def _add_months(d: date, months: int) -> date:
    y, mo = divmod(d.month - 1 + months, 12)
    year, month = d.year + y, mo + 1
    for day in (d.day, 30, 29, 28):
        try:
            return date(year, month, day)
        except ValueError:
            continue
    raise ValueError(d)


def due_date(dob: date, age: tuple[int, int, int]) -> date:
    weeks, months, years = age
    return _add_months(dob, months + 12 * years) + timedelta(weeks=weeks)


async def status_list(session: AsyncSession, baby: m.Baby, today: date) -> list[dict]:
    given = {r.code: r for r in (await session.execute(
        select(m.VaccineRecord).where(m.VaccineRecord.baby_id == baby.id))).scalars()}
    out = []
    for visit, age, items in SCHEDULE:
        due = due_date(baby.date_of_birth, age)
        for code, name in items:
            r = given.get(code)
            if r:
                state = "given"
            elif today > due + OVERDUE_AFTER:
                state = "overdue"
            elif today >= due:
                state = "due"
            elif today >= due - timedelta(days=14):
                state = "soon"
            else:
                state = "upcoming"
            out.append({"code": code, "name": name, "visit": visit, "due": due.isoformat(), "status": state,
                        "given_on": r.given_on.isoformat() if r else None,
                        "photo_id": str(r.photo_id) if r and r.photo_id else None, "note": r.note if r else None})
    return out


@router.get("/babies/{baby_id}/vaccines")
async def vaccines(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    baby = await session.get(m.Baby, access.baby_id)
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    items = await status_list(session, baby, today)
    nxt = next((i for i in items if i["status"] in ("overdue", "due", "soon", "upcoming")), None)
    return {"items": items, "next_visit": nxt["visit"] if nxt else None, "next_due": nxt["due"] if nxt else None,
            "source": SOURCE}


class GivenIn(BaseModel):
    given_on: date | None = None
    photo_id: uuid.UUID | None = None
    note: str | None = None


@router.put("/babies/{baby_id}/vaccines/{code}")
async def mark_given(code: str, body: GivenIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.write_care_logs)
    if code not in CODES:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "unknown vaccine")
    r = (await session.execute(select(m.VaccineRecord).where(
        m.VaccineRecord.baby_id == access.baby_id, m.VaccineRecord.code == code))).scalar_one_or_none()
    if r is None:
        r = m.VaccineRecord(baby_id=access.baby_id, code=code, given_on=date.today())
        session.add(r)
    r.given_on = body.given_on or datetime.now(timezone.utc).astimezone(tz()).date()
    r.photo_id, r.note, r.logged_by = body.photo_id, body.note, access.user.id
    await session.commit()
    return {"code": code, "given_on": r.given_on.isoformat()}


@router.delete("/babies/{baby_id}/vaccines/{code}", status_code=204)
async def unmark_given(code: str, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.write_care_logs)
    r = (await session.execute(select(m.VaccineRecord).where(
        m.VaccineRecord.baby_id == access.baby_id, m.VaccineRecord.code == code))).scalar_one_or_none()
    if r:
        await session.delete(r)
        await session.commit()


async def tick(session: AsyncSession, fan: Fanout, now: datetime) -> int:
    """Evening-before reminders to parents, and one 'overdue' note per visit."""
    from .alerting import tokens_for

    now = to_utc(now)
    local = now.astimezone(tz())
    today = local.date()
    actions = 0
    for baby in (await session.execute(select(m.Baby))).scalars().all():
        items = await status_list(session, baby, today)
        if not any(i["status"] == "given" for i in items):
            continue  # the family isn't using the vaccine record yet: no reminders
        parents = [uid for uid, role in (await session.execute(
            select(m.Membership.user_id, m.Membership.role).where(m.Membership.baby_id == baby.id))).all() if role == "parent"]
        by_visit: dict[tuple[str, str], list[dict]] = {}
        for i in items:
            by_visit.setdefault((i["visit"], i["due"]), []).append(i)
        for (visit, due_s), group in by_visit.items():
            due = date.fromisoformat(due_s)
            pending = [i for i in group if i["status"] != "given"]
            if not pending:
                continue
            names = ", ".join(i["name"] for i in pending)
            if due - today == timedelta(days=1) and local.time() >= time(18, 0) \
                    and await once(session, baby.id, f"vaccine:remind:{visit}"):
                await fan.notifier.send(PushMessage(
                    await tokens_for(session, baby.id, parents or None), f"Vaccines tomorrow: {visit}",
                    f"{baby.name} is due for {names}. Take the vaccination card.",
                    {"kind": "vaccine", "baby_id": str(baby.id)}, False))
                actions += 1
            just_overdue = timedelta(0) < today - (due + OVERDUE_AFTER) <= timedelta(days=7)
            if just_overdue and await once(session, baby.id, f"vaccine:overdue:{visit}"):
                await ingest(session, make_alert(
                    baby.id, now, Severity.watch, "health:vaccine", f"Vaccines overdue: {visit}",
                    f"{baby.name}'s {visit} vaccines ({names}) were due on {due:%d %b}. If they were given, mark them "
                    "in NOEMA; if not, book a visit. Late is much better than never.",
                    [AlertReason(signal="vaccines", observed="not marked as given", usual=f"due {due:%d %b}")],
                    "Book the vaccination visit.", 0.7), fan)
                actions += 1
    await session.commit()
    return actions
