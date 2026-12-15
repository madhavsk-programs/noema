"""Words people read and hear, written by NOEMA-Reasoner (noema_reasoner.Writer).

* Alerts in each reader's language: pushes are grouped by language; the wording is cached
  per alert and language (`alert_texts`). Emergencies never wait for a model.
* Caregiver prompts (doses, routine steps) in the caregiver's language.
* The daily story (`/story`), and Ask NOEMA (`/ask`): the question is matched to an intent,
  the facts are read from the database, and the Reasoner answers from those facts only.
"""

from __future__ import annotations

import logging
import uuid
from datetime import date, datetime, time, timedelta, timezone
from functools import lru_cache

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertEnvelope, Severity
from noema_reasoner import templates
from noema_reasoner.client import Writer, WriterConfig

from . import models as m
from .baseline import tz
from .config import get_settings
from .deps import Access, baby_access, current_user, get_session
from .ingest import to_utc
from .notify import Notifier, PushMessage
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["NOEMA-Reasoner"])
log = logging.getLogger(__name__)
LANGS = ("en", "hi", "ta")
PUSH_MODEL_TIMEOUT = 2.5  # seconds a push may wait for the model before using the template


@lru_cache
def writer() -> Writer:
    s = get_settings()
    return Writer(WriterConfig(reasoner_url=s.reasoner_url, reasoner_model=s.reasoner_model,
                               reasoner_api_key=s.reasoner_api_key, gemini_api_key=s.gemini_api_key,
                               gemini_model=s.gemini_model))


def lang_of(x: str | None) -> str:
    x = (x or "en").lower()[:2]
    return x if x in LANGS else "en"


# ------------------------------------------------------------------ alerts


def alert_facts(a, baby: m.Baby | None) -> dict:
    """Facts for one alert (contract Alert or a stored row)."""
    reasons = [r if isinstance(r, dict) else r.model_dump(mode="json") for r in (a.reasons or [])]
    sev = a.severity.value if hasattr(a.severity, "value") else a.severity
    conf = a.confidence.level.value if hasattr(a, "confidence") else a.confidence_level
    ts = getattr(a, "ts", None)
    return {k: v for k, v in {
        "name": baby.name if baby else "Baby", "sex": baby.sex if baby else None,
        "severity": sev, "category": a.category, "title": a.title, "message": a.message,
        "reasons": [{k2: v2 for k2, v2 in r.items() if k2 in ("signal", "observed", "usual") and v2} for r in reasons],
        "confidence": conf, "action": a.recommended_action,
        "time": to_utc(ts).astimezone(tz()).strftime("%H:%M") if ts else None,
    }.items() if v not in (None, [], "")}


def _split(text: str, fallback_title: str) -> tuple[str, str]:
    lines = [x.strip() for x in text.strip().splitlines() if x.strip()]
    if len(lines) >= 2:
        return lines[0][:300], " ".join(lines[1:])
    return fallback_title, text.strip()


async def alert_text(session: AsyncSession, alert_id: uuid.UUID, facts: dict, lang: str, *, wait: float | None) -> m.AlertText:
    """The alert in `lang`, cached. wait=None: no model (instant); otherwise how long the model may take."""
    cached = await session.get(m.AlertText, (alert_id, lang))
    if cached is not None:
        return cached
    if lang == "en" and (wait is None or not writer().has_model):
        title, message, source = facts["title"], facts["message"], "engine"
    elif wait is None or not writer().has_model:
        title, message = _split(templates.alert(facts, lang), facts["title"])
        source = "template"
    else:
        w = await writer().write("alert", facts, lang, confidence=facts.get("confidence"), timeout_s=wait)
        title, message = _split(w.text, facts["title"])
        source = w.source
    row = m.AlertText(alert_id=alert_id, lang=lang, title=title, message=message, source=source)
    if source != "engine":
        session.add(row)
        await session.flush()
    return row


async def tokens_by_lang(session: AsyncSession, baby_id: uuid.UUID, user_ids: list[uuid.UUID] | None = None,
                         alert=None, now: datetime | None = None) -> dict[str, list[str]]:
    from .alerting import AlertPrefs, wants

    from .roles import role_sees_alert

    q = (select(m.PushToken.token, m.Membership.prefs, m.User.language, m.Membership.role)
         .join(m.Membership, m.Membership.user_id == m.PushToken.user_id)
         .join(m.User, m.User.id == m.PushToken.user_id)
         .where(m.Membership.baby_id == baby_id))
    if user_ids is not None:
        q = q.where(m.PushToken.user_id.in_(user_ids))
    out: dict[str, list[str]] = {}
    for token, prefs, lang, role in (await session.execute(q)).all():
        p = AlertPrefs.model_validate(prefs or {})
        if p.paused:  # this person stopped alerts on their phone until they resume
            continue
        if alert is not None and not role_sees_alert(role, alert.category):
            continue
        if alert is None or wants(p, alert, now or datetime.now(timezone.utc)):
            out.setdefault(lang_of(lang), []).append(token)
    return out


async def push_alert(session: AsyncSession, env: AlertEnvelope, notifier: Notifier) -> None:
    """One push per language. Emergencies use the template at once; others may wait briefly for the model."""
    a = env.payload
    if a.severity == Severity.info:
        return
    baby = await session.get(m.Baby, env.baby_id)
    facts = alert_facts(a, baby) | {"time": to_utc(env.ts).astimezone(tz()).strftime("%H:%M")}
    wait = None if a.severity == Severity.emergency else PUSH_MODEL_TIMEOUT
    groups = await tokens_by_lang(session, env.baby_id, alert=a, now=env.ts)
    for lang, tokens in groups.items():
        t = await alert_text(session, a.alert_id, facts, lang, wait=wait)
        await notifier.send(PushMessage(
            tokens=tokens, title=t.title, body=t.message,
            data={"alert_id": str(a.alert_id), "baby_id": str(env.baby_id), "severity": a.severity.value, "kind": "alert"},
            urgent=a.severity in (Severity.urgent, Severity.emergency),
            # Urgent alerts wake the app itself, which opens the full-screen alarm (no small notification first).
            data_only=a.severity in (Severity.urgent, Severity.emergency)))
    await session.commit()


async def notify_people(session: AsyncSession, notifier: Notifier, baby_id: uuid.UUID, user_ids: list[uuid.UUID] | None,
                        kind: str, data: dict, **kw) -> None:
    """A caregiver prompt (dose, routine, voice note) in each person's language."""
    for lang, tokens in (await tokens_by_lang(session, baby_id, user_ids)).items():
        title, body = templates.notify(kind, lang, **kw)
        await notifier.send(PushMessage(tokens, title, body, data, False))


class AlertTextOut(BaseModel):
    title: str
    message: str
    source: str
    lang: str


@router.get("/babies/{baby_id}/alerts/{alert_id}/text", response_model=AlertTextOut)
async def get_alert_text(alert_id: uuid.UUID, lang: str = "en", access: Access = Depends(baby_access),
                         session: AsyncSession = Depends(get_session)):
    """The alert in the reader's language (the app asks when a live alert arrives)."""
    access.require(Perm.view_alerts)
    a = await session.get(m.Alert, alert_id)
    if a is None or a.baby_id != access.baby_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "alert not found")
    lang = lang_of(lang)
    t = await alert_text(session, a.id, alert_facts(a, await session.get(m.Baby, a.baby_id)), lang,
                         wait=None if a.severity == "emergency" else 6.0)
    await session.commit()
    return AlertTextOut(title=t.title, message=t.message, source=t.source, lang=lang)


# ------------------------------------------------------------------ language of the signed-in person


class MeIn(BaseModel):
    language: str | None = Field(default=None, pattern="^(en|hi|ta)$")
    name: str | None = Field(default=None, min_length=1, max_length=120)


@router.patch("/me")
async def patch_me(body: MeIn, session: AsyncSession = Depends(get_session),
                   user: m.User = Depends(current_user)):
    u = await session.get(m.User, user.id)
    if body.language:
        u.language = body.language
    if body.name:
        u.name = body.name
    await session.commit()
    return {"id": str(u.id), "name": u.name, "email": u.email, "language": u.language}


# ------------------------------------------------------------------ the day in facts


def _bounds(day: date) -> tuple[datetime, datetime]:
    start = datetime.combine(day, time(0), tz())
    return to_utc(start), to_utc(start + timedelta(days=1))


async def day_facts(session: AsyncSession, baby: m.Baby, day: date, now: datetime | None = None) -> dict:
    from .health import age_months
    from .medicines import doses_today

    now = to_utc(now or datetime.now(timezone.utc))
    start, end = _bounds(day)
    end_eff = min(end, now)
    readings = (await session.execute(
        select(m.Reading.ts, m.Reading.sleep_state, m.Reading.cry_seconds).where(
            m.Reading.baby_id == baby.id, m.Reading.ts >= start, m.Reading.ts < end_eff).order_by(m.Reading.ts)
    )).all()
    minutes = {}
    for ts, sleep, cry in readings:  # several room phones: one value per minute
        k = to_utc(ts).replace(second=0, microsecond=0)
        prev = minutes.get(k)
        minutes[k] = (sleep == "asleep" or (prev and prev[0]), max(cry or 0, prev[1] if prev else 0))
    asleep = sorted(k for k, (s, _) in minutes.items() if s)
    naps, run_start, last = 0, None, None
    for k in asleep:
        if last is None or k - last > timedelta(minutes=5):
            if run_start and last - run_start >= timedelta(minutes=15) and 7 <= run_start.astimezone(tz()).hour < 19:
                naps += 1
            run_start = k
        last = k
    if run_start and last and last - run_start >= timedelta(minutes=15) and 7 <= run_start.astimezone(tz()).hour < 19:
        naps += 1
    facts: dict = {"name": baby.name, "sex": baby.sex, "date": day.isoformat(), "weekday": day.strftime("%A"),
                   "age_months": int(age_months(baby.date_of_birth, day))}
    if len(minutes) >= 60:
        facts["sleep_hours"] = round(len(asleep) / 60, 1)
        facts["naps"] = naps
        facts["cry_minutes"] = round(sum(c for _, c in minutes.values()) / 60)
        usual = await _usual_cry(session, baby.id, day, until=end_eff.astimezone(tz()).time() if end_eff < end else None)
        if usual is not None:
            facts["usual_cry_minutes"] = usual
    logs = (await session.execute(
        select(m.CareLog.kind, m.CareLog.payload, m.CareLog.ts).where(
            m.CareLog.baby_id == baby.id, m.CareLog.ts >= start, m.CareLog.ts < end_eff)
    )).all()
    feeds = [p for k, p, _ in logs if k == "feed"]
    if feeds:
        facts["feeds"] = len(feeds)
        ml = sum(p.get("amount_ml") or 0 for p in feeds if p.get("method") == "bottle")
        if ml:
            facts["bottle_ml"] = round(ml)
        solids = sorted({p.get("food") for p in feeds if p.get("method") == "solids" and p.get("food")})
        if solids:
            facts["solids"] = solids
    diapers = [p for k, p, _ in logs if k == "diaper"]
    if diapers:
        facts["wet_diapers"] = sum(1 for p in diapers if p.get("wet"))
        facts["dirty_diapers"] = sum(1 for p in diapers if p.get("dirty"))
    temps = [p.get("celsius") for k, p, _ in logs if k == "temperature" and p.get("celsius")]
    if temps:
        facts["max_temp"] = max(temps)
    acts = sorted({p.get("activity") for k, p, _ in logs if k == "activity" and p.get("activity") in ("bath", "tummy_time", "outdoor", "play")})
    if acts:
        facts["activities"] = acts
    doses = [d for d in await doses_today(session, baby.id, end_eff - timedelta(seconds=1)) if d["kind"] == "scheduled"]
    if doses:
        meds: dict[str, dict] = {}
        for d in doses:
            x = meds.setdefault(d["name"], {"name": d["name"], "planned": 0, "given": 0})
            if d["status"] in ("upcoming", "due") and end_eff < end:
                continue  # not due yet today
            x["planned"] += 1
            x["given"] += d["status"] == "given"
        facts["medicines"] = [v for v in meds.values() if v["planned"]]
    alerts = (await session.execute(
        select(m.Alert.ts, m.Alert.title, m.Alert.severity).where(
            m.Alert.baby_id == baby.id, m.Alert.ts >= start, m.Alert.ts < end_eff, m.Alert.severity != "info")
        .order_by(m.Alert.ts)
    )).all()
    facts["alerts"] = [{"time": to_utc(t).astimezone(tz()).strftime("%H:%M"), "title": ti, "severity": sv} for t, ti, sv in alerts]
    from .growth import BY_CODE

    ms = (await session.execute(select(m.MilestoneRecord.code).where(
        m.MilestoneRecord.baby_id == baby.id, m.MilestoneRecord.achieved_on == day))).scalars().all()
    if ms:
        facts["milestones"] = [BY_CODE[c][1] for c in ms if c in BY_CODE]
    return {k: v for k, v in facts.items() if v not in (None, [])}


async def _usual_cry(session: AsyncSession, baby_id: uuid.UUID, day: date, until: time | None) -> int | None:
    """Average crying minutes on the previous 7 full days (up to the same time of day if `until`)."""
    totals = []
    for i in range(1, 8):
        d = day - timedelta(days=i)
        s, e = _bounds(d)
        if until:
            e = to_utc(datetime.combine(d, until, tz()))
        row = (await session.execute(
            select(func.count(), func.sum(m.Reading.cry_seconds)).where(
                m.Reading.baby_id == baby_id, m.Reading.ts >= s, m.Reading.ts < e))).one()
        n, cry = row
        full = (e - s).total_seconds() / 60
        if n and n >= full * 0.7:
            totals.append((cry or 0) / 60)
    return round(sum(totals) / len(totals)) if len(totals) >= 3 else None


# ------------------------------------------------------------------ daily story


@router.get("/babies/{baby_id}/story")
async def story(day: date | None = None, lang: str | None = None, access: Access = Depends(baby_access),
                session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    now = datetime.now(timezone.utc)
    today = now.astimezone(tz()).date()
    day = day or today
    if day > today:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "that day hasn't happened yet")
    lang = lang_of(lang or access.user.language)
    cached = await session.get(m.Story, (access.baby_id, day, lang))
    fresh = cached and (day < today or now - to_utc(cached.created_at) < timedelta(minutes=30))
    if fresh and (day < today or to_utc(cached.created_at).astimezone(tz()).date() == today):
        return {"day": day.isoformat(), "lang": lang, "text": cached.text, "source": cached.source, "facts": cached.facts}
    baby = await session.get(m.Baby, access.baby_id)
    facts = await day_facts(session, baby, day, now)
    if day == today:
        facts["so_far"] = True
    w = await writer().write("story", facts, lang)
    if cached:
        cached.text, cached.source, cached.facts, cached.created_at = w.text, w.source, facts, now
    else:
        session.add(m.Story(baby_id=baby.id, day=day, lang=lang, text=w.text, source=w.source, facts=facts))
    await session.commit()
    return {"day": day.isoformat(), "lang": lang, "text": w.text, "source": w.source, "facts": facts}


# ------------------------------------------------------------------ Ask NOEMA

# Checked in order; the first intent with a matching word wins.
INTENT_WORDS: list[tuple[str, tuple[str, ...]]] = [
    ("next_nap", ("next nap", "nap next", "when will", "agli", "अगली झपकी", "अगली नींद", "அடுத்த")),
    ("last_night", ("last night", "kal raat", "कल रात", "நேற்றிரவு", "நேற்று இரவு")),
    ("medicine", ("medicine", "dose", "calpol", "syrup", "drops", "dawa", "dawai", "दवा", "दवाई", "மருந்து")),
    ("temperature", ("fever", "temperature", "temp", "bukhar", "बुख़ार", "बुखार", "तापमान", "காய்ச்சல்", "வெப்பநிலை")),
    ("diapers", ("diaper", "nappy", "poop", "potty", "pee", "डायपर", "टट्टी", "டயப்பர்")),
    ("last_feed", ("feed", "eat", "ate", "milk", "bottle", "food", "hungry", "doodh", "khana", "दूध", "खाना", "पिया",
                   "உணவு", "சாப்பிட்", "பால்")),
    ("crying", ("cry", "cried", "crying", "rona", "roya", "रो", "அழு")),
    ("alerts", ("alert", "happen", "anything", "warning", "चेतावनी", "कुछ हुआ", "எச்சரிக்கை")),
    ("who_with", ("with him", "with her", "with the baby", "someone with", "anyone with", "nanny", "alone", "साथ", "अकेल",
                  "உடன் யார", "தனியாக")),
    ("sleep_today", ("sleep", "slept", "nap", "neend", "soya", "नींद", "सोया", "सोई", "தூங்", "தூக்கம்")),
    ("status_now", ("now", "right now", "doing", "how is", "abhi", "अभी", "कैसा", "कैसी", "இப்போது", "எப்படி")),
]


def detect_intent(question: str) -> str:
    q = question.lower()
    for intent, words in INTENT_WORDS:
        if any(w in q for w in words):
            return intent
    return "unknown"


async def _latest(session: AsyncSession, baby_id: uuid.UUID, now: datetime):
    return (await session.execute(
        select(m.Reading).where(m.Reading.baby_id == baby_id, m.Reading.ts >= now - timedelta(minutes=6))
        .order_by(m.Reading.ts.desc()).limit(1))).scalar_one_or_none()


def _ago(minutes: int) -> str:
    return f"{minutes // 60} h {minutes % 60} min" if minutes >= 60 else f"{minutes} min"


async def ask_facts(session: AsyncSession, baby: m.Baby, question: str, now: datetime) -> dict:
    from .medicines import doses_today

    intent = detect_intent(question)
    local = now.astimezone(tz())
    hm = lambda t: to_utc(t).astimezone(tz()).strftime("%H:%M")  # noqa: E731
    start, _ = _bounds(local.date())
    d: dict = {}
    if intent in ("status_now", "who_with"):
        r = await _latest(session, baby.id, now)
        if r is not None:
            # Asleep/awake only when the camera sees the baby (same rule as the home screen).
            state = ("crying" if (r.cry_seconds or 0) >= 20
                     else "unseen" if r.camera_blocked or (r.baby_in_view or 0) < 0.5 else r.sleep_state)
            if intent == "status_now":
                dev = await session.get(m.Device, r.device_id)
                d = {"state": state, "room": dev.room if dev else None, "adult_present": (r.adult_present or 0) >= 0.5}
                prev = (await session.execute(
                    select(m.Reading.ts).where(m.Reading.baby_id == baby.id, m.Reading.ts >= now - timedelta(hours=6),
                                               m.Reading.sleep_state != r.sleep_state).order_by(m.Reading.ts.desc()).limit(1)
                )).scalar_one_or_none()
                if prev and state not in ("crying", "unseen"):
                    d["since"] = hm(prev + timedelta(minutes=1))
            else:
                carer = (await session.execute(
                    select(m.User.name).join(m.Membership, m.Membership.user_id == m.User.id).where(
                        m.Membership.baby_id == baby.id, m.Membership.role == "caregiver").limit(1))).scalar_one_or_none()
                d = {"adult_present": (r.adult_present or 0) >= 0.5, "caregiver": carer.split(" (")[0] if carer else None}
    elif intent == "last_feed":
        rows = (await session.execute(
            select(m.CareLog.ts, m.CareLog.payload).where(m.CareLog.baby_id == baby.id, m.CareLog.kind == "feed",
                                                         m.CareLog.ts <= now).order_by(m.CareLog.ts.desc()).limit(30))).all()
        if rows:
            ts, p = rows[0]
            mins = int((now - to_utc(ts)).total_seconds() // 60)
            d = {"time": hm(ts), "method": p.get("method"), "amount_ml": p.get("amount_ml"), "ago": _ago(mins),
                 "feeds_today": sum(1 for t, _ in rows if to_utc(t) >= start)}
    elif intent in ("sleep_today", "crying"):
        f = await day_facts(session, baby, local.date(), now)
        if intent == "sleep_today" and "sleep_hours" in f:
            r = await _latest(session, baby.id, now)
            d = {"sleep_hours": f["sleep_hours"], "naps": f.get("naps"), "asleep_now": (r.sleep_state == "asleep") if r else None}
        elif intent == "crying" and "cry_minutes" in f:
            d = {"cry_minutes_today": f["cry_minutes"], "usual_minutes": f.get("usual_cry_minutes")}
    elif intent == "last_night":
        s = to_utc(datetime.combine(local.date() - timedelta(days=1), time(19), tz()))
        e = to_utc(datetime.combine(local.date(), time(7), tz()))
        rows = (await session.execute(select(m.Reading.ts, m.Reading.sleep_state).where(
            m.Reading.baby_id == baby.id, m.Reading.ts >= s, m.Reading.ts < e).order_by(m.Reading.ts))).all()
        if len(rows) >= 120:
            asleep = {to_utc(t).replace(second=0) for t, st in rows if st == "asleep"}
            wakings, prev = 0, None
            for t, st in rows:
                if prev == "asleep" and st != "asleep":
                    wakings += 1
                prev = st
            d = {"night_sleep_hours": round(len(asleep) / 60, 1), "wakings": wakings}
    elif intent == "diapers":
        rows = (await session.execute(select(m.CareLog.ts, m.CareLog.payload).where(
            m.CareLog.baby_id == baby.id, m.CareLog.kind == "diaper", m.CareLog.ts >= start, m.CareLog.ts <= now)
            .order_by(m.CareLog.ts))).all()
        d = {"wet": sum(1 for _, p in rows if p.get("wet")), "dirty": sum(1 for _, p in rows if p.get("dirty"))}
        if rows:
            d["last_time"] = hm(rows[-1][0])
    elif intent == "medicine":
        d = {"doses": [{"name": x["name"], "time": x["time_of_day"], "status": x["status"]}
                       for x in await doses_today(session, baby.id, now) if x["kind"] == "scheduled"]}
    elif intent == "next_nap":
        from .insights import next_nap

        nap = await next_nap(session, baby.id, now)
        if nap:
            mid = datetime.fromisoformat(nap["from"]) + timedelta(minutes=15)
            d = {"time": hm(mid), "kind": nap["kind"]}
    elif intent == "temperature":
        row = (await session.execute(select(m.CareLog.ts, m.CareLog.payload).where(
            m.CareLog.baby_id == baby.id, m.CareLog.kind == "temperature", m.CareLog.ts >= now - timedelta(hours=24))
            .order_by(m.CareLog.ts.desc()).limit(1))).first()
        if row:
            d = {"last_c": row[1].get("celsius"), "time": hm(row[0])}
    elif intent == "alerts":
        rows = (await session.execute(select(m.Alert.ts, m.Alert.title, m.Alert.status).where(
            m.Alert.baby_id == baby.id, m.Alert.ts >= start, m.Alert.severity != "info").order_by(m.Alert.ts.desc()).limit(5))).all()
        d = {"items": [{"time": hm(t), "title": ti, "status": st} for t, ti, st in rows]}
    else:
        d = {"today": await day_facts(session, baby, local.date(), now)}
    return {"question": question, "intent": intent, "name": baby.name, "sex": baby.sex, "now": local.strftime("%H:%M"),
            "data": {k: v for k, v in d.items() if v is not None}}


class AskIn(BaseModel):
    question: str = Field(min_length=1, max_length=500)
    lang: str | None = None
    assistant: bool = False  # asked in the app's AI tab: Gemini answers every question (still checked by the guard)


@router.post("/babies/{baby_id}/ask")
async def ask(body: AskIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Ask NOEMA: answered from this baby's records only."""
    access.require(Perm.view_care_logs)
    baby = await session.get(m.Baby, access.baby_id)
    now = datetime.now(timezone.utc)
    facts = await ask_facts(session, baby, body.question.strip(), now)
    lang = lang_of(body.lang or access.user.language)
    # Open questions may use the larger fallback model; known intents stay on the Reasoner / templates.
    w = await writer().write("answer", facts, lang, use_gemini=body.assistant or facts["intent"] == "unknown")
    return {"answer": w.text, "intent": facts["intent"], "source": w.source, "lang": lang, "facts": facts["data"]}
