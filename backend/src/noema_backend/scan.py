"""Prescription scanning: a photo of the doctor's prescription -> medicine cards to review.

Gemini reads the photo into a fixed JSON shape. NOEMA then turns frequencies like "TDS",
"1-0-1" or "every 6 hours" into dose times, runs the dose check, and saves each medicine
as `pending_review`: nothing reaches the caregiver until a parent has checked the card and
approved it. Anything the reader wasn't sure about is flagged on the card.
"""

from __future__ import annotations

import base64
import json
import logging
import re
import uuid
from pathlib import Path
from datetime import datetime, timezone

import httpx
from fastapi import APIRouter, Depends, File, HTTPException, UploadFile, status
from pydantic import BaseModel, Field, ValidationError
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .baseline import tz
from .config import get_settings
from .deps import Access, baby_access, get_session
from .health import save_photo
from .medicines import DoseIn, MedicineIn, med_out, save_medicine
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["medicines"])
log = logging.getLogger(__name__)

PROMPT = """You are reading a doctor's prescription for a baby or young child (it may be handwritten, and may mix English
and Hindi). Extract every medicine. Rules:
- Copy what is written; never guess. If a field can't be read with confidence, set it to null and add its name
  to that medicine's "unclear" list (with a short reason in "unclear_notes").
- name: the medicine as written (brand or generic). ingredient: the generic name if you are sure (e.g. paracetamol).
- strength: as written, e.g. "120 mg/5 ml", "100 mg/ml", "400 IU/ml", "250 mg".
- form: syrup, suspension, drops, tablet, sachet, cream, inhaler, other.
- dose_amount + dose_unit: the amount per dose (unit one of ml, drops, mg, IU, tablet, sachet, puff, apply).
- frequency: as written, e.g. "TDS", "BD", "1-0-1", "every 6 hours", "SOS", "at night".
- times_per_day: number if clear. as_needed: true for SOS/PRN/"if fever".
- duration_days: number of days if written. instructions: e.g. "after food", "if temperature above 100 F".
Also return doctor_name, date and weight_kg if written on the prescription."""

SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "doctor_name": {"type": "STRING", "nullable": True},
        "date": {"type": "STRING", "nullable": True},
        "patient_name": {"type": "STRING", "nullable": True},
        "weight_kg": {"type": "NUMBER", "nullable": True},
        "medicines": {"type": "ARRAY", "items": {
            "type": "OBJECT",
            "properties": {
                "name": {"type": "STRING", "nullable": True},
                "ingredient": {"type": "STRING", "nullable": True},
                "strength": {"type": "STRING", "nullable": True},
                "form": {"type": "STRING", "nullable": True},
                "dose_amount": {"type": "NUMBER", "nullable": True},
                "dose_unit": {"type": "STRING", "nullable": True},
                "frequency": {"type": "STRING", "nullable": True},
                "times_per_day": {"type": "INTEGER", "nullable": True},
                "as_needed": {"type": "BOOLEAN", "nullable": True},
                "duration_days": {"type": "INTEGER", "nullable": True},
                "instructions": {"type": "STRING", "nullable": True},
                "unclear": {"type": "ARRAY", "items": {"type": "STRING"}},
                "unclear_notes": {"type": "STRING", "nullable": True},
            },
            "required": ["name", "unclear"],
        }},
    },
    "required": ["medicines"],
}


class ScannedMedicine(BaseModel):
    name: str | None = None
    ingredient: str | None = None
    strength: str | None = None
    form: str | None = None
    dose_amount: float | None = Field(default=None, gt=0)
    dose_unit: str | None = None
    frequency: str | None = None
    times_per_day: int | None = Field(default=None, ge=1, le=12)
    as_needed: bool | None = None
    duration_days: int | None = Field(default=None, ge=1, le=365)
    instructions: str | None = None
    unclear: list[str] = Field(default_factory=list)
    unclear_notes: str | None = None


class ScannedPrescription(BaseModel):
    doctor_name: str | None = None
    date: str | None = None
    patient_name: str | None = None
    weight_kg: float | None = None
    medicines: list[ScannedMedicine] = Field(default_factory=list)


async def call_gemini(image: bytes, mime: str) -> dict:
    s = get_settings()
    if not s.gemini_api_key:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE,
                            "Prescription scanning isn't set up (no Gemini key). Add the medicines by typing them in.")
    body = {
        "contents": [{"parts": [{"text": PROMPT}, {"inline_data": {"mime_type": mime, "data": base64.b64encode(image).decode()}}]}],
        "generationConfig": {"temperature": 0, "responseMimeType": "application/json", "responseSchema": SCHEMA},
    }
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{s.gemini_model}:generateContent"
    try:
        async with httpx.AsyncClient(timeout=60) as client:
            r = await client.post(url, json=body, headers={"x-goog-api-key": s.gemini_api_key})
    except httpx.HTTPError as e:
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"couldn't reach the prescription reader: {e}") from e
    if r.status_code != 200:
        log.warning("gemini %s: %s", r.status_code, r.text[:500])
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"the prescription reader failed ({r.status_code})")
    try:
        text = r.json()["candidates"][0]["content"]["parts"][0]["text"]
        return json.loads(text)
    except (KeyError, IndexError, ValueError) as e:
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, "the prescription reader returned nothing usable") from e


# ------------------------------------------------------------------ frequency -> times

SLOTS = {1: ["09:00"], 2: ["09:00", "21:00"], 3: ["08:00", "14:00", "20:00"], 4: ["08:00", "12:00", "16:00", "20:00"],
         5: ["06:00", "10:00", "14:00", "18:00", "22:00"], 6: ["06:00", "10:00", "14:00", "18:00", "22:00", "02:00"]}
WORDS = {"od": 1, "qd": 1, "once": 1, "hs": 1, "at night": 1, "bedtime": 1, "bd": 2, "bid": 2, "twice": 2,
         "tds": 3, "tid": 3, "thrice": 3, "three times": 3, "qid": 4, "qds": 4, "four times": 4}


def times_for(frequency: str | None, times_per_day: int | None) -> tuple[list[str] | None, bool, str | None]:
    """-> (times, as_needed, note). times None = couldn't tell."""
    f = (frequency or "").lower().strip()
    if re.search(r"\b(sos|prn|if needed|as needed|when needed|if fever|if pain)\b", f):
        return [], True, None
    pattern = re.fullmatch(r"\s*([0-9½.]+)\s*-\s*([0-9½.]+)\s*-\s*([0-9½.]+)(?:\s*-\s*([0-9½.]+))?\s*", f)
    if pattern:
        parts = [p for p in pattern.groups() if p is not None]
        slots = ["08:00", "14:00", "20:00"] if len(parts) == 3 else ["08:00", "12:00", "16:00", "20:00"]
        chosen = [t for t, p in zip(slots, parts) if p not in ("0", "0.0")]
        return chosen, False, f"Times picked from \"{frequency}\" (morning-afternoon-night): change them if needed."
    if "night" in f or re.search(r"\bhs\b", f) or "bedtime" in f:
        return ["20:00"], False, f"\"{frequency}\" read as once at night (8 pm)."
    every = re.search(r"(?:every|q)\s*(\d+)\s*(?:h|hr|hrs|hours?)\b", f) or re.search(r"\b(\d+)\s*(?:-|\s)?hourly\b", f)
    if every:
        n = max(1, min(6, round(24 / int(every.group(1)))))
        return SLOTS[n], False, f"\"{frequency}\" spread over the day: change the times if needed."
    for w, n in sorted(WORDS.items(), key=lambda kv: -len(kv[0])):
        if re.search(rf"\b{re.escape(w)}\b", f):
            return SLOTS[n], False, f"Times picked from \"{frequency}\": change them if your doctor said otherwise."
    if times_per_day and times_per_day in SLOTS:
        return SLOTS[times_per_day], False, f"{times_per_day} times a day: times picked for you, change if needed."
    return None, False, None


def to_card(sm: ScannedMedicine) -> tuple[MedicineIn, list[dict]]:
    unclear = [{"field": f, "note": sm.unclear_notes} for f in sm.unclear]
    flagged = {u["field"] for u in unclear}

    def flag(field: str, note: str) -> None:
        if field not in flagged:
            unclear.append({"field": field, "note": note})
            flagged.add(field)

    times, prn, note = times_for(sm.frequency, sm.times_per_day)
    prn = prn or bool(sm.as_needed)
    if not sm.name:
        flag("name", "Medicine name couldn't be read")
    if sm.dose_amount is None or not sm.dose_unit:
        flag("dose_amount", "Dose per time couldn't be read")
    if not sm.strength and (sm.form or "").lower() not in ("cream", "inhaler"):
        flag("strength", "Strength (e.g. 120 mg/5 ml) not found: check the bottle")
    if times is None and not prn:
        flag("frequency", f"How often wasn't clear{f' ({sm.frequency})' if sm.frequency else ''}")
    elif note:
        flag("times", note)
    unit = (sm.dose_unit or "ml").strip()
    unit = {"drop": "drops", "tab": "tablet", "tabs": "tablet", "tablets": "tablet", "iu": "IU", "mls": "ml"}.get(unit.lower(), unit)
    amount = sm.dose_amount or 0
    card = MedicineIn(
        name=sm.name or "Unreadable medicine", ingredient=sm.ingredient, strength=sm.strength, form=sm.form,
        instructions=sm.instructions, as_needed=prn,
        as_needed_amount=amount if prn and amount else None, as_needed_unit=unit if prn else None,
        doses=[DoseIn(time_of_day=t, amount=amount, unit=unit) for t in (times or [])] if amount and not prn else [],
        course_days=sm.duration_days)
    return card, unclear


@router.post("/babies/{baby_id}/prescriptions/scan", status_code=201)
async def scan_prescription(file: UploadFile = File(...), access: Access = Depends(baby_access),
                            session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_medicines)
    photo = await save_photo(session, access, "prescription", file)
    image = open(photo.path, "rb").read()
    demo_note = None
    try:
        raw = await call_gemini(image, photo.content_type)
    except HTTPException:
        from .timing import demo

        if not demo():
            raise
        # On stage only: the venue internet or the key failed. Say so, and use the saved reading of the sample prescription.
        raw = json.loads((Path(__file__).parent / "reference" / "demo_prescription.json").read_text(encoding="utf-8"))["result"]
        demo_note = "Demo mode: Gemini couldn't be reached, so NOEMA used its saved reading of the sample prescription."
    try:
        rx = ScannedPrescription.model_validate(raw)
    except ValidationError as e:
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, "the prescription reader returned an unexpected shape") from e
    baby = await session.get(m.Baby, access.baby_id)
    pres = m.Prescription(id=uuid.uuid4(), baby_id=baby.id, photo_id=photo.id, doctor=rx.doctor_name, written_on=rx.date,
                          raw=raw, created_by=access.user.id)
    session.add(pres)
    cards = []
    for sm in rx.medicines:
        body, unclear = to_card(sm)
        med = m.Medicine(id=uuid.uuid4(), baby_id=baby.id, name=body.name, status="pending_review",
                         source="prescription_scan", prescription_id=pres.id, unclear=unclear)
        session.add(med)
        scheds = await save_medicine(session, baby, med, body)
        cards.append(med_out(med, scheds))
    await session.commit()
    notes = [demo_note] if demo_note else []
    if rx.weight_kg:
        notes.append(f"The prescription says {rx.weight_kg:g} kg. Log it as a weight if it's recent.")
    if rx.patient_name and rx.patient_name.split()[0].lower() not in baby.name.lower():
        notes.append(f"The name on the prescription is \"{rx.patient_name}\": check it's for {baby.name}.")
    return {"prescription_id": str(pres.id), "photo_id": str(photo.id), "doctor": rx.doctor_name, "date": rx.date,
            "medicines": cards, "notes": notes,
            "scanned_at": datetime.now(timezone.utc).astimezone(tz()).isoformat()}
