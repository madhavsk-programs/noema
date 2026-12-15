"""Load the demo family and a week of history into the database.

Run from the repository root:

    uv run python -m noema_demo.seed --reset

Creates the demo family (all with the demo password below), the baby Aarav, one
paired nursery phone, Vitamin D3 on the medicine list, and 7 days of readings,
detections and care logs. Also writes every envelope to demo/out/demo_week.jsonl
(the starting point for the NOEMA-Reasoner dataset) and the logins and room-phone
token to demo/out/demo_credentials.json. demo/out/ is git-ignored.
"""

from __future__ import annotations

import argparse
import asyncio
import json
from collections import Counter
from datetime import date, timedelta
from pathlib import Path

from noema_backend.config import Settings, get_settings
from noema_backend.db import Database
from noema_backend.ingest import store
from noema_backend import growth, vaccines
from noema_backend.models import (
    Baby, Device, DoseSchedule, McpConnection, Medicine, Membership, MilestoneRecord, Role, RoutineItem, User, VaccineRecord,
)
from noema_backend.security import hash_password, new_device_token, new_opaque_token

from .generator import DemoConfig, DemoWeek, People, generate_week

# Test-only password for the demo accounts on your own machine. Not a real secret.
DEMO_PASSWORD = "noema-demo-2026"

DEMO_PEOPLE = [
    # name, email, role, escalation order, language
    ("Priya Sharma", "priya@noema.demo", Role.parent, 1, "en"),
    ("Rohan Sharma", "rohan@noema.demo", Role.parent, 2, "en"),
    ("Kamla Sharma (Dadi)", "dadi@noema.demo", Role.grandparent, 3, "hi"),
    ("Sunita (nanny)", "sunita@noema.demo", Role.caregiver, 0, "hi"),
    ("Dr. Ananya Mehta", "dr.mehta@noema.demo", Role.doctor, 0, "en"),
]

ZONES = [
    {"zone_id": "z-cot", "name": "Cot", "kind": "cot",
     "polygon": [{"x": 0.20, "y": 0.30}, {"x": 0.65, "y": 0.30}, {"x": 0.65, "y": 0.85}, {"x": 0.20, "y": 0.85}]},
    {"zone_id": "z-bed-edge", "name": "Bed edge", "kind": "danger",
     "polygon": [{"x": 0.70, "y": 0.45}, {"x": 0.98, "y": 0.45}, {"x": 0.98, "y": 0.95}, {"x": 0.70, "y": 0.95}]},
]

# Aarav's day, as the parents set it in the app (the nanny's phone reminds her at each time).
ROUTINE = [
    ("07:00", "feed", "Bottle", "150 ml formula"),
    ("10:40", "feed", "Bottle", "160 ml formula"),
    ("10:50", "bath", "Bath", "Warm water, 10 min"),
    ("12:15", "feed", "Lunch", "Moong dal khichdi, mashed"),
    ("14:40", "feed", "Bottle", "180 ml formula"),
    ("17:20", "play", "Outside in the park", "20-30 min"),
    ("20:00", "feed", "Bottle before bed", "200 ml formula"),
]

OUT_DIR = Path("demo/out")

# Emergency card (made-up numbers for the demo).
HEALTH = {"conditions": ["Mild eczema"], "doctor_name": "Dr. Ananya Mehta (paediatrician)", "doctor_phone": "+91 90000 00000",
          "hospital": "City Children's Hospital, Vandalur Road", "contacts": [
              {"name": "Priya (mother)", "phone": "+91 90000 00001"}, {"name": "Rohan (father)", "phone": "+91 90000 00002"}]}
# The demo shows one visit still to do and one milestone to talk about.
VACCINES_NOT_YET = {"6 months", "6-9 months", "7 months"}
MILESTONES_NOT_YET = {"m6_leans"}


# On stage: short waits so each scene plays out in seconds (see docs/DEMO_SCRIPT.md).
STAGE_SETTINGS = {"alone_minutes": 0.5, "escalation_seconds": 30, "auto_soothe": True, "soothe_sound": "parent_voice"}


async def seed(db: Database, cfg: DemoConfig, reset: bool, out_dir: Path | None = OUT_DIR, stage: bool = False) -> dict:
    if reset:
        await db.drop_all()
    await db.create_all()

    async with db.sessionmaker() as s:
        users: dict[str, User] = {}
        for name, email, _role, _order, lang in DEMO_PEOPLE:
            u = User(name=name, email=email, password_hash=hash_password(DEMO_PASSWORD), language=lang)
            s.add(u)
            users[email] = u
        # Demo: photos and event clips on, so the judges see them (both are off/on choices for parents).
        baby = Baby(name="Aarav", date_of_birth=cfg.date_of_birth, sex="male", blood_group="B+", allergies=[],
                    settings={"snapshots": True, "event_clips": True, "rewind_hours": 4, **(STAGE_SETTINGS if stage else {})})
        s.add(baby)
        await s.flush()
        for _name, email, role, order, _lang in DEMO_PEOPLE:
            s.add(Membership(user_id=users[email].id, baby_id=baby.id, role=role.value, escalation_order=order))
        token, token_hash = new_device_token()
        device = Device(baby_id=baby.id, name="Nursery phone (old Redmi)", room="Nursery",
                        token_hash=token_hash, zones=ZONES)
        s.add(device)
        kitchen_token, kitchen_hash = new_device_token()
        kitchen = Device(baby_id=baby.id, name="Kitchen phone (old Samsung)", room="Kitchen", token_hash=kitchen_hash,
                         zones=[{"zone_id": "z-stove", "name": "Stove", "kind": "danger", "polygon": [
                             {"x": 0.55, "y": 0.2}, {"x": 0.95, "y": 0.2}, {"x": 0.95, "y": 0.7}, {"x": 0.55, "y": 0.7}]}])
        s.add(kitchen)
        await s.flush()
        # Medicines carry their own dose times (the caregiver is reminded from these, not the routine).
        med = Medicine(baby_id=baby.id, name="Vitamin D3 drops", ingredient="vitamin d3", strength="400 IU/ml",
                       form="drops", measure="syringe", instructions="Once a day in the morning",
                       status="approved", source="manual", check=[{"level": "ok", "message": "Within the usual range: "
                       "400 IU a day for babies (treatment courses can be higher if your doctor prescribes them)."}])
        s.add(med)
        baby.health = HEALTH
        baby.allergies = ["Penicillin"]
        await s.flush()
        today = date.today()
        for visit, age, items in vaccines.SCHEDULE:
            due = vaccines.due_date(cfg.date_of_birth, age)
            if due + timedelta(days=3) <= today and visit not in VACCINES_NOT_YET:
                for code, _name in items:
                    s.add(VaccineRecord(baby_id=baby.id, code=code, given_on=due + timedelta(days=2)))
        age_mo = (today - cfg.date_of_birth).days / 30.4375
        for code, band, _text, _flag in growth.MILESTONES:
            if band <= age_mo - 1 and code not in MILESTONES_NOT_YET:
                s.add(MilestoneRecord(baby_id=baby.id, code=code,
                                      achieved_on=cfg.date_of_birth + timedelta(days=int(band * 30.4))))

        week = generate_week(People(
            baby_id=baby.id, device_id=device.id, mom_id=users["priya@noema.demo"].id,
            dad_id=users["rohan@noema.demo"].id, nanny_id=users["sunita@noema.demo"].id,
        ), cfg)
        s.add(DoseSchedule(medicine_id=med.id, time_of_day="09:00", amount=1, unit="ml",
                           start_date=week.days[0], end_date=None))
        for hhmm, kind, title, details in ROUTINE:
            s.add(RoutineItem(baby_id=baby.id, time_of_day=hhmm, kind=kind, title=title, details=details))

        for env in week.all():
            await store(s, env)
        # A prescription the parents scanned, waiting for the doctor's approval (the demo's live edit).
        rx = Medicine(baby_id=baby.id, name="Calpol 120", ingredient="paracetamol", strength="120 mg/5 ml", form="syrup",
                      instructions="Only if temperature is above 38.5 °C", as_needed=True, as_needed_amount=4,
                      as_needed_unit="ml", min_hours_between=6, max_per_day=4, status="pending_review",
                      source="prescription_scan",
                      unclear=[{"field": "max_per_day", "note": "not written on the prescription; 4 is the usual maximum"}],
                      check=[{"level": "ok", "message": "Within the usual range: 10-15 mg per kg, at least 4 hours apart, up to 4 doses a day."}])
        s.add(rx)
        await _other_patients(s, users["dr.mehta@noema.demo"])
        mcp_slug = new_opaque_token()
        s.add(McpConnection(
            user_id=users["priya@noema.demo"].id,
            baby_id=baby.id,
            name="NOEMA Internal MCP",
            scope="all",
            permission="read_write",
            access_mode="public",
            endpoint_slug=mcp_slug,
        ))
        await s.commit()

    summary = _summary(week)
    creds = {
        "password_for_all_demo_accounts": DEMO_PASSWORD,
        "accounts": [{"name": n, "email": e, "role": r.value} for n, e, r, _, _ in DEMO_PEOPLE],
        "baby_id": str(baby.id),
        "room_phone": {"device_id": str(device.id), "device_token": token},
        "kitchen_phone": {"device_id": str(kitchen.id), "device_token": kitchen_token},
        "mcp_path": f"/mcp/c/{mcp_slug}",
        "mcp_url_local": f"http://localhost:8000/mcp/c/{mcp_slug}",
    }
    if out_dir is not None:
        out_dir.mkdir(parents=True, exist_ok=True)
        with (out_dir / "demo_week.jsonl").open("w", encoding="utf-8") as f:
            for env in sorted(week.all(), key=lambda e: e.ts):
                f.write(json.dumps(env.model_dump(mode="json")) + "\n")
        (out_dir / "demo_credentials.json").write_text(json.dumps(creds, indent=2), encoding="utf-8")
    return {"summary": summary, "credentials": creds}


async def _other_patients(s, doctor: User) -> None:
    """Two more babies under the same doctor, so the dashboard has someone to sort:
    Diya (10 weeks, fever last night) needs attention; Kabir (14 months) is stable."""
    from datetime import datetime, time as dtime
    from zoneinfo import ZoneInfo
    from noema_backend.health import make_alert
    from noema_contract.models import AlertReason, CareLogEnvelope, GrowthLog, Severity, Source, TemperatureLog

    ist = ZoneInfo("Asia/Kolkata")
    today = date.today()
    for name, sex, dob, parent_name, email in (
        ("Diya", "female", today - timedelta(weeks=10), "Meena Iyer", "meena@noema.demo"),
        ("Kabir", "male", today - timedelta(days=427), "Arjun Rao", "arjun@noema.demo"),
    ):
        parent = User(name=parent_name, email=email, password_hash=hash_password(DEMO_PASSWORD), language="en")
        b = Baby(name=name, date_of_birth=dob, sex=sex, allergies=[], settings={}, health={})
        s.add_all([parent, b])
        await s.flush()
        s.add_all([Membership(user_id=parent.id, baby_id=b.id, role="parent", escalation_order=1),
                   Membership(user_id=doctor.id, baby_id=b.id, role="doctor", escalation_order=0)])
        for visit, age, items in vaccines.SCHEDULE:
            due = vaccines.due_date(dob, age)
            if due + timedelta(days=3) <= today:
                for code, _n in items:
                    s.add(VaccineRecord(baby_id=b.id, code=code, given_on=due + timedelta(days=1)))
        w = 5.4 if name == "Diya" else 9.9
        when = datetime.combine(today - timedelta(days=3), dtime(11), ist)
        await store(s, CareLogEnvelope(baby_id=b.id, source=Source.family, ts=when,
                                       payload=GrowthLog(occurred_at=when, logged_by=parent.id, weight_kg=w)))
        if name == "Diya":
            t = datetime.combine(today - timedelta(days=1), dtime(21, 40), ist)
            env = CareLogEnvelope(baby_id=b.id, source=Source.family, ts=t,
                                  payload=TemperatureLog(occurred_at=t, logged_by=parent.id, celsius=38.3, method="armpit"))
            await store(s, env)
            await store(s, make_alert(b.id, t, Severity.urgent, "health:fever", "Fever in Diya (under 3 months)",
                                      "38.3 °C. Any fever in a baby under 3 months needs a doctor now, even if Diya seems well.",
                                      [AlertReason(signal="temperature", observed="38.3 °C (armpit)", usual="36.5-37.5 °C")],
                                      "Call your doctor now or go to the hospital.", 0.8, [env.id]))


def _summary(week: DemoWeek) -> dict:
    per_day = []
    for day in week.days[:7]:
        rs = [r.payload for r in week.readings if r.payload.window_start.date() == day]
        per_day.append({
            "day": str(day),
            "sleep_hours": round(sum(r.sleep_state != "awake" for r in rs) / 60, 1),
            "cry_minutes": round(sum(r.cry_seconds for r in rs) / 60, 1),
        })
    return {
        "days": [str(d) for d in week.days],
        "readings": len(week.readings),
        "detections": dict(Counter(d.payload.kind for d in week.detections)),
        "care_logs": dict(Counter(c.payload.kind for c in week.care_logs)),
        "per_day": per_day,
    }


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Seed the NOEMA demo family and week of history.")
    ap.add_argument("--reset", action="store_true", help="drop and recreate all tables first")
    ap.add_argument("--days", type=int, default=7)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--end-date", type=date.fromisoformat, default=None, help="last day (default: yesterday)")
    ap.add_argument("--database-url", default=None)
    ap.add_argument("--stage", action="store_true", help="stage timings: baby alone after 30 s, escalation every 30 s, auto-soothe")
    args = ap.parse_args(argv)

    settings = Settings(database_url=args.database_url) if args.database_url else get_settings()
    db = Database(settings)
    cfg = DemoConfig(days=args.days, seed=args.seed, end_date=args.end_date)

    async def _run():
        try:
            return await seed(db, cfg, reset=args.reset, stage=args.stage)
        finally:
            await db.dispose()

    result = asyncio.run(_run())
    s = result["summary"]
    print(f"Seeded {s['readings']} readings, {sum(s['detections'].values())} detections, "
          f"{sum(s['care_logs'].values())} care logs for {s['days'][0]} .. {s['days'][-1]}")
    for d in s["per_day"]:
        print(f"  {d['day']}: sleep {d['sleep_hours']} h, crying {d['cry_minutes']} min")
    print(f"Logins and room-phone token: {OUT_DIR / 'demo_credentials.json'}")
    print(f"MCP link (local): {result['credentials']['mcp_url_local']}")
    print(f"Envelopes for the Reasoner dataset: {OUT_DIR / 'demo_week.jsonl'}")


if __name__ == "__main__":
    main()


