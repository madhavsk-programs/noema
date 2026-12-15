# NOEMA: tasks to do

Status on 15 Dec 2026. Everything below the line "Done" is built and tested; the open tasks come first.

## Open

### Integrations

- AI tab in the family app (Home · AI · Health · Story) brings Gemini and ElevenLabs together: questions about the baby
  (Gemini, checked by the guard, built-in replies as the fallback), answers read aloud (ElevenLabs, else the phone's
  voice), and shortcuts to voice notes, the parent's soothing voice and prescription scanning. The old Ask NOEMA screen
  is gone. Tests replay saved Gemini and ElevenLabs responses (`backend/tests/test_ai.py`), so this works without keys.
  What's left is switching the services on:
- [ ] **Gemini integration**
  - Get an API key and set `NOEMA_GEMINI_API_KEY` (and `NOEMA_GEMINI_MODEL`, default `gemini-2.5-flash`) in `.env`.
  - The code paths exist but have never run against the real service. Check each one end to end on the phone:
    - prescription scanning (`backend/src/noema_backend/scan.py`)
    - voice-note transcription and translation (`voice.py`, `transcribe`)
    - answers in the AI tab (`/ask` with `assistant: true`; `reasoner/src/noema_reasoner/client.py`)
  - Handle quota errors and slow replies (the built-in templates already take over; confirm it on stage).
- [ ] **ElevenLabs integration**
  - Get an API key and set `NOEMA_ELEVENLABS_API_KEY` in `.env`; pick a multilingual voice that reads Hindi and Tamil well
    (`NOEMA_ELEVENLABS_VOICE_ID`).
  - Check end to end:
    - natural voice for stories, answers and voice notes (`/v1/voice/speak`; Settings → natural voice)
    - the parent's cloned voice for soothing, played on the room phone (record → clone → Soothe)
    - spoken voice-note translations for the nanny
  - Add a consent line before cloning a parent's voice.
  - Watch the character quota; replies are cached on disk.

### Devices and demo

- [ ] Nanny tablet (Samsung): install the family app, sign in as `sunita@noema.demo`, check the two-pane landscape layout
  and the Hindi first sign-in.
- [ ] **Stop alerts** on a real phone: tap the bell in the top bar, check the "Alerts stopped" bar, then trigger an alert
  with the app closed and confirm the phone stays silent; tap Start and confirm the next alert rings.
- [ ] Reset the demo data before the stage run (`uv run python -m noema_demo.stage up` without `--keep`), then pair
  NOEMA Eye again. This clears stale room phones and old open alerts.
- [ ] Check the camera overlay boxes line up with the live image, and the morphing state shape animates smoothly.
- [ ] Rehearse the demo script three times on all devices (`stage rehearse --runs 3`).
- [ ] Firebase push with the app closed: build machine needs `secrets/google-services.json` (never commit it).

### Models

- [ ] Train and serve the fine-tuned NOEMA-Reasoner (`reasoner/README.md`), then set `NOEMA_REASONER_URL`.

### Decisions waiting

- [ ] Download `scrcpy` (mirror phones on the projector) and an open-licence variable font?
- [ ] Make this repository public for the judges?

## Done

- Phases 0–9: event contract, backend, room phone, family app, alerts that learn the baby, escalation, caregiver
  routine, medicines and health, NOEMA-Reasoner text and voice, doctor dashboard, stage tools.
- Judge-first redesign (Material 3 Expressive): NOEMA Eye landscape camera with AI overlay, parent Home, Health and
  Story tabs, nanny two-pane layout, doctor dashboard style.
- Phone testing fixes: stays signed in while the server restarts, "not in view" state, Rewind uses the online phone,
  live video not cropped, per-person language, caregiver alert filter.
- **Stop alerts:** a bell in the family app's top bar stops every alarm, push and read-aloud for that person until they
  start alerts again. It is saved on the server (`PUT /v1/babies/{id}/me/alerts/paused`), so pushes stop even with the
  app closed; others in the family still get every alert.
