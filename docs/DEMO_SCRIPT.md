# NOEMA demo script (about 6½ minutes)

One story through four screens: **NOEMA Eye** (the room phone, landscape, on a stand above the cot), **Priya's phone**
(parent, English, mirrored to the projector), **Sunita's tablet** (nanny, Hindi, landscape) and the **doctor's laptop**. Every step has a fallback on the **stage panel**
(laptop, second browser tab: `http://localhost:8000/doctor/stage.html`). If a phone or camera misbehaves, press that
scene's button and keep talking. The rest of the story runs exactly the same.

Before you start:

1. `uv run python -m noema_demo.stage preflight` prints **READY**.
2. Press **Reset the stage**.
3. The doll lies in the cot, the knife and the blanket are in reach, the speaker is next to the room phone.
4. On Priya's phone, open the **Home** tab. Stand Sunita's tablet in landscape where the judges can see it.
5. On NOEMA Eye, check the green cot outline and the corner brackets around the doll.

| Time | Who acts | What you do | What they see | Say | Fallback (stage panel) |
|---|---|---|---|---|---|
| 0:00 | Presenter | Hold up the old phone | NOEMA Eye: full camera with the AI drawn on it: the cot outline, brackets on Aarav, his breathing pulse, the state shape morphing | "Every Indian home has an old phone in a drawer. NOEMA turns it into a nurse that never sleeps. Everything you see drawn here is computed on this phone; no video leaves the room." | - |
| 0:20 | Priya | Show the **Home** screen, then tap the live photo | Home: live photo, "Asleep since …", today's rings; then live video. Press talk-back: "Hi Aarav!" | "Live video, phone to phone. And the parent can talk back." | If live video fails, skip it; say "on the venue Wi-Fi" |
| 0:40 | Presenter | Play the cry sound on the speaker by the room phone and walk away | After ~30 s: Priya gets **"Aarav has been crying"** with the reason and how sure NOEMA is; the room phone plays **Priya's own voice** soothing | "No one is in the room, so NOEMA soothes him in his mother's voice, and tells her why it's alerting: crying 3 minutes, no adult present." | **cry** |
| 1:20 | Sunita | On the tablet, tap **मैं बच्चे के पास हूँ** (I'm with the baby) | The alert on Priya's phone turns to "Someone is with the baby" | "The nanny answers in Hindi; everyone sees she's on it." | (tap it on Priya's phone) |
| 1:35 | Presenter | Slide the doll to the bed edge | NOEMA Eye flashes the red danger zone and banner; Priya gets **"Aarav is in the Bed edge zone"** | "Danger zones are drawn right on the camera, with a finger." | **zone** |
| 1:50 | Presenter | Put the knife next to the doll | A pulsing red box around the knife on NOEMA Eye; **"Dangerous object near Aarav"** | "It knows the objects that hurt babies." | **knife** |
| 2:05 | Presenter | Lay the blanket over the doll's face. **Nobody answers.** | Emergency **"Aarav's face is covered"**. At 30 s it goes to the next person; at 60 s **every phone rings full-screen** | "If nobody answers, NOEMA doesn't give up: next person, then it rings every phone like a call, then it shows the nearest children's hospital." | **face_covered** |
| 3:05 | Presenter | Remove the blanket and knife, put the doll back | Alerts close themselves | "And when the danger is gone, the alerts close themselves." | **all_clear** |
| 3:20 | Priya | Home: read the AI line ("Calmer than usual today"), then **Ask NOEMA**: "When did Aarav last eat?"; then the **Story** tab | His own normal in one line; the answer from his records; the day's story | "NOEMA learned *this* baby's normal over a week, so it only bothers you when it's unusual for him. And you can ask in your own words." | - |
| 3:50 | Priya | **Health** tab **→ Medicines → Scan prescription**, photograph the paper prescription | Three medicine cards; one has **"Check dose amount: smudged"** in amber; Calpol shows the dose check against his weight; nothing reaches the nanny yet | "Gemini reads the doctor's handwriting, NOEMA checks the dose against his weight and allergies, and anything unclear is flagged. Nothing reaches the nanny until a person approves it." | If the scan fails, demo mode uses the saved reading of the sample prescription (it says so on screen) |
| 4:30 | Doctor | On the laptop: **patients list** → Aarav → **Medicines** → **Approve** Calpol; **Edit** Vitamin D3 to 09:00, 18:00 | Sunita's phone updates the moment you save; she gets **"दवा अपडेट"** | "The paediatrician sees all her babies, sorted by who needs her. She changes a dose, and the nanny's phone updates in under a second." | - |
| 5:00 | Presenter | Press **dose** on the stage panel (or wait for a real dose time) | Sunita's phone speaks **"दवा का समय: Zinc syrup, 5 ml दें"** and shows the syringe filled to 5 ml. She taps **Given** and takes a photo | "Picture and voice reminders in her language; the syringe shows exactly how much. The photo, plus the room camera seeing an adult there, is the proof." | **dose** |
| 5:30 | Sunita | On the tablet: **Temperature** tile, + / − to 38.6, Save | Priya: **"Fever: 38.6 °C"** with what to do | "Fever rules change with age. Under three months, any fever means call the doctor now." | **fever** |
| 5:45 | Priya | **Health** tab **→ Share 7 days** → WhatsApp | The PDF opens: sleep, crying, feeds, medicines, growth, vaccines | "One tap, and the doctor gets a week of facts instead of a tired parent's memory." | Doctor laptop: **Report: 7 days** |
| 6:05 | Presenter | Tap the shield on NOEMA Eye | Privacy sheet: frames analysed on the phone vs bytes sent | "All of this ran on an old phone. Video never left the room. NOEMA: understanding what words cannot express." | - |

Between runs, press **Reset the stage**: it closes the alerts, stops sounds and removes the demo dose.

## Backup

- **Screen recording of a perfect run.** Record each phone with `adb shell screenrecord /sdcard/noema.mp4` (stop with Ctrl+C, then `adb pull /sdcard/noema.mp4`). Record the laptop with Win+Alt+R. Keep the files on the laptop desktop.
- If the venue network fails completely, use the laptop's mobile hotspot (see `DEMO_SETUP.md`). If everything fails, play the recording and narrate the same lines.
