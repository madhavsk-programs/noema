"""Cry patterns: when the baby cries, how long, why it seems to be, and how that is changing.

Built from the room phone's minute readings (cry seconds) and its cry events (start with a reason hint, end with the
duration). The findings are plain sentences from fixed templates (no model), in the reader's language.
"""

from __future__ import annotations

from collections import Counter
from datetime import date, datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_session
from .ingest import to_utc
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["crying"])

REASONS = ("hungry", "tired", "discomfort", "pain", "attention", "unknown")
REASON_NAMES = {
    "en": {"hungry": "hunger", "tired": "tiredness", "discomfort": "discomfort", "pain": "pain", "attention": "wanting company",
           "unknown": "unclear"},
    "hi": {"hungry": "भूख", "tired": "थकान", "discomfort": "बेचैनी", "pain": "दर्द", "attention": "साथ चाहना", "unknown": "साफ़ नहीं"},
    "ta": {"hungry": "பசி", "tired": "சோர்வு", "discomfort": "அசௌகரியம்", "pain": "வலி", "attention": "அருகில் யாராவது வேண்டும்",
           "unknown": "தெளிவில்லை"},
}
T = {
    "en": {
        "peak": "Most crying happens between {a} and {b} ({pct}% of it): {name}'s fussy time.",
        "reason": "Most cries sound like {reason} ({pct}%).",
        "up": "Crying is up {pct}% on last week ({now} min a day, was {before}).",
        "down": "Crying is down {pct}% on last week ({now} min a day, was {before}).",
        "same": "Crying is about the same as last week (about {now} min a day).",
        "pain": "{n} pain-like cries at night in the last 7 days. Teething or an ear problem? Check {name}'s temperature.",
        "night": "{pct}% of crying is at night (10 pm to 6 am).",
        "spike": "Another spike around {h}, when {name} wakes in the night.",
    },
    "hi": {
        "peak": "सबसे ज़्यादा रोना {a} से {b} के बीच होता है ({pct}%): यह {name} का चिड़चिड़ा समय है।",
        "reason": "ज़्यादातर रोना {reason} जैसा लगता है ({pct}%)।",
        "up": "पिछले हफ़्ते से रोना {pct}% बढ़ा है (रोज़ {now} मिनट, पहले {before})।",
        "down": "पिछले हफ़्ते से रोना {pct}% घटा है (रोज़ {now} मिनट, पहले {before})।",
        "same": "रोना पिछले हफ़्ते जैसा ही है (रोज़ लगभग {now} मिनट)।",
        "pain": "पिछले 7 दिनों में रात को {n} बार दर्द जैसा रोना। दाँत निकल रहे हैं या कान में तकलीफ़? {name} का बुख़ार देखें।",
        "night": "{pct}% रोना रात में होता है (रात 10 से सुबह 6)।",
        "spike": "{h} के आसपास एक और उछाल, जब {name} रात में जागता है।",
    },
    "ta": {
        "peak": "அதிக அழுகை {a} முதல் {b} வரை ({pct}%): இது {name}-இன் சிணுங்கும் நேரம்.",
        "reason": "பெரும்பாலான அழுகை {reason} போல் தெரிகிறது ({pct}%).",
        "up": "கடந்த வாரத்தை விட அழுகை {pct}% அதிகம் (நாளுக்கு {now} நிமிடம், முன்பு {before}).",
        "down": "கடந்த வாரத்தை விட அழுகை {pct}% குறைவு (நாளுக்கு {now} நிமிடம், முன்பு {before}).",
        "same": "அழுகை கடந்த வாரம் போலவே (நாளுக்கு சுமார் {now} நிமிடம்).",
        "pain": "கடந்த 7 நாட்களில் இரவில் {n} முறை வலி போன்ற அழுகை. பல் முளைக்கிறதா, காதில் பிரச்சனையா? {name}-இன் வெப்பநிலையைப் பாருங்கள்.",
        "night": "{pct}% அழுகை இரவில் (இரவு 10 முதல் காலை 6 வரை).",
        "spike": "{h} அளவில் மற்றொரு உயர்வு, {name} இரவில் விழிக்கும் போது.",
    },
}


def _hour_label(h: int, lang: str) -> str:
    h %= 24
    if lang != "en":
        return f"{h:02d}:00"
    return "midnight" if h == 0 else "noon" if h == 12 else f"{h % 12} {'am' if h < 12 else 'pm'}"


async def cry_patterns(session: AsyncSession, baby: m.Baby, days: int, now: datetime, lang: str = "en") -> dict:
    lang = lang if lang in T else "en"
    zone = tz()
    end_day = now.astimezone(zone).date()
    start_day = end_day - timedelta(days=days - 1)
    start = to_utc(datetime.combine(start_day, time(0), zone))
    end = to_utc(datetime.combine(end_day + timedelta(days=1), time(0), zone))

    per_hour = [0.0] * 24
    per_day: dict[date, list[float]] = {}  # day -> [cry seconds, minutes covered]
    for ts, cry in (await session.execute(select(m.Reading.ts, m.Reading.cry_seconds).where(
            m.Reading.baby_id == baby.id, m.Reading.ts >= start, m.Reading.ts < end))).all():
        local = to_utc(ts).astimezone(zone)
        per_hour[local.hour] += cry or 0
        d = per_day.setdefault(local.date(), [0.0, 0])
        d[0] += cry or 0
        d[1] += 1
    covered = [d for d, (_, mins) in per_day.items() if mins >= 120] or list(per_day)
    n_days = max(1, len(covered))
    by_hour = [{"hour": h, "avg_min": round(per_hour[h] / 60 / n_days, 1)} for h in range(24)]
    total = sum(per_hour) or 1.0
    best = max(range(24), key=lambda h: per_hour[h] + per_hour[(h + 1) % 24])
    peak_share = (per_hour[best] + per_hour[(best + 1) % 24]) / total
    night_share = sum(per_hour[h] for h in (22, 23, 0, 1, 2, 3, 4, 5)) / total

    daily = []
    d = start_day
    while d <= end_day:
        sec, mins = per_day.get(d, (0.0, 0))
        daily.append({"date": d.isoformat(), "cry_min": round(sec / 60) if mins >= 120 else None})
        d += timedelta(days=1)

    def avg(days_back: range) -> float | None:
        vals = [per_day[x][0] / 60 for x in (end_day - timedelta(days=i) for i in days_back)
                if x in per_day and per_day[x][1] >= 120]
        return round(sum(vals) / len(vals), 1) if vals else None
    this_week, last_week = avg(range(1, 8)), avg(range(8, 15))  # full days only (today is still going)

    events = (await session.execute(select(m.Event.ts, m.Event.payload).where(
        m.Event.baby_id == baby.id, m.Event.kind == "cry", m.Event.ts >= start, m.Event.ts < end))).all()
    starts = [(to_utc(t), p) for t, p in events if (p or {}).get("phase") == "start"]
    ends = [(p or {}).get("duration_s") or 0 for _, p in events if (p or {}).get("phase") == "end"]
    reasons = Counter(((p.get("reason_hint") or {}).get("label") or "unknown") for _, p in starts)
    n_ep = sum(reasons.values())
    week_ago = now - timedelta(days=7)
    pain_nights = sum(1 for t, p in starts if t >= week_ago and (p.get("reason_hint") or {}).get("label") == "pain"
                      and (t.astimezone(zone).hour >= 22 or t.astimezone(zone).hour < 6))

    t = T[lang]
    insights = []
    if sum(per_hour) > 0:
        insights.append(t["peak"].format(a=_hour_label(best, lang), b=_hour_label(best + 2, lang), pct=round(peak_share * 100),
                                         name=baby.name))
    top_hour = max(range(24), key=lambda h: per_hour[h])
    if sum(per_hour) > 0 and top_hour not in (best, (best + 1) % 24) and (top_hour >= 22 or top_hour < 6):
        insights.append(t["spike"].format(h=_hour_label(top_hour, lang), name=baby.name))
    if pain_nights >= 3:
        insights.append(t["pain"].format(n=pain_nights, name=baby.name))
    if n_ep:
        top, c = reasons.most_common(1)[0]
        insights.append(t["reason"].format(reason=REASON_NAMES[lang].get(top, top), pct=round(100 * c / n_ep)))
    if this_week is not None and last_week:
        change = round(100 * (this_week - last_week) / last_week)
        key = "up" if change >= 15 else "down" if change <= -15 else "same"
        insights.append(t[key].format(pct=abs(change), now=round(this_week), before=round(last_week)))
    if sum(per_hour) > 0 and night_share >= 0.2:
        insights.append(t["night"].format(pct=round(night_share * 100)))

    return {
        "from": start_day.isoformat(), "to": end_day.isoformat(), "days": days, "lang": lang,
        "by_hour": by_hour,
        "peak": {"start": best, "end": (best + 2) % 24, "share": round(peak_share, 2)},
        "night_share": round(night_share, 2),
        "daily": daily,
        "this_week_avg_min": this_week, "last_week_avg_min": last_week,
        "episodes": {"count": n_ep, "per_day": round(n_ep / n_days, 1),
                     "avg_min": round(sum(ends) / len(ends) / 60, 1) if ends else None,
                     "longest_min": round(max(ends) / 60, 1) if ends else None},
        "reasons": [{"label": r, "count": reasons.get(r, 0), "share": round(reasons.get(r, 0) / n_ep, 2) if n_ep else 0}
                    for r in REASONS if reasons.get(r)],
        "pain_cries_at_night_7d": pain_nights,
        "insights": insights,
    }


@router.get("/babies/{baby_id}/cry-patterns")
async def get_cry_patterns(days: int = 14, lang: str = "en", access: Access = Depends(baby_access),
                           session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_readings)
    baby = await session.get(m.Baby, access.baby_id)
    return await cry_patterns(session, baby, max(3, min(days, 60)), datetime.now(timezone.utc), lang)
