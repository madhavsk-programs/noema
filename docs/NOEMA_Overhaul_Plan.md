# NOEMA overhaul plan: built to win the demo

**Goal:** judges understand NOEMA in 3 seconds per screen and remember it. The apps stop being feature-rich and become
*striking*: a live camera with AI drawn on top, one beautiful home screen, a nanny tablet anyone can use, and a doctor
view on the big screen. The backend keeps doing the clever work in the background; the screens show only the moments
that matter.

## 1. Devices at the venue

| Device | Role | Faces |
|---|---|---|
| **Phone 1: camera phone** ("NOEMA Eye") | Landscape, on a stand over the cot and doll. Full-screen camera with the AI drawn on it | Judges at the table |
| **Phone 2: parent phone** ("NOEMA") | In the presenter's hand. Home screen, alerts, live view, talk back, Ask NOEMA | Mirrored to the projector |
| **Samsung tablet: nanny** ("NOEMA Care", same app, caregiver role) | Landscape, next to the cot. Big picture tiles, Hindi voice, SOS | Judges can touch it |
| **Laptop** | Backend, doctor dashboard, stage panel (fallback scenes) | Projector |

**Two phones are enough to run the story, but bring the tablet.** NOEMA's hero story is "the parent is away, the nanny
is with the baby". With two phones, the nanny side means signing in and out on the parent phone mid-demo, which kills
the flow. A tablet makes that role tangible, shows the accessibility work (big tiles, Hindi voice) on a screen judges
can read, and lets two people present at once.

**Mirror the parent phone to the projector.** Phone screens are unreadable from a judging table. `scrcpy` over USB
mirrors it to the laptop with no app on the phone (it's an open-source download; I'll ask before getting it).

## 2. Design principles (judge-first)

1. **One hero per screen.** The biggest thing on each screen is the thing to remember: the camera, the baby's state,
   the next task, the patient who needs attention.
2. **Show, don't describe.** No description paragraphs on home screens. Status is a shape, a colour, a number, a
   ring, a picture. Detail lives one tap away, in a sheet.
3. **Live and moving.** Something is always alive: the camera overlay, a breathing pulse, a cry meter, a ticker of
   events. Motion explains what changed (Material 3 Expressive springs), never decorates.
4. **The AI is visible.** Boxes, zones, confidence rings and "Unusual for Aarav" one-liners make the intelligence
   obvious without explaining it.
5. **Hide, don't delete.** Features that don't serve the demo leave the main screens but the code stays (settings,
   sheets or simply unlinked), so nothing working is lost.

## 3. Camera phone: NOEMA Eye (room app)

**Landscape only, immersive, the camera fills the screen.** Dark UI on top of live video.

- **Live camera preview** (CameraX `Preview`, alongside the existing analysis). The AI is drawn on a `Canvas` overlay
  in the same coordinates:
  - **Baby:** rounded corner-bracket box, label chip "Aarav · Asleep 92%", a soft breathing pulse on the chest region
    with "28 /min".
  - **Zones** drawn *on the camera*: cot (green, dashed outline), danger zones (red, translucent hatch, name tag).
    Draw and edit them with a finger directly on this phone (synced to the backend); the parent app no longer needs a
    zone editor.
  - **People:** caregiver (blue box, "Sunita"), unknown adult (amber, "Unknown"), hazards (red pulsing box, "Knife").
  - **Face** (when close): a few subtle landmark dots; "Face covered" turns the frame red.
- **Alert state:** the screen edge glows and pulses in the severity colour; a large banner slides in ("Aarav's face
  is covered"); it clears with a spring when the cause clears.
- **HUD (minimal):**
  - top-left: NOEMA mark, connection dot, "ON-DEVICE AI" chip
  - top-right: "● REWIND 3 h", frames/s
  - left edge: three live mini-meters (cry level waveform, movement, pain-like score ring)
  - bottom: event ticker chips sliding in ("Cry started", "Adult left", "Soothing in Mom's voice")
  - right edge: a vertical expressive toolbar: Zones · Night light · Soothe · Privacy · Settings
- **Privacy chip** opens a sheet: frames analysed on the phone vs bytes sent (video: 0).
- **Pairing:** one landscape screen, QR scanner on one side and code entry on the other.
- **Removed from the main screen:** caregiver panel, privacy text and the event log (move into sheets).

## 4. Parent app: NOEMA (phone)

**Home is the whole story on one screen.** Top to bottom:

1. **Live hero card:** a live low-res video thumbnail of the cot (or the latest snapshot refreshed every few seconds), with a status
   pill ("Asleep · 1 h 12 m") and a breathing pulse. Tap: full-screen live with talk-back.
2. **Baby state:** one large expressive shape (moon when asleep, sun when awake, burst when crying) that morphs as the
   state changes, plus **one AI line** from NOEMA-Reasoner ("Calmer than his usual Monday").
3. **Today rings:** sleep, feeds, diapers and medicines as wavy progress rings against *his* usual, with numbers only.
4. **Next up chips:** "Nap ~1:10 pm" · "Calpol at 6 pm" · "Vaccine in 3 days".
5. **Alerts:** only open ones, as bold severity cards with a single line and an "I'm on it" button group; the reasons,
   confidence and photo open in a sheet.
6. **Quick actions** (button group): Talk · Soothe (split button: lullaby / white noise / Mom's voice) · Log.

**Navigation:** three tabs (**Home · Health · Story**) and an **Ask NOEMA** floating mic button on every tab.

- **Health:** medicine cards (dose-check badge, approve, scan button), one growth chart, next vaccine with progress,
  and an emergency card button. Symptoms, milestones and the full vaccine list move into sheets.
- **Story:** today's story (read aloud), a visual timeline (icons, not text rows), and a carousel of smiles (memories).
- **Settings:** a short list: language, read-aloud, family settings sheet (auto-soothe, escalation, noisy room),
  privacy, room phones.

**Leaves the main screens:** the caregiver insights screen, the routine editor (becomes part of the nanny tablet), the
standalone memories screen, the parent zone editor, "add a room phone" (moves to settings), the grid of soothe buttons, the "Care today" text lines,
"How sure: …" text (becomes a confidence dot) and "Was this useful?" rows (become a small icon in the alert sheet).

## 5. Nanny tablet: NOEMA Care (same app, caregiver role, landscape)

- **Left pane:** the baby now (state shape and live mini view) and a giant **Next task** card with one Done button.
  At dose time it turns into the dose card: medicine picture, syringe filled to the amount, speaker button, **Given**.
- **Right pane:** a 3×3 grid of big picture tiles (Feed, Diaper, Sleep, Medicine, Temperature, Symptom, Bath, Play,
  Voice note) that speak their names; a large hold-to-talk voice note button.
- **SOS:** a wide red bar along the bottom.
- **Hindi by default**, everything read aloud; text kept to single words under pictures.

## 6. Doctor dashboard and stage panel (laptop)

- Restyle `doctor-web` with the same colour, shape and type tokens: patient cards with a severity edge and big names,
  the baby page as a few large panels (why, medicines, growth, alerts) and fewer tables. Features stay the same.
- The stage panel stays functional and plain (it's for the team, not the judges).

## 7. Design system: Material 3 Expressive

- **Upgrade** Compose Material 3 to the current stable **1.5.0** (via a matching Compose BOM) in both apps. This
  unlocks the Expressive families: `ButtonGroup`, `SplitButton`, toggle buttons, shape-morphing chips, wavy progress
  indicators, and the experimental `LoadingIndicator` and `MaterialShapes`. Experimental APIs stay isolated in a
  small `ui/expressive` package so they can be swapped if they misbehave.
- **Tokens:** brand scheme from NOEMA orange and warm ink, with complete light and dark schemes (dark for the camera
  phone and live screens); dynamic colour off so the demo looks the same on every device. Severity colours: emergency
  red, urgent orange, watch amber, calm green. Shapes: large rounded containers, morphing state shapes. Motion:
  Expressive spring scheme, with a reduced-motion fallback.
- **Typography:** a variable display face for the big numbers and states. This needs a bundled open-licence font (for
  example Roboto Flex, OFL), which is a download I'll ask about.
- **Accessibility kept:** 48 dp+ targets, TalkBack labels on every shape and ring, large text, Hindi and Tamil.

## 8. Fixes found in today's phone testing

- **Camera blocked/clear flapping** every minute in low light: add hysteresis (blocked only after ~20 s, clear only after
  ~10 s steady).
- **Nanny sees parent-only alerts** (vaccines overdue, room noisy): filter alerts by role.
- **Language sync overwrote the nanny's Hindi** with the device language: only sync when the user picks a language in the
  app.
- **Care tiles collapse when switching tabs:** replaced in the redesign.
- **The room app was force-stopped from Settings:** with the camera app always on screen in landscape this matters
  less, but the setup guide adds a "keep it in front, disable battery optimisation" step.

## 9. Order of work

| Step | What | Check on device |
|---|---|---|
| 1 | Foundations: Material 3 1.5 upgrade, theme tokens, shared expressive components, the fixes above | Both apps build and run |
| 2 | **NOEMA Eye**: landscape full-screen camera, overlay drawing, HUD, alert glow, zone drawing on camera | Camera phone (biggest "wow", riskiest) |
| 3 | **Parent Home**: live hero, state shape and AI line, rings, next-up chips, alert cards and sheets, quick actions, Ask FAB | Parent phone |
| 4 | **Nanny tablet** layout (caregiver role, landscape two-pane) | Tablet (or the emulator in tablet size until it arrives) |
| 5 | Health and Story tabs condensed; settings trimmed; unused screens unlinked | Parent phone |
| 6 | Doctor dashboard restyle | Laptop browser |
| 7 | Demo script rewrite (about 4 min, 5 wow moments), screenshot review with the skill's rubric, rehearsals on all devices | All devices |

## 10. Risks

- **Camera preview plus AI analysis plus Rewind encoding plus live video on one phone:** CameraX allows only a few
  simultaneous uses. This gets checked first in step 2; the fallback is drawing analysis frames instead of a separate
  preview.
- **Material 3 1.5 upgrade** may need small code changes; done first, in one step.
- **Tablet model and Android version unknown:** layouts adapt to window size, not device model; test with an emulator in tablet size.
- **Time:** steps 2 and 3 carry the demo; 4 to 6 can shrink if needed.

## 11. Decisions needed

1. Bring the Samsung tablet for the nanny? (Recommended: yes.)
2. Keep NOEMA orange as the brand colour?
3. OK to download `scrcpy` (projector mirroring) and an open-licence variable font?
4. OK to upgrade Compose Material 3 to 1.5.0 in both apps?


## Status (built, not yet tried on devices)

- Done: Material 3 Expressive 1.5 in both apps; NOEMA Eye (landscape camera, AI overlay, rails, toolbar, zone drawing,
  privacy and more sheets); parent Home (live hero, morphing state, AI line, wavy rings, next-up chips, alert pills with
  sheets, Talk / Soothe split button / Log, Ask NOEMA button) with Home · Health · Story tabs; nanny two-pane tablet
  layout with 3-column picture tiles and a voice-note tile; Health tiles; doctor dashboard expressive style layer;
  `GET /v1/babies/{id}/home`, `PUT /v1/device/zones`; caregiver alert filter; language sync fix; blocked-camera hysteresis.
- To check on devices: camera overlay alignment against the live image, morph animation, tablet layout at the real
  width, Hindi on first sign-in, the zone editor saving to the backend.
