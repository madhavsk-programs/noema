# NOEMA

*Understanding what words cannot express.*

A spare Android phone becomes an AI room monitor that learns one baby's normal and explains every real change to parents, caregivers and doctors. Team Code Blooded, VIT Chennai, Unscripted 2026 (Track 03).

- Feature list: [docs/NOEMA_Feature_Map.md](docs/NOEMA_Feature_Map.md)
- Build plan: [docs/NOEMA_Development_Phases.md](docs/NOEMA_Development_Phases.md)
- Message format: [contract/README.md](contract/README.md)
- Test materials to collect: [docs/TEST_ASSETS.md](docs/TEST_ASSETS.md)

## Repository

| Folder | What | Status |
|---|---|---|
| `contract/` | Event contract shared by everything (Python source → JSON Schema) | Phase 0 ✅ |
| `backend/` | FastAPI API, event intake, WebSockets, roles, push, engine hook | Phase 0 ✅ |
| `demo/` | Demo family + a week of realistic history for Aarav | Phase 0 ✅ |
| `room-app/` | Room phone app (Kotlin) | Phase 1 |
| `family-app/` | Parent + caregiver app (Flutter) | Phase 1 |
| `ml/` | On-phone model training and export | Phase 1+ |
| `reasoner/` | NOEMA-Reasoner dataset and Adaption training | Phase 7 (dataset can start now) |
| `doctor-web/` | Doctor dashboard (React) | Phase 8 |

## Run it

You need [uv](https://docs.astral.sh/uv/). Run every command from the repository root.

```
uv sync --all-packages
uv run python -m noema_demo.seed --reset
uv run python -m noema_backend.main
```

- API docs: http://localhost:8000/docs
- Demo logins (all with the password in `demo/out/demo_credentials.json`): `priya@noema.demo` and `rohan@noema.demo` (parents), `dadi@noema.demo` (grandparent), `sunita@noema.demo` (nanny), `dr.mehta@noema.demo` (doctor).
- The room phone's token is in `demo/out/demo_credentials.json` too.

Run the tests:

```
uv run python -m pytest
```

> **Windows note:** use `uv run python -m ...` rather than the `.exe` shortcuts (`pytest`, `noema-seed`). Windows Smart App Control can block those unsigned launchers. For the same reason SQLAlchemy is built without its compiled parts (see `pyproject.toml`).

### PostgreSQL + TimescaleDB (optional)

SQLite is the default and needs nothing installed. To use Postgres with TimescaleDB instead:

```
docker compose up -d db
```

Then set `NOEMA_DATABASE_URL=postgresql+asyncpg://noema:noema-dev@localhost:5432/noema` in `.env` (copy `.env.example`). The `readings` table becomes a TimescaleDB hypertable automatically.

## Roles

| Role | Can |
|---|---|
| Parent | everything |
| Grandparent | live view, timeline, readings, alerts (acknowledge), care logs |
| Caregiver (nanny) | alerts (acknowledge), care logs; no live video or history charts |
| Doctor | timeline, readings, alerts, care logs, reports, medicines |
