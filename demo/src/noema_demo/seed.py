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
from datetime import date
from pathlib import Path

from noema_backend.config import Settings, get_settings
from noema_backend.db import Database
from noema_backend.ingest import store
from noema_backend.models import Baby, Device, DoseSchedule, Medicine, Membership, Role, RoutineItem, User
from noema_backend.security import hash_password, new_device_token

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
    ("09:00", "medicine", "Vitamin D3 drops", "400 IU (1 ml)"),
    ("10:40", "feed", "Bottle", "160 ml formula"),
    ("10:50", "bath", "Bath", "Warm water, 10 min"),
    ("12:15", "feed", "Lunch", "Moong dal khichdi, mashed"),
    ("14:40", "feed", "Bottle", "180 ml formula"),
    ("17:20", "play", "Outside in the park", "20-30 min"),
    ("20:00", "feed", "Bottle before bed", "200 ml formula"),
]

OUT_DIR = Path("demo/out")


async def seed(db: Database, cfg: DemoConfig, reset: bool, out_dir: Path | None = OUT_DIR) -> dict:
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
                    settings={"snapshots": True, "event_clips": True, "rewind_hours": 4})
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
        med = Medicine(baby_id=baby.id, name="Vitamin D3 drops", strength="400 IU per dose", form="drops",
                       instructions="400 IU once daily in the morning", status="approved", source="manual")
        s.add(med)
        await s.flush()

        week = generate_week(People(
            baby_id=baby.id, device_id=device.id, mom_id=users["priya@noema.demo"].id,
            dad_id=users["rohan@noema.demo"].id, nanny_id=users["sunita@noema.demo"].id,
        ), cfg)
        s.add(DoseSchedule(medicine_id=med.id, time_of_day="09:00", amount=400, unit="IU",
                           start_date=week.days[0], end_date=None))
        for hhmm, kind, title, details in ROUTINE:
            s.add(RoutineItem(baby_id=baby.id, time_of_day=hhmm, kind=kind, title=title, details=details))

        for env in week.all():
            await store(s, env)
        await s.commit()

    summary = _summary(week)
    creds = {
        "password_for_all_demo_accounts": DEMO_PASSWORD,
        "accounts": [{"name": n, "email": e, "role": r.value} for n, e, r, _, _ in DEMO_PEOPLE],
        "baby_id": str(baby.id),
        "room_phone": {"device_id": str(device.id), "device_token": token},
        "kitchen_phone": {"device_id": str(kitchen.id), "device_token": kitchen_token},
    }
    if out_dir is not None:
        out_dir.mkdir(parents=True, exist_ok=True)
        with (out_dir / "demo_week.jsonl").open("w", encoding="utf-8") as f:
            for env in sorted(week.all(), key=lambda e: e.ts):
                f.write(json.dumps(env.model_dump(mode="json")) + "\n")
        (out_dir / "demo_credentials.json").write_text(json.dumps(creds, indent=2), encoding="utf-8")
    return {"summary": summary, "credentials": creds}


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
    args = ap.parse_args(argv)

    settings = Settings(database_url=args.database_url) if args.database_url else get_settings()
    db = Database(settings)
    cfg = DemoConfig(days=args.days, seed=args.seed, end_date=args.end_date)

    async def _run():
        try:
            return await seed(db, cfg, reset=args.reset)
        finally:
            await db.dispose()

    result = asyncio.run(_run())
    s = result["summary"]
    print(f"Seeded {s['readings']} readings, {sum(s['detections'].values())} detections, "
          f"{sum(s['care_logs'].values())} care logs for {s['days'][0]} .. {s['days'][-1]}")
    for d in s["per_day"]:
        print(f"  {d['day']}: sleep {d['sleep_hours']} h, crying {d['cry_minutes']} min")
    print(f"Logins and room-phone token: {OUT_DIR / 'demo_credentials.json'}")
    print(f"Envelopes for the Reasoner dataset: {OUT_DIR / 'demo_week.jsonl'}")


if __name__ == "__main__":
    main()


