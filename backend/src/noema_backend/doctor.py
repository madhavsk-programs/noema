"""The doctor's view: linked babies sorted by who needs attention, one baby's picture
(alerts, medicines, growth, vaccines, trends), dose adherence, and the pre-visit report
(PDF, with a share link for WhatsApp)."""

from __future__ import annotations

import uuid
from collections import defaultdict
from datetime import date, datetime, time, timedelta, timezone

import jwt
from fastapi import APIRouter, Depends, HTTPException, Request, status
from fastapi.responses import Response
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .baseline import tz
from .config import get_settings
from .deps import Access, baby_access, current_user, get_session
from .health import age_months, age_text, latest_weight
from .ingest import to_utc
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["doctor"])


def _local_day(t: datetime) -> date:
    return to_utc(t).astimezone(tz()).date()


# ------------------------------------------------------------------ attention


async def attention(session: AsyncSession, baby: m.Baby, now: datetime) -> dict:
    """A score and the reasons behind it (higher = look at this baby first)."""
    from .vaccines import status_list

    score, reasons = 0, []

    def add(points: int, text: str, level: str = "watch") -> None:
        nonlocal score
        score += points
        reasons.append({"text": text, "level": level, "points": points})

    open_alerts = (await session.execute(select(m.Alert).where(
        m.Alert.baby_id == baby.id, m.Alert.status.in_(("open", "escalated")),
        m.Alert.severity.in_(("urgent", "emergency")), m.Alert.ts >= now - timedelta(hours=48)))).scalars().all()
    for a in open_alerts[:4]:
        add(50 if a.severity == "emergency" else 25, f"Open {a.severity} alert: {a.title}", a.severity)
    health = (await session.execute(select(m.Alert).where(
        m.Alert.baby_id == baby.id, m.Alert.category.like("health:%"), m.Alert.ts >= now - timedelta(days=7),
        m.Alert.status.notin_(("open", "escalated"))))).scalars().all()
    for a in health[:4]:
        add(15 if a.severity in ("urgent", "emergency") else 6, f"{a.title} ({_local_day(a.ts):%d %b})",
            "urgent" if a.severity in ("urgent", "emergency") else "watch")
    temps = (await session.execute(select(m.CareLog.payload).where(
        m.CareLog.baby_id == baby.id, m.CareLog.kind == "temperature", m.CareLog.ts >= now - timedelta(hours=72)))).scalars().all()
    tmax = max((p.get("celsius") or 0 for p in temps), default=0)
    if tmax >= 38:
        add(25 if tmax >= 39 else 15, f"Fever up to {tmax:.1f} °C in the last 3 days", "urgent" if tmax >= 39 else "watch")
    pending = (await session.execute(select(m.Medicine.name).where(
        m.Medicine.baby_id == baby.id, m.Medicine.status == "pending_review"))).scalars().all()
    if pending:
        add(10 * len(pending), f"Prescription waiting for approval: {', '.join(pending)}", "action")
    missed = (await session.execute(select(m.Alert.id).where(
        m.Alert.baby_id == baby.id, m.Alert.category.in_(("medicine:missed", "medicine:not_given")),
        m.Alert.ts >= now - timedelta(days=3)))).scalars().all()
    if missed:
        add(5 * len(missed), f"{len(missed)} missed or refused dose{'s' if len(missed) > 1 else ''} in 3 days")
    today = now.astimezone(tz()).date()
    overdue = [v for v in await status_list(session, baby, today) if v["status"] == "overdue"]
    given_any = any(True for _ in (await session.execute(select(m.VaccineRecord.id).where(
        m.VaccineRecord.baby_id == baby.id).limit(1))).all())
    if overdue and given_any:
        add(8, f"Vaccines overdue: {', '.join(sorted({v['visit'] for v in overdue}))}")
    growth = (await session.execute(select(m.Alert.title).where(
        m.Alert.baby_id == baby.id, m.Alert.category == "health:growth", m.Alert.ts >= now - timedelta(days=30)))).scalars().all()
    if growth:
        add(10, "Weight crossed centile lines or is below the 3rd centile")
    flagged = await _flagged_milestones(session, baby, today)
    tracking = (await session.execute(select(m.MilestoneRecord.id).where(m.MilestoneRecord.baby_id == baby.id).limit(1))).first()
    if flagged and tracking:  # only once the family uses the checklist
        add(6 * len(flagged), f"Milestones not seen yet: {', '.join(flagged[:3])}")
    level = "attention" if score >= 40 else "soon" if score >= 15 else "stable"
    return {"score": score, "level": level, "reasons": sorted(reasons, key=lambda r: -r["points"])}


async def _flagged_milestones(session: AsyncSession, baby: m.Baby, today: date) -> list[str]:
    from .growth import MILESTONES

    age = age_months(baby.date_of_birth, today)
    done = set((await session.execute(select(m.MilestoneRecord.code).where(
        m.MilestoneRecord.baby_id == baby.id))).scalars().all())
    return [text for code, _b, text, flag in MILESTONES if flag and age >= flag and code not in done]


@router.get("/doctor/patients")
async def patients(user: m.User = Depends(current_user), session: AsyncSession = Depends(get_session)):
    """Every baby this doctor is linked to, most in need of attention first."""
    rows = (await session.execute(select(m.Baby).join(m.Membership, m.Membership.baby_id == m.Baby.id).where(
        m.Membership.user_id == user.id, m.Membership.role == "doctor"))).scalars().all()
    now = datetime.now(timezone.utc)
    today = now.astimezone(tz()).date()
    out = []
    for b in rows:
        att = await attention(session, b, now)
        parents = (await session.execute(select(m.User.name).join(m.Membership, m.Membership.user_id == m.User.id).where(
            m.Membership.baby_id == b.id, m.Membership.role == "parent").order_by(m.Membership.escalation_order))).scalars().all()
        last = (await session.execute(select(m.Reading.ts).where(m.Reading.baby_id == b.id)
                                      .order_by(m.Reading.ts.desc()).limit(1))).scalar_one_or_none()
        out.append({"id": str(b.id), "name": b.name, "sex": b.sex, "age": age_text(b.date_of_birth, today),
                    "parents": parents, "weight_kg": await latest_weight(session, b.id),
                    "monitor_last_seen": to_utc(last).isoformat() if last else None, **att})
    out.sort(key=lambda p: (-p["score"], p["name"]))
    return out


# ------------------------------------------------------------------ trends and adherence


async def daily_trends(session: AsyncSession, baby_id: uuid.UUID, start_day: date, end_day: date) -> list[dict]:
    start = to_utc(datetime.combine(start_day, time(0), tz()))
    end = to_utc(datetime.combine(end_day + timedelta(days=1), time(0), tz()))
    days: dict[date, dict] = {}

    def day(d: date) -> dict:
        return days.setdefault(d, {"date": d.isoformat(), "minutes": 0, "sleep_min": 0, "cry_s": 0.0, "pain_max": None,
                                   "feeds": 0, "bottle_ml": 0, "wet": 0, "dirty": 0, "temp_max": None, "symptoms": [],
                                   "alerts": 0, "urgent_alerts": 0})
    for ts, sleep, cry, pain in (await session.execute(select(m.Reading.ts, m.Reading.sleep_state, m.Reading.cry_seconds,
                                                              m.Reading.pain_score).where(
            m.Reading.baby_id == baby_id, m.Reading.ts >= start, m.Reading.ts < end))).all():
        x = day(_local_day(ts))
        x["minutes"] += 1
        x["sleep_min"] += sleep == "asleep"
        x["cry_s"] += cry or 0
        if pain is not None:
            x["pain_max"] = max(x["pain_max"] or 0, pain)
    for ts, kind, p in (await session.execute(select(m.CareLog.ts, m.CareLog.kind, m.CareLog.payload).where(
            m.CareLog.baby_id == baby_id, m.CareLog.ts >= start, m.CareLog.ts < end))).all():
        x = day(_local_day(ts))
        if kind == "feed":
            x["feeds"] += 1
            if p.get("method") == "bottle":
                x["bottle_ml"] += p.get("amount_ml") or 0
        elif kind == "diaper":
            x["wet"] += bool(p.get("wet"))
            x["dirty"] += bool(p.get("dirty"))
        elif kind == "temperature" and p.get("celsius"):
            x["temp_max"] = max(x["temp_max"] or 0, p["celsius"])
        elif kind == "symptom":
            x["symptoms"].append(p.get("symptom"))
    for ts, sev in (await session.execute(select(m.Alert.ts, m.Alert.severity).where(
            m.Alert.baby_id == baby_id, m.Alert.ts >= start, m.Alert.ts < end, m.Alert.severity != "info"))).all():
        x = day(_local_day(ts))
        x["alerts"] += 1
        x["urgent_alerts"] += sev in ("urgent", "emergency")
    out = []
    d = start_day
    while d <= end_day:
        x = day(d)
        covered = x.pop("minutes")
        x["monitored_h"] = round(covered / 60, 1)
        x["sleep_h"] = round(x.pop("sleep_min") / 60, 1) if covered >= 120 else None
        x["cry_min"] = round(x.pop("cry_s") / 60) if covered >= 120 else None
        x["bottle_ml"] = round(x["bottle_ml"])
        if x["pain_max"] is not None:
            x["pain_max"] = round(x["pain_max"], 1)
        out.append(x)
        d += timedelta(days=1)
    return out


async def adherence(session: AsyncSession, baby_id: uuid.UUID, start_day: date, end_day: date, now: datetime) -> list[dict]:
    from .medicines import doses_today

    per: dict[str, dict] = defaultdict(lambda: {"planned": 0, "given": 0, "missed": 0, "refused": 0, "skipped": 0})
    d = start_day
    while d <= end_day:
        at = min(to_utc(datetime.combine(d, time(23, 59), tz())), now)
        for x in await doses_today(session, baby_id, at):
            if x["kind"] != "scheduled" or x["status"] in ("upcoming", "due"):
                continue
            row = per[x["name"]]
            row["planned"] += 1
            row[x["status"] if x["status"] in row else "missed"] += 1
        d += timedelta(days=1)
    return [{"name": k, **v, "rate": round(v["given"] / v["planned"], 2) if v["planned"] else None} for k, v in sorted(per.items())]


def _window(days: int, now: datetime) -> tuple[date, date]:
    days = max(1, min(days, 90))
    today = now.astimezone(tz()).date()
    return today - timedelta(days=days - 1), today


@router.get("/babies/{baby_id}/trends")
async def trends(days: int = 30, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    now = datetime.now(timezone.utc)
    s, e = _window(days, now)
    return {"from": s.isoformat(), "to": e.isoformat(), "days": await daily_trends(session, access.baby_id, s, e)}


@router.get("/babies/{baby_id}/adherence")
async def get_adherence(days: int = 7, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    now = datetime.now(timezone.utc)
    s, e = _window(days, now)
    return {"from": s.isoformat(), "to": e.isoformat(), "medicines": await adherence(session, access.baby_id, s, e, now)}


@router.get("/babies/{baby_id}/doctor-summary")
async def doctor_summary(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Everything on the doctor's page for one baby, in one call."""
    access.require(Perm.view_care_logs)
    from .health import _profile

    baby = await session.get(m.Baby, access.baby_id)
    now = datetime.now(timezone.utc)
    today = now.astimezone(tz()).date()
    att = await attention(session, baby, now)
    logs = (await session.execute(select(m.CareLog.ts, m.CareLog.kind, m.CareLog.payload).where(
        m.CareLog.baby_id == baby.id, m.CareLog.kind.in_(("temperature", "symptom")), m.CareLog.ts >= now - timedelta(days=14))
        .order_by(m.CareLog.ts.desc()))).all()
    alerts = (await session.execute(select(m.Alert).where(
        m.Alert.baby_id == baby.id, m.Alert.severity != "info", m.Alert.ts >= now - timedelta(days=14))
        .order_by(m.Alert.ts.desc()).limit(40))).scalars().all()
    return {
        "baby": {"id": str(baby.id), "name": baby.name, "sex": baby.sex, "date_of_birth": baby.date_of_birth.isoformat(),
                 "age": age_text(baby.date_of_birth, today), "weight_kg": await latest_weight(session, baby.id)},
        "profile": _profile(baby), "attention": att,
        "health_logs": [{"ts": to_utc(t).isoformat(), "kind": k, "celsius": p.get("celsius"), "method": p.get("method"),
                         "symptom": p.get("symptom"), "photo_id": p.get("photo_id"), "note": p.get("note")} for t, k, p in logs],
        "alerts": [{"id": str(a.id), "ts": to_utc(a.ts).isoformat(), "severity": a.severity, "category": a.category,
                    "title": a.title, "message": a.message, "status": a.status} for a in alerts],
        "flagged_milestones": await _flagged_milestones(session, baby, today),
    }


# ------------------------------------------------------------------ report (PDF) and share link


@router.get("/babies/{baby_id}/report.pdf")
async def report_pdf(days: int = 7, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    from .report import build_report

    pdf = await build_report(session, access.baby_id, days, by=access.user.name)
    return Response(pdf, media_type="application/pdf",
                    headers={"Content-Disposition": f'inline; filename="noema-report-{days}d.pdf"'})


class ShareIn(BaseModel):
    days: int = Field(default=7, ge=1, le=90)


@router.post("/babies/{baby_id}/report/share")
async def share_report(body: ShareIn, request: Request, access: Access = Depends(baby_access)):
    """A link anyone can open for 7 days (for a doctor not on NOEMA): send it on WhatsApp."""
    access.require(Perm.view_reports if access.role != "caregiver" else Perm.manage_members)
    exp = datetime.now(timezone.utc) + timedelta(days=7)
    token = jwt.encode({"typ": "report", "baby": str(access.baby_id), "days": body.days, "by": access.user.name, "exp": exp},
                       get_settings().jwt_secret, algorithm="HS256")
    return {"url": str(request.base_url).rstrip("/") + f"/r/{token}", "expires": exp.isoformat()}


public = APIRouter(tags=["doctor"])


@public.get("/r/{token}")
async def shared_report(token: str, session: AsyncSession = Depends(get_session)):
    try:
        p = jwt.decode(token, get_settings().jwt_secret, algorithms=["HS256"])
    except jwt.ExpiredSignatureError as e:
        raise HTTPException(status.HTTP_410_GONE, "this report link has expired; ask the family for a new one") from e
    except jwt.PyJWTError as e:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "report not found") from e
    if p.get("typ") != "report":
        raise HTTPException(status.HTTP_404_NOT_FOUND, "report not found")
    from .report import build_report

    pdf = await build_report(session, uuid.UUID(p["baby"]), int(p.get("days", 7)), by=p.get("by"))
    return Response(pdf, media_type="application/pdf", headers={"Content-Disposition": 'inline; filename="noema-report.pdf"'})
