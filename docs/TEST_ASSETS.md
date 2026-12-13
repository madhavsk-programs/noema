# Test materials to collect (Phase 0)

Put media in `assets/media/` (git-ignored, because it's large). Check each source's licence before using it on stage.

## Props
- [ ] **Baby doll**, roughly real-baby size, with a visible face. Try 2–3 dolls; keep whichever the detector tracks best.
- [ ] **Cot or mat**, plus a blanket to cover the face for the face-covered test.
- [ ] **Phone stand or clamp** for the room phone, about 1–1.5 m above the cot and angled down.
- [ ] **Bluetooth speaker** to play cry, cough and alarm sounds next to the room phone.
- [ ] **Hazard props**: a kitchen knife (sheathed) and scissors, for the dangerous-objects demo.
- [ ] **2–3 real paper prescriptions** for a child. Blur or cover the patient name and doctor registration number.

## Phones and laptops
- [ ] **An old Android phone** (2–3 GB RAM, Android 8+) as the room phone. Test speed on this one from Phase 1.
- [ ] **A second old phone** for the "kitchen" room (Phase 2).
- [ ] **Parent phone, caregiver phone and doctor laptop** for the demo.
- [ ] **Mobile hotspot** as a fallback for venue Wi-Fi.

## Sound clips
| What | Where to get it | Licence note |
|---|---|---|
| Infant crying (labelled hungry/tired/discomfort/belly pain/burping) | Donate-a-Cry corpus (GitHub: gveres/donateacry-corpus) | Open data; labels are parents' guesses and 84% are "hungry" |
| Crying baby, coughing, glass breaking, clock alarm | ESC-50 dataset (GitHub: karolpiczak/ESC-50) | CC BY-NC: fine for a non-commercial demo, with credit |
| Smoke alarm, siren, bang, dog bark | AudioSet clips via YAMNet's classes, or freesound.org (filter CC0) | Check each clip |
| Mom's voice sample for the lullaby / reminder | Record a teammate's family member, with their consent | Consent in writing |

## Infant video (for sleep, breathing, face-down and pain score)
These need a real baby, so they run on recorded clips through the room phone's video-input switch.
- [ ] **Best option:** record a relative's or friend's baby with the parents' written consent: sleeping (2–3 min, chest visible), awake and calm, crying, lying face down in a safe supervised setting.
- [ ] **Otherwise:** clips with a licence that allows reuse (e.g. Creative Commons on Wikimedia Commons or Pexels). Don't download clips without checking the licence.
- [ ] Note where each clip came from and its licence in `assets/media/SOURCES.md`.

## Already generated
- [x] **Demo week of history** for Aarav: `uv run python -m noema_demo.seed --reset` (see the README).
- [x] **Reasoner starting data**: `demo/out/demo_week.jsonl`, every envelope of the demo week.
