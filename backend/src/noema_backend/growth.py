"""Growth on WHO charts, and the milestone checklist.

Growth: WHO Child Growth Standards (2006), LMS tables by month, 0-24 months
(reference/who_growth.json, converted from WHO's published z-score tables).
Milestones: short versions of the CDC/AAP "Learn the Signs. Act Early." checklists (2022),
which list what most children (75%) do by each age. A missing milestone is a reason to
talk to the doctor, not a diagnosis.
"""

from __future__ import annotations

import json
import math
import uuid
from datetime import date, datetime, timedelta, timezone
from functools import lru_cache
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertEnvelope, AlertReason, CareLogEnvelope, Severity

from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_session
from .health import age_months, make_alert, recent_alert
from .ingest import to_utc
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["growth & milestones"])

MEASURES = {"weight": ("wfa", "weight_kg", "kg"), "length": ("lhfa", "height_cm", "cm"), "head": ("hcfa", "head_cm", "cm")}
CURVE_Z = {"p3": -1.881, "p15": -1.036, "p50": 0.0, "p85": 1.036, "p97": 1.881}


@lru_cache
def who_tables() -> dict:
    return json.loads((Path(__file__).parent / "reference" / "who_growth.json").read_text(encoding="utf-8"))


def _lms(measure: str, sex: str, months: float) -> tuple[float, float, float] | None:
    table = who_tables()["tables"].get(f"{MEASURES[measure][0]}_{'female' if sex == 'female' else 'male'}")
    if not table or months < 0 or months > table[-1][0]:
        return None
    lo = int(math.floor(months))
    hi = min(lo + 1, int(table[-1][0]))
    f = months - lo
    a, b = table[lo], table[hi]
    return tuple(a[i] + (b[i] - a[i]) * f for i in (1, 2, 3))  # type: ignore[return-value]


def z_score(measure: str, sex: str, months: float, value: float) -> float | None:
    lms = _lms(measure, sex, months)
    if lms is None or value <= 0:
        return None
    L, M, S = lms
    return math.log(value / M) / S if abs(L) < 1e-9 else ((value / M) ** L - 1) / (L * S)


def value_at(measure: str, sex: str, months: float, z: float) -> float | None:
    lms = _lms(measure, sex, months)
    if lms is None:
        return None
    L, M, S = lms
    return M * math.exp(S * z) if abs(L) < 1e-9 else M * (1 + L * S * z) ** (1 / L)


def percentile(z: float) -> float:
    return 50 * (1 + math.erf(z / math.sqrt(2)))


async def _growth_logs(session: AsyncSession, baby_id: uuid.UUID) -> list[tuple[datetime, dict]]:
    rows = (await session.execute(
        select(m.CareLog.ts, m.CareLog.payload).where(m.CareLog.baby_id == baby_id, m.CareLog.kind == "growth")
        .order_by(m.CareLog.ts)
    )).all()
    return [(to_utc(ts), p) for ts, p in rows]


@router.get("/babies/{baby_id}/growth")
async def growth(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    baby = await session.get(m.Baby, access.baby_id)
    sex = baby.sex or "male"
    points = []
    for ts, p in await _growth_logs(session, baby.id):
        mo = age_months(baby.date_of_birth, ts.astimezone(tz()).date())
        pt = {"date": ts.astimezone(tz()).date().isoformat(), "age_months": round(mo, 2), "note": p.get("note")}
        for measure, (_, key, _unit) in MEASURES.items():
            v = p.get(key)
            z = z_score(measure, sex, mo, v) if v else None
            pt[measure] = v
            pt[f"{measure}_percentile"] = round(percentile(z), 1) if z is not None else None
        points.append(pt)
    curves = {}
    for measure in MEASURES:
        curves[measure] = [{"month": mo, **{k: round(value_at(measure, sex, mo, z), 2) for k, z in CURVE_Z.items()}}
                           for mo in range(0, 25)]
    return {"sex": sex, "units": {k: v[2] for k, v in MEASURES.items()}, "points": points, "curves": curves,
            "source": who_tables()["source"]}


async def growth_alerts(session: AsyncSession, env: CareLogEnvelope, baby: m.Baby) -> list[AlertEnvelope]:
    """Weight below the 3rd centile, or falling across two centile lines."""
    p = env.payload
    if not p.weight_kg:
        return []
    sex = baby.sex or "male"
    when = to_utc(p.occurred_at)
    mo = age_months(baby.date_of_birth, when.astimezone(tz()).date())
    z = z_score("weight", sex, mo, p.weight_kg)
    if z is None:
        return []
    reasons = [AlertReason(signal="weight", observed=f"{p.weight_kg:g} kg ({percentile(z):.0f}th centile)",
                           usual="between the 3rd and 97th centile")]
    earlier = [(ts, pl) for ts, pl in await _growth_logs(session, baby.id)
               if pl.get("weight_kg") and timedelta(days=45) <= when - ts <= timedelta(days=240)]
    drop = None
    if earlier:
        ts0, pl0 = earlier[0]
        z0 = z_score("weight", sex, age_months(baby.date_of_birth, ts0.astimezone(tz()).date()), pl0["weight_kg"])
        if z0 is not None and z0 - z >= 1.33:
            drop = (ts0, percentile(z0))
    if z >= -1.881 and drop is None:
        return []
    if await recent_alert(session, baby.id, "health:growth", when - timedelta(days=14)):
        return []
    if drop:
        reasons.append(AlertReason(signal="was", observed=f"{drop[1]:.0f}th centile on {drop[0]:%d %b}"))
        msg = (f"{baby.name}'s weight has dropped from the {drop[1]:.0f}th to the {percentile(z):.0f}th centile. "
               "Crossing two centile lines is worth showing your doctor.")
    else:
        msg = f"{baby.name}'s weight is below the 3rd centile for age on the WHO chart. Show this to your doctor."
    return [make_alert(baby.id, env.ts, Severity.watch, "health:growth", f"Weight check for {baby.name}", msg, reasons,
                       "Mention it at the next doctor visit (or book one).", 0.65, [env.id])]


# ------------------------------------------------------------------ milestones

# (code, age band in months, text, talk-to-doctor-if-not-seen-by months or None)
MILESTONES: tuple[tuple[str, int, str, int | None], ...] = (
    ("m2_face", 2, "Looks at your face", None),
    ("m2_smile", 2, "Smiles when you talk or smile at them", 3),
    ("m2_coo", 2, "Makes sounds other than crying (cooing)", None),
    ("m2_head_up", 2, "Holds head up during tummy time", None),
    ("m4_smile_self", 4, "Smiles on their own to get your attention", None),
    ("m4_chuckle", 4, "Chuckles when you try to make them laugh", None),
    ("m4_head_steady", 4, "Holds head steady without support when held", 5),
    ("m4_hands_mouth", 4, "Brings hands to mouth", None),
    ("m4_holds_toy", 4, "Holds a toy put in their hand", None),
    ("m6_knows", 6, "Knows familiar people", None),
    ("m6_laughs", 6, "Laughs", 7),
    ("m6_turns", 6, "Takes turns making sounds with you", None),
    ("m6_rolls", 6, "Rolls from tummy to back", 7),
    ("m6_pushes_up", 6, "Pushes up with straight arms when on tummy", None),
    ("m6_leans", 6, "Leans on hands to support themselves when sitting", None),
    ("m9_strangers", 9, "Is shy, clingy or fearful around strangers", None),
    ("m9_babble", 9, "Makes sounds like \"mamamama\" and \"babababa\"", 12),
    ("m9_name", 9, "Looks when you call their name", 12),
    ("m9_sits_up", 9, "Gets to a sitting position by themselves", None),
    ("m9_sits", 9, "Sits without support", 10),
    ("m9_hand_to_hand", 9, "Moves things from one hand to the other", None),
    ("m12_games", 12, "Plays games with you, like pat-a-cake", None),
    ("m12_wave", 12, "Waves bye-bye", 15),
    ("m12_mama", 12, "Calls a parent \"mama\", \"dada\" or another special name", None),
    ("m12_pulls_up", 12, "Pulls up to stand", 13),
    ("m12_cruises", 12, "Walks holding on to furniture", None),
    ("m12_pincer", 12, "Picks things up between thumb and pointer finger", None),
    ("m15_shows", 15, "Shows you an object they like", None),
    ("m15_words", 15, "Tries to say one or two words besides \"mama\" or \"dada\"", 16),
    ("m15_points_ask", 15, "Points to ask for something or to get help", None),
    ("m15_steps", 15, "Takes a few steps on their own", None),
    ("m15_finger_food", 15, "Uses fingers to feed themselves", None),
    ("m18_points_show", 18, "Points to show you something interesting", None),
    ("m18_three_words", 18, "Tries to say three or more words besides \"mama\" or \"dada\"", None),
    ("m18_directions", 18, "Follows one-step directions without gestures", None),
    ("m18_walks", 18, "Walks without holding on", 18),
    ("m18_scribbles", 18, "Scribbles", None),
    ("m18_spoon", 18, "Tries to use a spoon", None),
    ("m24_notices", 24, "Notices when others are hurt or upset", None),
    ("m24_book", 24, "Points to things in a book when you ask", None),
    ("m24_two_words", 24, "Says at least two words together, like \"more milk\"", 25),
    ("m24_kicks", 24, "Kicks a ball", None),
    ("m24_runs", 24, "Runs", None),
    ("m24_eats_spoon", 24, "Eats with a spoon", None),
)
BY_CODE = {c: (band, text, flag) for c, band, text, flag in MILESTONES}


@router.get("/babies/{baby_id}/milestones")
async def milestones(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    baby = await session.get(m.Baby, access.baby_id)
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    age = age_months(baby.date_of_birth, today)
    done = {r.code: r for r in (await session.execute(
        select(m.MilestoneRecord).where(m.MilestoneRecord.baby_id == baby.id))).scalars()}
    items = []
    for code, band, text, flag in MILESTONES:
        if band > age + 4:  # show the current band and the next one
            continue
        r = done.get(code)
        state = "done" if r else "talk_to_doctor" if flag and age >= flag else "not_yet"
        items.append({"code": code, "band_months": band, "text": text, "status": state,
                      "achieved_on": r.achieved_on.isoformat() if r else None,
                      "photo_id": str(r.photo_id) if r and r.photo_id else None,
                      "clip_id": str(r.clip_id) if r and r.clip_id else None, "flag_after_months": flag})
    flagged = [i["text"] for i in items if i["status"] == "talk_to_doctor"]
    return {"age_months": round(age, 1), "items": items, "talk_to_doctor": flagged,
            "note": "Most babies (75%) do these by the age shown. Every baby is different; if something isn't "
                    "happening yet, mention it to your doctor. Losing skills a baby had is always worth a call.",
            "source": "CDC/AAP Learn the Signs. Act Early. (2022), shortened"}


class MilestoneIn(BaseModel):
    achieved_on: date | None = None
    photo_id: uuid.UUID | None = None
    clip_id: uuid.UUID | None = None
    note: str | None = None


@router.put("/babies/{baby_id}/milestones/{code}")
async def mark_milestone(code: str, body: MilestoneIn, access: Access = Depends(baby_access),
                         session: AsyncSession = Depends(get_session)):
    access.require(Perm.write_care_logs)
    if code not in BY_CODE:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "unknown milestone")
    r = (await session.execute(select(m.MilestoneRecord).where(
        m.MilestoneRecord.baby_id == access.baby_id, m.MilestoneRecord.code == code))).scalar_one_or_none()
    if r is None:
        r = m.MilestoneRecord(baby_id=access.baby_id, code=code, achieved_on=date.today())
        session.add(r)
    r.achieved_on = body.achieved_on or datetime.now(timezone.utc).astimezone(tz()).date()
    r.photo_id, r.clip_id, r.note = body.photo_id, body.clip_id, body.note
    await session.commit()
    return {"code": code, "achieved_on": r.achieved_on.isoformat()}


@router.delete("/babies/{baby_id}/milestones/{code}", status_code=204)
async def unmark_milestone(code: str, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.write_care_logs)
    r = (await session.execute(select(m.MilestoneRecord).where(
        m.MilestoneRecord.baby_id == access.baby_id, m.MilestoneRecord.code == code))).scalar_one_or_none()
    if r:
        await session.delete(r)
        await session.commit()
