# NOEMA: Development Phases (Hackathon Build)

**Goal:** a working, live demo of about 60 features plus 5 on recorded infant video, all connected in one story: **room phone → NOEMA engine → parent, caregiver, doctor**.

**Approach:** build one thin end-to-end path first (cry → alert on the parent phone), then widen it phase by phase. After every phase there is something that works and can be shown, so a late phase slipping never leaves you with nothing to demo.

Feature numbers refer to [NOEMA_Feature_Map.md](NOEMA_Feature_Map.md).

---

## What we build (the code projects)

| Folder | What it is | Tech |
|---|---|---|
| `room-app/` | Room phone app | Kotlin, CameraX, AudioRecord, MediaCodec, LiteRT (TFLite), OpenCV, MediaPipe, WebRTC |
| `family-app/` | **One** app for parent and caregiver; the role decides which screens show | Kotlin + Jetpack Compose, accessibility first (Flutter dropped: blocked by Smart App Control) |
| `doctor-web/` | Doctor dashboard | React, TypeScript, Tailwind |
| `backend/` | API, events, engine, alerts | FastAPI, PostgreSQL + TimescaleDB, WebSockets, Firebase Cloud Messaging |
| `ml/` | Training and exporting the on-phone models | PyTorch, torchaudio, Ultralytics YOLO, export to TFLite |
| `reasoner/` | NOEMA-Reasoner dataset, training and evaluation | Python, Adaption (LoRA on Qwen 3.5 0.8B) |
| `demo/` | Demo week of history, test clips, demo script | Python scripts, media files |

**Outside services:** Gemini API (prescription reading), ElevenLabs (voices), Adaption (Reasoner training), Firebase (push), a TURN server for video across networks, a calling service for the escalation call (e.g. Exotel or Twilio trial).

---

## Phase 0: Foundations
**Goal:** everything later phases depend on is decided and in place.

- Create the folder structure above with one repository.
- **Event contract:** the exact format of every reading, event, log and alert that the room phone, backend and apps exchange. Everything else is built against this, so it comes first.
- Backend skeleton: accounts, baby profile, devices, roles (parent, caregiver, grandparent, doctor), WebSocket channel, push notifications.
- Database tables: readings (TimescaleDB), events, logs, alerts, medicines, clips.
- **Demo week generator:** a script that writes 7 days of realistic readings and logs for "Aarav", so the baseline, charts and reports have history from day one.
- Collect test material: baby doll, infant cry/cough clips from public datasets, recorded infant videos, a few real paper prescriptions, a smoke alarm sound.
- A test phone in the 2–3 GB RAM class, to check speed on a real old phone throughout.

**Done when:** the backend runs, the demo week is in the database, and every team project can send and read a test event.

---

## Phase 1: Walking skeleton (end to end)
**Goal:** the smallest version of the full story works.

- Room app: foreground service with camera and mic, keeps running with the screen off (1.1).
- QR pairing between room phone and family app (1.2).
- YAMNet cry detection on the phone (4.1, basic).
- YOLO baby detection on the phone (3.1, basic).
- Events go to the backend, then a push alert reaches the parent phone.
- Family app: home status and a simple timeline (10.1, 10.5 basic).
- Live video and talk back (2.1, 2.2).

**Done when:** you play a cry near the room phone and the parent phone gets an alert within 5 seconds, and can open live video and talk back.

---

## Phase 2: Room phone complete
**Goal:** the room phone does everything except the advanced AI.

- **Rewind**: 3–4 hour loop recording in 1-minute chunks, scrub bar with event markers (2.10).
- Event clips from the 60-second rolling buffer, plus a snapshot per event (2.8).
- Device health: camera blocked, battery, unplugged, overheating (1.6).
- Setup wizard (1.3).
- Remote controls: lullaby, white noise, night light, snapshot (2.7).
- Second room phone, the "kitchen" (1.5, demo version).
- Room noise and light levels (3.13, phone sensors).
- **Video input switch**: the room app can read a recorded video file instead of the camera. Phase 3 needs this for the recorded-infant features and it's a safety net on stage.
- Network view showing that only events leave the phone (14.1).

**Done when:** cover the camera and get an alert; open Rewind and jump to a cry from 10 minutes ago; switch the room phone to a recorded video and back.

---

## Phase 3: Perception (the on-phone AI)
**Goal:** every safety, sound and body signal works on the phone.

**Safety**
- Tracking with ByteTrack, out-of-cot / out-of-view (3.1, 3.2).
- Danger zones drawn on the parent phone (3.3).
- Baby alone: adult left the room (3.9).
- Unknown adult: on-phone face recognition for registered caregivers (3.10).
- Dangerous objects near the baby: knife, scissors, etc. (3.8, standard object classes).
- Dangerous sounds: smoke alarm, glass, bang (3.12).
- Face covered (3.5): test on the doll early, drop if unreliable.

**Sound**
- Cry duration and intensity, unattended-crying log (4.1, 4.3).
- Likely reason for crying from context (time since feed vs. usual gap for age, awake time vs. wake window, last diaper), plus cry pitch (4.2). *Changed from a Donate-a-Cry classifier: its labels are parents' guesses (84% "hungry").*
- Cough detection (4.4).

**Body (run on recorded infant video)**
- Sleep/awake/stirring (5.1).
- Breathing rate from chest movement (5.2).
- Face-down sleep (3.4).
- Pain/discomfort score with breakdown by sign (6.1).
- Smile capture for memories (10.9).

**Done when:** every item above fires correctly with the doll, played sounds or recorded video, at at least 5 frames per second on the old test phone.

---

## Phase 4: NOEMA engine
**Goal:** separate signals become one smart, personal alert.

- Per-minute readings from all signals, lined up in time (13.2).
- Personal baseline from the demo week: this baby's normal by hour of day (13.1).
- Change detection against the baseline (13.3).
- Confidence on every output, which drops when video or audio quality is poor (13.4).
- Combined alerts, e.g. crying + movement + missed nap = one alert (10.2).
- Alert settings and quiet hours (10.3).
- **Escalation chain**: parent 2 → grandparent → automated phone call → nearest hospital (10.4).
- Consolability: re-check after someone helps; escalate if no improvement (6.2).
- Auto-soothe loop: play the soothing sound, measure whether crying stops (4.5).
- Next-nap prediction (5.4, simple version).
- 👍/👎 feedback on alerts (13.8).

**Done when:** in one run, crying + movement trigger a single alert that says it's unusual for this baby, with confidence; covering the camera turns it into "unsure, please check"; ignoring it makes parent 2's phone ring.

---

**Built (Phase 4):**
- `backend/.../baseline.py`: per-hour median and MAD over up to 14 days, pooled ±1 h; cold start under 3 days.
- `patterns.py`: one combined "Unusual for Aarav" alert, or "Unsure…" when the camera can't see.
- `engine.py`: usual fussing becomes a timeline note; confidence drops when the camera or mic quality is poor; 👍/👎 feedback lowers the volume of an alert kind; auto-soothe.
- `alerting.py`: per-person minimum level, quiet hours and muted kinds; escalation (next person → ring → hospital); "not settling" follow-up.
- `insights.py`: next nap or bedtime, and crying today vs. usual.

## Phase 5: Caregiver app and daily care
**Goal:** the nanny or grandparent can run the day without reading.

- Picture-and-voice caregiver screens (9.1).
- One-tap logs: fed, diaper, nap, medicine, bath (9.2, 8.3, 8.7).
- Daily routine set by the parent, with step-by-step prompts (9.3).
- "I'm with the baby" acknowledgement, which stops escalation (9.6).
- SOS button (9.9).
- Stool colour chart and dehydration rule (8.7, 8.8).
- Caregiver insights for the parent, e.g. response time (9.7).
- Roles: nanny sees logs only, grandparent sees live video (14.3).

**Done when:** the nanny phone gets a routine prompt, logs it with one tap, acknowledges an alert, and the parent sees all of it live.

---

**Built (Phase 5):**
- `backend/.../routine.py`: the parents' routine; today's checklist (done / due / missed, matched by tag or by kind and time); a prompt to the caregiver when a step is due; "not logged yet" for parents after 45 min, which closes itself once logged.
- Health rules: a stool-colour warning for white, red or black stool; a dehydration watch (fewer than 4 wet diapers in 24 h, only once diapers have been logged for 20+ h).
- SOS (an emergency with 30 s escalation), today's care summary, and caregiver insights for parents.
- Family app: the caregiver home (next step with a big Done button, picture tiles that speak, stool-colour chart with names, SOS with confirmation), Care today for parents, the routine editor (Android's accessible time picker) and caregiver insights. Read-aloud is on by default for caregivers.

## Phase 6: Medicine and health
**Goal:** prescription to verified dose, plus the health record.

- Prescription scan with Gemini into medicine cards, unclear fields flagged (7.1).
- Dose check for a small set of common baby medicines from a vetted paediatric reference (7.2).
- Picture-and-voice reminders on the caregiver phone (7.4).
- Dose proof: "given" + photo, matched with the room camera (7.5).
- Missed-dose alert to the parent (7.6).
- Dose measuring picture (7.7).
- Fever entry with age rules (6.3), symptom log with photo (6.4).
- Vaccination tracker with India's schedule (6.7).
- WHO growth chart (6.9), milestone checklist (6.10).
- Emergency medical card (6.15).

**Done when:** a real prescription photo becomes reminders on the nanny phone, a dose is confirmed with a photo, and a skipped dose alerts the parent.

**Built (Phase 6):**
- `medicines.py`: medicine cards with dose times or "only when needed"; parents approve before anything reaches the caregiver. Today's doses (upcoming / due / given / missed / refused / skipped); a reminder push to the caregiver at the dose time; a missed-dose alert to the family after 30 min that closes itself once the dose is logged. Dose proof: "Given" with an optional photo, and whether the room camera saw an adult with the baby at that minute. Safety alerts: given too soon, too many in 24 h, the same dose logged twice, refused or skipped.
- `dosecheck.py`: dose check for paracetamol, ibuprofen, amoxicillin (incl. co-amoxiclav), cetirizine, vitamin D3 and zinc, from common paediatric ranges (mg/kg per dose and per day, minimum age and weight, daily caps by age), plus allergy clashes and duplicate ingredients for any medicine. It never says "wrong", only "check with your doctor".
- `scan.py`: prescription photo → Gemini (JSON schema) → medicine cards; "TDS", "1-0-1", "every 6 hours", "SOS" become dose times; unreadable or assumed fields are flagged on the card. Needs `NOEMA_GEMINI_API_KEY`; without it the app says so and medicines are typed in.
- `health.py`: family photos; health profile and emergency card; fever rules by age (any fever under 3 months; 39 °C at 3-6 months; 40 °C; 3 days of fever; low temperature in young babies; note when it's within 2 days of vaccines); symptom rules (breathing trouble = emergency, rash with fever, repeated vomiting, many loose motions, not feeding).
- `vaccines.py`: India's IAP 2023 schedule from birth to 6 years, due dates from the date of birth, mark as given with a certificate photo, a reminder the evening before, one "overdue" note per visit (once the family has started the record).
- `growth.py`: WHO growth standards (weight, length, head, 0-24 months, LMS tables in `reference/who_growth.json`), centiles for each measurement, curves for the chart, a note when weight is below the 3rd centile or falls across two centile lines; milestone checklist (CDC/AAP 2022, shortened) with "mention it to your doctor" when one is late.
- Family app: today's medicines with a big Given button, a drawn measuring picture (syringe / dropper / spoon / cup / tablet) and read-aloud; prescription scan (camera app or gallery) and card review; medicine editor; temperature with − / + steps and symptoms with photo; vaccines, WHO growth chart, milestones; emergency card with call buttons and an optional lock-screen copy.

---

## Phase 7: NOEMA-Reasoner and voice
**Goal:** our own model writes everything people read, and NOEMA speaks the family's language.

*The dataset work can start right after Phase 0, because it only needs the event contract. Adaption training takes time to run, so start it early.*

- **Training dataset**: at least 1,000 pairs of event (from the contract) → explanation, covering alerts, daily stories and questions; built from the demo-week generator and real dataset statistics.
- LoRA fine-tune on Adaption; evaluate on held-out cases (correct facts, right confidence wording, no invented details).
- Serve the Reasoner from the backend.
- Alert wording (13.5), daily story (10.6).
- **Ask NOEMA**: questions answered from the event database (10.7). Keep a fallback to a larger model if the 0.8B model struggles with open questions.
- ElevenLabs: mom's voice for soothing and rhymes (4.5), spoken reminders (7.4).
- Translated voice notes, parent ↔ caregiver (9.5).
- Hindi and Tamil across the family app (15.1).

**Done when:** every alert, story and answer in the demo comes from NOEMA-Reasoner, and the nanny hears reminders and notes in Hindi.

**Built (Phase 7):**
- `reasoner/` package: the prompt format, templates for alerts / stories / answers in English, Hindi (with the baby's gender) and Tamil, a guard against invented numbers, false certainty and the wrong language, a 1,200-row training set (chat JSONL, 90/10 split) and an evaluation script. Training the LoRA itself happens on Adaption; see `reasoner/README.md`.
- Backend `reasoning.py`: alerts, escalations, dose and routine reminders pushed in each person's language (cached per alert and language; emergencies never wait for a model); `/alerts/{id}/text`; the daily story from the day's records (sleep, naps, crying vs the last week, feeds, diapers, medicines, temperature, alerts, milestones); Ask NOEMA with intent matching in English, Hindi, Hinglish and Tamil, answered from the database only (open questions may go to Gemini); `PATCH /me` for the reader's language.
- Backend `voice.py`: ElevenLabs speech; the parent's own recording (played by the room phone as is) and a cloned voice for new soothing words in any language; voice notes transcribed and translated by Gemini and spoken by ElevenLabs in the listener's language. Each service is optional.
- Room phone: `parent_voice` plays the parent's recording or cloned clip on repeat (falls back to the lullaby).
- Family app: the day's story with read-aloud; Ask NOEMA (typed or spoken); voice notes; "your voice for soothing"; an in-app language picker (English / हिन्दी / தமிழ்) and Tamil for every screen; alerts shown in the reader's language; natural voice when available.

---

## Phase 8: Doctor dashboard
**Goal:** the doctor sees a clear picture and can act.

- Dashboard with linked babies sorted by who needs attention (12.1).
- Prescription approval and edits that update the nanny's reminders live (7.3, 12.5).
- One-tap pre-visit report as PDF, shareable on WhatsApp (12.2, 12.3).
- Nearest paediatric hospital map (12.7).
- Growth, vaccines and alerts on the baby's page.

**Done when:** the doctor edits a dose on the laptop and the nanny phone updates within seconds; the parent sends the weekly report on WhatsApp.

**Built (Phase 8):**
- `doctor.py`: `/doctor/patients` sorted by an attention score with the reasons (open urgent alerts, recent health alerts, fever, prescriptions to approve, missed doses, overdue vaccines, growth flags, late milestones; vaccines and milestones only once the family uses them); `/doctor-summary`, 30-day `/trends`, 7-day `/adherence`.
- Medicines: a change by the doctor (add, edit, approve, stop) is sent at once to open family apps (WebSocket notice) and as a push to caregivers in their language; edits apply from today, so dose history stays true; cards show who approved them.
- `report.py`: the pre-visit PDF (summary, sleep and crying charts, day-by-day table, medicines and doses given, important alerts, WHO centiles, vaccines, late milestones); `/report/share` makes a 7-day link that opens without a login.
- `doctor-web/app`: the dashboard (served at `/doctor`), live on the baby's page.
- Family app: share the report as a PDF or a link (WhatsApp), nearest children's hospital on the emergency card, doses refresh the moment a medicine changes.
- Demo seed: the family doctor is Dr. Ananya Mehta, with two more patients (Diya, 10 weeks, fever last night; Kabir, 14 months, stable) and a scanned Calpol prescription waiting for her approval.

Note: the share link uses the server's address, so a doctor outside the venue Wi-Fi needs the backend reachable from the internet; sharing the PDF file itself always works.

---

## Phase 9: Demo hardening
**Goal:** the demo works every time, even when something goes wrong.

- **Demo script**: one 5–7 minute story through all four screens, with exact steps and lines.
- Props set up: doll and cot, speaker for sounds, knife/scissors prop, real prescription.
- Demo mode: one switch that loads the demo week, fixes the baby's name and age, and shortens timers (e.g. "baby alone" after 30 s instead of 10 min).
- Fallbacks: recorded-video input, local Wi-Fi if venue internet fails, mobile hotspot.
- Tune sound detection for a noisy venue.
- Full run-through at least 5 times on the actual demo phones; fix anything that fails twice.
- Backup screen recording of a perfect run.

**Done when:** three full run-throughs in a row with no failure.

**Built (Phase 9):**
- Demo mode (`NOEMA_DEMO_MODE=true`, `timing.py`): real waits divided by 15 (never below 10 s): repeat-alert cooldowns, missed dose (2 min), missed routine step, "not settling" follow-up. `seed --stage`: baby alone after 30 s, escalation every 30 s, auto-soothe in the parent's voice.
- `stage.py`: `/v1/demo/status` (room phones, services, who has a push token, addresses for the phones), 14 scenes that send what the nursery phone would send (the fallback when a phone or camera fails), and `/v1/demo/reset`. With no Gemini, the scan uses a clearly labelled saved reading of the sample prescription.
- Stage panel (`/doctor/stage.html`): phone and service status, scene buttons, a live log, Reset.
- `noema_demo.stage`: `up` (reseed + start in demo mode, print the phone address), `preflight` (a READY / FAIL checklist with fixes), `rehearse` (the whole story, 12 steps, N times in a row), `prescription` (a print-ready sample).
- Noisy room (`noisy_room` setting): crying must be more certain and 6 dB louder than the room's running level; the switch is in the family app's settings.
- `docs/DEMO_SCRIPT.md` (a 6½-minute story through the four screens, with lines and a fallback per step) and `docs/DEMO_SETUP.md` (network, firewall, phones, checklists, what to do when something fails).
- Rehearsal result on the laptop: 5 of 5 runs in a row passed (after fixing two repeat-run failures it found).

Still to do on site: the run-throughs with the real phones, props and venue noise, and the backup screen recording.

---

## Order and overlap

```
Phase 0 ─► Phase 1 ─► Phase 2 ─► Phase 3 ─► Phase 4 ─┐
                │                                    ├─► Phase 9
                ├─► Phase 5 ─► Phase 6 ─► Phase 8 ────┤
                └─► Phase 7 (dataset from Phase 0) ───┘
```

- Phases 0 → 1 must come first, in order.
- After Phase 1, three tracks can move at the same time: **room phone + AI** (2 → 3 → 4), **apps and care** (5 → 6 → 8), and **Reasoner** (7).
- Phase 9 needs everything else.

## Biggest risks, and what to do about each

| Risk | What to do |
|---|---|
| AI too slow on an old phone | Test speed on the old phone from Phase 1; use the smallest quantised models, lower frame rate, process only when something moves |
| Doll not detected reliably | Test on day one; try several dolls; fine-tune YOLO on ~100 doll photos if needed |
| Venue noise triggers cry/sound detection | Tune thresholds on site; play sounds close to the phone; recorded-audio fallback |
| Video fails across networks | Use a TURN server; keep everything on one local Wi-Fi as a fallback |
| 0.8B Reasoner too weak for open questions | Keep it for alerts and stories (structured input); allow a fallback model for Ask NOEMA |
| Adaption training is slow or fails | Start the dataset right after Phase 0; keep a template-based text fallback |
| Escalation phone call needs a paid service | Use a free trial; fall back to a loud full-screen alert on parent 2's phone |
| Too many features to finish | The phases are in priority order: a demo that stops after Phase 6 is still complete |
