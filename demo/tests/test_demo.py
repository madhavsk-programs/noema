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
