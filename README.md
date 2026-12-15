# NOEMA

*Understanding what words cannot express.*

A spare Android phone becomes an AI room monitor that learns one baby's normal and explains every real change to parents, caregivers and doctors. Team Code Blooded, VIT Chennai, Unscripted 2026 (Track 03).

- **Tasks to do:** [docs/TASKS.md](docs/TASKS.md) (Gemini and ElevenLabs integration, tablet, demo prep)
- Feature list: [docs/NOEMA_Feature_Map.md](docs/NOEMA_Feature_Map.md)
- Build plan: [docs/NOEMA_Development_Phases.md](docs/NOEMA_Development_Phases.md)
- Message format: [contract/README.md](contract/README.md)
- Test materials to collect: [docs/TEST_ASSETS.md](docs/TEST_ASSETS.md)
- **Demo:** [docs/DEMO_SCRIPT.md](docs/DEMO_SCRIPT.md) (the story) and [docs/DEMO_SETUP.md](docs/DEMO_SETUP.md) (laptop, phones, network)

## What it does

- **NOEMA Eye (room phone):** a spare Android phone, in landscape, watches the cot with on-device AI (baby and adult
  detection, sleep and breathing estimates, cry and danger sounds, danger zones drawn on the camera). Video stays on the
  phone; only events, alert clips and photos are sent.
- **NOEMA family app:** the baby's state at a glance, live video with talk-back, soothing, care logging, Rewind,
  alerts that learn this baby's normal, an escalation chain, Ask NOEMA, health and medicines, the day's story. Parents,
  grandparents and the nanny each see what their role allows, in English, Hindi or Tamil.
- **Stop alerts:** the bell in the app's top bar stops every alarm on that person's phone until they start it again;
  the rest of the family still gets every alert.
- **Doctor dashboard:** patients, trends, alerts and shareable reports, served by the backend at `/doctor`.
- **NOEMA-Reasoner:** writes alerts, answers and stories from facts, checked by a guard, with built-in templates as
  the fallback.

## Repository

| Folder | What | Status |
|---|---|---|
| `contract/` | Event contract shared by everything (Python source → JSON Schema) | Phase 0 ✅ |
| `backend/` | FastAPI API, event intake, WebSockets, roles, push, NOEMA engine (personal baseline, escalation), daily care, medicines and health, NOEMA-Reasoner text and voice, doctor data and reports | Phases 0–8 ✅ |
| `demo/` | Demo family + a week of history, room-phone simulator, stage tools (up, preflight, rehearse) | Phases 0, 9 ✅ |
| `room-app/` | Room phone app (Kotlin) | Phases 1–4, 7 ✅ runs on a real phone (OnePlus, Android 17) |
| `family-app/` | Parent, grandparent and caregiver app (Kotlin + Compose, accessibility first; English, Hindi, Tamil) | Phases 1–8 ✅ runs on a real phone (sign-in, alerts, push, ring, live video, Ask NOEMA) |
| `ml/` | On-phone model training and export | Phase 1+ |
| `reasoner/` | NOEMA-Reasoner: prompts, templates, guard, training set, evaluation ([guide](reasoner/README.md)) | Phase 7 ✅ (model training: on Adaption) |
| `doctor-web/` | Doctor dashboard (plain HTML + JS, served at `/doctor`) | Phase 8 ✅ |

## Run it

You need [uv](https://docs.astral.sh/uv/). Run every command from the repository root.

```
uv sync --all-packages
uv run python -m noema_demo.seed --reset
uv run python -m noema_backend.main
```

- API docs: http://localhost:8000/docs
- Doctor dashboard: http://localhost:8000/doctor/ (sign in as `dr.mehta@noema.demo`)
- Demo logins (all with the password in `demo/out/demo_credentials.json`): `priya@noema.demo` and `rohan@noema.demo` (parents), `dadi@noema.demo` (grandparent), `sunita@noema.demo` (nanny), `dr.mehta@noema.demo` (doctor).
- The room phone's token is in `demo/out/demo_credentials.json` too.

Top up Aarav with a month of realistic test data (no reset; safe to run again, the backend can stay running):

```
uv run python -m noema_demo.fill --days 30
```

On stage (demo mode: short timers, stage panel at http://localhost:8000/doctor/stage.html):

```
uv run python -m noema_demo.stage up
uv run python -m noema_demo.stage preflight
uv run python -m noema_demo.stage rehearse --runs 3
```

Simulate room phones (no real phone needed):

```
uv run python -m noema_demo.simulator --minute 5
uv run python -m noema_demo.simulator --phone kitchen
uv run python -m noema_demo.simulator --script perception --minute 2
```

Build the Android apps (JDK 17+, Android SDK in `C:\Android\sdk`):

```
cd room-app;   .\gradlew.bat :app:assembleDebug
cd family-app; .\gradlew.bat :app:assembleDebug
```

Optional services (put the keys in `.env`; without them NOEMA still works with its built-in text and the phone's own voice):

| Setting | Turns on |
|---|---|
| `NOEMA_GEMINI_API_KEY` | prescription scanning, voice-note transcription and translation, answers to open questions |
| `NOEMA_REASONER_URL` (+ `_MODEL`, `_API_KEY`) | the fine-tuned NOEMA-Reasoner for alerts, stories and answers ([reasoner/README.md](reasoner/README.md)) |
| `NOEMA_ELEVENLABS_API_KEY` | natural voices, the parent's cloned voice for soothing, spoken voice-note translations |

Run the tests:

```
uv run python -m pytest
```

> **Windows note:** Smart App Control on this laptop blocks unsigned programs:
> - Use `uv run python -m ...` rather than `.exe` shortcuts like `pytest` and `noema-seed`.
> - SQLAlchemy is built without its compiled parts (see `pyproject.toml`).
> - Flutter isn't used: its `dart.exe` is blocked.
> - The Android SDK uses the classic command-line tools (version 15859902), because the newest ones wrap a blocked "Android CLI".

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
