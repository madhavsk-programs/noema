import asyncio
import uuid
from datetime import date

from noema_backend.config import Settings
from noema_backend.db import Database
from noema_demo.generator import DemoConfig, People, generate_week
from noema_demo.seed import seed
from sqlalchemy import func, select

from noema_backend.models import CareLog, Event, Reading

CFG = DemoConfig(days=7, end_date=date(2026, 12, 12), seed=7)


def _people():
    return People(*(uuid.UUID(int=i, version=4) for i in range(1, 6)))


def test_week_is_realistic_and_deterministic():
    week = generate_week(_people(), CFG)
    assert len(week.readings) == 7 * 24 * 60
    again = generate_week(_people(), CFG)
    assert [r.id for r in week.readings[:50]] == [r.id for r in again.readings[:50]]

    for day in week.days:
        rs = [r.payload for r in week.readings if r.payload.window_start.date() == day]
        sleep_h = sum(r.sleep_state != "awake" for r in rs) / 60
        assert 11.5 <= sleep_h <= 16, (day, sleep_h)  # typical for 7 months: 12-15 h
        assert all((r.breathing_rpm is not None) == (r.sleep_state == "asleep") for r in rs)

    # the evening fussy period must stand out, so a personal baseline has something to learn
    def cry_in(h0, h1):
        return sum(r.payload.cry_seconds for r in week.readings if h0 <= r.payload.window_start.hour < h1)

    assert cry_in(17, 19) > 2 * cry_in(7, 9)

    kinds = {c.payload.kind for c in week.care_logs}
    assert {"feed", "diaper", "medicine", "activity", "growth"} <= kinds


def test_seed_loads_into_database(tmp_path):
    db = Database(Settings(database_url=f"sqlite+aiosqlite:///{(tmp_path / 'd.db').as_posix()}"))

    async def run():
        result = await seed(db, CFG, reset=True, out_dir=tmp_path / "out")
        async with db.sessionmaker() as s:
            # Only Aarav's records (the seed also adds two other patients for the doctor).
            baby = result["credentials"]["baby_id"]
            import uuid as _uuid

            counts = [
                (await s.execute(select(func.count()).select_from(m).where(m.baby_id == _uuid.UUID(baby)))).scalar_one()
                for m in (Reading, Event, CareLog)
            ]
        await db.dispose()
        return result, counts

    result, (n_readings, n_events, n_logs) = asyncio.run(run())
    assert n_readings == 7 * 24 * 60
    assert n_events == sum(result["summary"]["detections"].values())
    assert n_logs == sum(result["summary"]["care_logs"].values())
    assert (tmp_path / "out" / "demo_week.jsonl").exists()
    assert result["credentials"]["room_phone"]["device_token"].startswith("dev_")


def test_fill_adds_missing_days_once(tmp_path):
    from datetime import datetime, timedelta
    from zoneinfo import ZoneInfo

    from noema_demo.fill import fill

    db = Database(Settings(database_url=f"sqlite+aiosqlite:///{(tmp_path / 'd.db').as_posix()}"))
    now = datetime(2026, 12, 15, 11, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
    seeded = DemoConfig(days=3, end_date=date(2026, 12, 14), seed=7)  # 12-14 Dec already there

    async def run():
        result = await seed(db, seeded, reset=True, out_dir=tmp_path / "out")
        creds = tmp_path / "out" / "demo_credentials.json"
        first = await fill(db, days=10, creds_path=creds, now=now)
        again = await fill(db, days=10, creds_path=creds, now=now)
        baby = uuid.UUID(result["credentials"]["baby_id"])
        async with db.sessionmaker() as s:
            n_readings = (await s.execute(select(func.count()).select_from(Reading).where(Reading.baby_id == baby))).scalar_one()
            kinds = set((await s.execute(select(CareLog.kind).where(CareLog.baby_id == baby))).scalars())
        await db.dispose()
        return first, again, n_readings, kinds

    first, again, n_readings, kinds = asyncio.run(run())
    # 5-11 Dec in full, plus today up to now
    assert first["days"] == [str(date(2026, 12, d)) for d in range(5, 12)] + ["2026-12-15"]
    assert n_readings == 10 * 24 * 60 + 11 * 60  # 00:00-10:59 today
    assert {"temperature", "symptom"} <= kinds  # the cold ten days back
    assert again["days"] == [] and again["readings"] == again["care_logs"] == 0


def test_cry_patterns_find_the_fussy_evening_and_the_reasons(tmp_path):
    from datetime import datetime
    from zoneinfo import ZoneInfo

    from noema_backend.crying import cry_patterns
    from noema_backend.models import Baby

    db = Database(Settings(database_url=f"sqlite+aiosqlite:///{(tmp_path / 'd.db').as_posix()}"))
    now = datetime(2026, 12, 15, 11, 0, tzinfo=ZoneInfo("Asia/Kolkata"))

    async def run():
        r = await seed(db, DemoConfig(days=14, end_date=date(2026, 12, 14), seed=7), reset=True, out_dir=tmp_path / "out")
        async with db.sessionmaker() as s:
            baby = await s.get(Baby, uuid.UUID(r["credentials"]["baby_id"]))
            en = await cry_patterns(s, baby, 14, now, "en")
            hi = await cry_patterns(s, baby, 14, now, "hi")
        await db.dispose()
        return en, hi

    en, hi = asyncio.run(run())
    assert 16 <= en["peak"]["start"] <= 18  # the 5-7 pm fussy period in the demo week
    assert {x["label"] for x in en["reasons"]} >= {"hungry", "tired"}
    assert en["episodes"]["count"] > 20 and len(en["by_hour"]) == 24
    assert en["insights"] and "fussy time" in en["insights"][0]
    assert "चिड़चिड़ा" in hi["insights"][0]
