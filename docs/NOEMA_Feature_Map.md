# NOEMA: Complete Feature Map

**Scope:** a full care environment for a baby or toddler (0 to 3 years) while working parents are away. This covers every feature the product should have, whether or not a competitor already offers it.

**Devices**
- **Room** = spare Android phone in the baby's room (you can add more than one)
- **Parent** = parent's phone
- **Care** = caregiver app (nanny, grandparent, daycare)
- **Doc** = doctor dashboard
- **Cloud** = backend

**Priority**
- **P0** = build for the next-round demo
- **P1** = build right after the demo (full MVP)
- **P2** = later / research extension

---

## 1. Setup and room devices

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 1.1 | Spare-phone room mode | Turns any old Android phone into the room device: screen off, keeps awake, auto-restarts after a crash or reboot | Kotlin foreground service, CameraX, AudioRecord, boot receiver | Room | P0 |
| 1.2 | QR pairing | Parent scans a QR on the room phone to link it to the baby's profile | QR + one-time token, WebSocket | Room, Parent | P0 |
| 1.3 | Setup wizard | Guides phone placement, checks the cot is in frame, tests light and sound levels | Live preview + baby/cot detection check | Room | P0 |
| 1.4 | Auto cot boundary | Detects the cot/bed area automatically; the parent adjusts it by dragging | Object detection + editable polygon | Room, Parent | P1 |
| 1.5 | Multiple rooms | Several old phones (nursery, living room, kitchen); NOEMA follows the toddler from room to room | Multi-device sync, re-identification of the toddler across cameras | Room, Cloud | P1 |
| 1.6 | Device health alerts | Alerts when the room phone is offline, battery is low, it's unplugged, overheating, or the camera is blocked or covered | Battery/thermal APIs, frame-quality check, heartbeat | Room, Parent | P0 |
| 1.7 | Night vision | Readable picture in a dark room | Low-light enhancement model + exposure control; dim red screen as a night light | Room | P1 |
| 1.8 | Works without internet | Room and parent phones on the same Wi-Fi keep working if the internet drops; events sync later | Local network discovery, SQLite buffer | Room, Parent | P1 |
| 1.9 | Sensor add-ons | Connect cheap Bluetooth devices: thermometer, room temperature/humidity sensor, smart plug, smart sock | BLE integrations | Room | P2 |

## 2. Live monitoring

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 2.1 | Live video and audio | Watch and listen from anywhere | WebRTC peer-to-peer, TURN relay as fallback | Parent | P0 |
| 2.2 | Talk back | Parent speaks to the baby or caregiver through the room phone | WebRTC two-way audio | Parent, Room | P0 |
| 2.3 | Background listening | Sound-level bar on the lock screen; audio keeps playing with the app closed | Foreground audio service, notification widget | Parent | P1 |
| 2.4 | Picture-in-picture | Small floating video while using other apps | Android PiP | Parent | P1 |
| 2.5 | Low-data mode | Audio-only, snapshots every N seconds, or events only, for slow mobile data | Adaptive bitrate, stills mode | Parent | P1 |
| 2.6 | Multiple viewers | Both parents and grandparents can watch at once, each with their own permissions | Role-based access, SFU for many viewers | Parent | P1 |
| 2.7 | Remote controls | From the parent phone: play a lullaby or white noise, turn the night light on, take a snapshot | Commands over WebSocket | Parent, Room | P0 |
| 2.8 | Clips and snapshots | Auto-saves a short clip for each event; manual record button | On-device ring buffer, clip upload only on event | Room, Cloud | P1 |
| 2.10 | Rewind (last 3–4 hours) | Dashcam-style loop recording kept only on the room phone; the parent scrubs back through the last 3–4 hours, with event markers on the scrub bar and jump-to-event | MediaCodec H.264 at 480p, ~500–700 kbps, 1-minute segment files, oldest deleted first; remote playback streamed on request over WebRTC | Room, Parent | P0 |
| 2.9 | Smartwatch alerts | Alerts and quick actions on Wear OS / any band that shows phone notifications | Wear OS app, notification mirroring | Parent | P2 |

## 3. Physical safety

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 3.1 | Baby detection and tracking | Knows where the baby is in the frame at all times | YOLO (quantised) + ByteTrack | Room | P0 |
| 3.2 | Out of cot / out of frame | Alerts when the baby leaves the cot or disappears from view | Tracking + zone logic + time persistence | Room | P0 |
| 3.3 | Danger zones | Parent draws zones (bed edge, stairs, door, plug points, kitchen, balcony); alert when the baby/toddler enters | Polygon intersection with tracked box/keypoints | Room, Parent | P0 |
| 3.4 | Face-down sleep | Alerts when the baby rolls onto their tummy while asleep | Pose/face visibility classifier | Room | P1 |
| 3.5 | Face covered | Alerts when a blanket, pillow or toy covers the face | Face visibility + occlusion detection | Room | P1 |
| 3.6 | Standing / climbing | Toddler standing in the cot or climbing furniture or windows | Pose estimation + height-change tracking | Room | P1 |
| 3.7 | Fall detection | Sudden drop, e.g. off the bed or sofa | Fast vertical motion + pose change + thud sound | Room | P1 |
| 3.8 | Choking-hazard objects | Spots small objects, coins, batteries, plastic bags, knives or medicines near the toddler | Custom object detector fine-tuned on hazard items | Room | P2 |
| 3.9 | Baby alone | Alerts when the toddler is awake and no adult has been in the room for X minutes | Person detection + adult/child classification | Room | P0 |
| 3.10 | Known caregivers only | Recognises registered family and nanny; flags an unknown adult in the room | On-device face recognition, opt-in enrolment | Room | P1 |
| 3.11 | Pet near baby | Alerts when a dog or cat is close to a sleeping baby | Object detection + distance | Room | P2 |
| 3.12 | Dangerous sounds | Smoke alarm, glass breaking, loud bang, shouting, dog barking, doorbell | YAMNet sound-event classes | Room | P1 |
| 3.13 | Room conditions | Too hot, cold, humid, noisy or bright for sleep | BLE sensor + mic level + light sensor | Room | P1 |
| 3.14 | Rough handling / shouting | Flags shouting or harsh tone near the baby, and sudden rough movement while a caregiver holds the baby | Audio loudness/tone model + motion analysis | Room | P2 |

## 4. Cry and sound intelligence

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 4.1 | Cry detection | Detects crying and logs start, end, duration and intensity | YAMNet gate → custom cry model | Room | P0 |
| 4.2 | Likely reason for crying | Hungry, tired, discomfort, pain or wants attention, with confidence, using context (time since feed, nap, diaper) | Cry classifier (AST/PANNs fine-tuned) + context fusion | Room, Cloud | P0 |
| 4.3 | Unattended crying log | Records how long the baby cried before someone came; parents see response times | Cry events + adult-entered-room events | Room, Parent | P0 |
| 4.4 | Cough, sneeze, wheeze, gasp | Detects cough patterns, wheezing and gasping during sleep; nightly cough count | Fine-tuned audio event model | Room | P1 |
| 4.5 | Auto-soothe | When crying starts, plays white noise, shushing, a lullaby or a recorded message in mom's own voice; tracks whether it worked | Rules + ElevenLabs voice clone + outcome tracking | Room | P0 |
| 4.6 | Cry diary and trends | Daily/weekly cry time, peak fussy hours, comparison with this baby's normal | Time-series aggregation | Parent | P1 |
| 4.7 | Toddler talk counter | Counts vocalisations, words and back-and-forth turns with adults; language development trend | Speech activity + speaker classification | Room, Parent | P2 |

## 5. Sleep

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 5.1 | Automatic sleep logging | Detects asleep / awake / stirring, with no manual entry | Motion + eyes-open detection + time rules | Room | P0 |
| 5.2 | Breathing motion monitor | Breaths per minute from chest movement while asleep; alert on no movement for N seconds | Optical flow in chest region + signal processing | Room | P1 |
| 5.3 | Sleep score and summary | Morning report: total sleep, wake-ups, longest stretch, trend | Aggregation + NOEMA-Reasoner summary | Parent | P1 |
| 5.4 | Nap prediction | "Best time for next nap: 1:40 to 2:10 pm", from age-based wake windows and this baby's history | Personalised model | Parent, Care | P1 |
| 5.5 | Age-based schedule | Suggested daily sleep schedule that adjusts as the baby grows | Rules from paediatric guidelines | Parent | P1 |
| 5.6 | Sleep training support | Step-by-step plans (e.g. gradual retreat) with nightly progress | Guided programme + tracking | Parent | P2 |
| 5.7 | Safe-sleep checks | Flags loose blankets, pillows or toys in the cot, and the baby sleeping in the wrong position | Object detection in the cot zone | Room | P1 |

## 6. Health and medical

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 6.1 | Pain / discomfort score | 0 to 10 score from face + cry + movement + consolability, broken down by sign | Multimodal fusion inspired by FLACC/NIPS | Room, Cloud | P0 |
| 6.2 | Consolability tracking | After an alert, checks if the score drops once someone helps; escalates if it doesn't | Score trend after intervention | Cloud | P0 |
| 6.3 | Fever tracking | Log temperatures manually or from a Bluetooth thermometer; age-based fever rules (e.g. any fever under 3 months = call the doctor) | Rules from paediatric guidelines | Parent, Care | P1 |
| 6.4 | Symptom log | One tap for vomiting, loose motion, rash, runny nose, cough, with photo | Structured log | Parent, Care | P1 |
| 6.5 | Rash and skin photo journal | Photos of a rash or jaundice over days, side by side | Guided photo capture + timeline | Parent | P1 |
| 6.6 | Jaundice photo screening | Checks newborn skin/eye yellowing from a photo with a colour card | Research model (BiliCam-style) | Parent | P2 |
| 6.7 | Vaccination tracker | India's IAP/UIP schedule, reminders, record of doses given, certificate photos | Schedule rules + reminders | Parent | P0 |
| 6.8 | Post-vaccine watch | Higher sensitivity for fever, crying and pain for 48 hours after a jab | Mode switch in the engine | Cloud | P1 |
| 6.9 | Growth charts | Weight, height and head size on WHO percentile charts | WHO growth standards | Parent, Doc | P1 |
| 6.10 | Milestones | Age-wise checklist (smile, roll, sit, crawl, walk, words); red flags if late; record a video of each | CDC/WHO/IAP milestone lists | Parent | P1 |
| 6.11 | Movement development from video | Analyses general movements and motor skills from routine footage | Research model (General Movements Assessment) | Cloud | P2 |
| 6.12 | Allergy and reaction record | Known allergies, food reactions, medicine reactions | Structured profile | Parent, Doc | P1 |
| 6.13 | Teething tracker | Logs teething signs and which teeth came in | Log + tooth chart | Parent | P2 |
| 6.14 | Health records vault | Prescriptions, lab reports, discharge summaries, all searchable | OCR + storage | Parent, Doc | P1 |
| 6.15 | Emergency medical card | Blood group, allergies, current medicines, doctor's number; shown on the lock screen | Static card + lock-screen widget | Parent, Care | P1 |
| 6.16 | When to call the doctor | Guidance for common problems (fever, vomiting, breathing) from vetted paediatric content | Curated content + rules | Parent, Care | P1 |

## 7. Medicine

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 7.1 | Prescription scanning | Photo of a prescription → medicine cards (name, dose, timing, days); unclear fields flagged | Gemini Vision / PaddleOCR + schema check | Parent | P0 |
| 7.2 | Dose check | Compares dose with age/weight ranges from a vetted paediatric reference; flags duplicates and allergy clashes | Drug database lookup + rules | Cloud | P1 |
| 7.3 | Doctor confirmation | Anything flagged goes to the doctor to approve or fix | Doctor dashboard workflow | Doc | P1 |
| 7.4 | Reminders | Pictorial + voice reminders on the caregiver's phone in their language | Scheduler + ElevenLabs | Care | P0 |
| 7.5 | Dose proof | Caregiver taps "given" with an optional photo/clip; room camera can confirm a caregiver was with the baby | Confirmation + event correlation | Care, Room | P0 |
| 7.6 | Missed-dose alert | Parent alerted if a dose is not confirmed in time | Rule engine | Parent | P0 |
| 7.7 | Dose measuring help | Shows the exact syringe/spoon level with a picture, to avoid liquid-dose errors | Visual dose guide | Care | P1 |
| 7.8 | Stock and expiry | Tracks how much is left, refill reminders, expiry warnings | Inventory | Parent | P2 |

## 8. Feeding, diapers and potty

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 8.1 | Breastfeeding timer | Side, duration, last side used | Timer | Parent | P1 |
| 8.2 | Pumping and milk stash | Pump log, stored milk with dates and expiry | Log + inventory | Parent | P2 |
| 8.3 | Bottle and formula log | Amount and time; daily total vs age guideline | Log | Care, Parent | P0 |
| 8.4 | Auto feeding detection | Room camera notices a bottle feed and asks the caregiver to confirm | Bottle + held-baby detection | Room, Care | P2 |
| 8.5 | Hunger prediction | "Likely hungry in about 20 minutes", from feed history and cues | Personalised time-series model | Parent, Care | P1 |
| 8.6 | Solid food journey | Foods introduced, reactions, allergen introduction plan, Indian baby food recipes by age | Guided plan + content | Parent | P1 |
| 8.7 | Diaper log | Wet/dirty, with a stool colour chart that flags worrying colours | Log + colour guide | Care, Parent | P0 |
| 8.8 | Dehydration watch | Alert if wet diapers drop below the age norm, especially during illness | Rule engine | Parent | P1 |
| 8.9 | Potty training | Toddler potty log, reminders, progress | Log + reminders | Care, Parent | P2 |
| 8.10 | Toddler meals and water | What and how much the toddler ate and drank | Log | Care | P2 |

## 9. Caregiver (nanny / grandparent / daycare)

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 9.1 | Picture-and-voice app | Big icons, no reading needed; every screen spoken in Hindi, Tamil, etc. | Flutter + ElevenLabs/TTS | Care | P0 |
| 9.2 | One-tap logs | Fed, diaper, nap, medicine, bath, play | Icon buttons | Care | P0 |
| 9.3 | Daily routine from parent | Parent sets the day's plan (feed at 11, nap at 1, medicine at 2); caregiver gets step-by-step prompts | Schedule + reminders | Parent, Care | P0 |
| 9.4 | Shift check-in/out | Caregiver arrival/leaving times; handover notes between caregivers | Check-in + notes | Care | P1 |
| 9.5 | Voice notes, translated | Parent records a note in English; caregiver hears it in their own language, and the reply comes back the other way | Speech-to-text + translation + TTS | Parent, Care | P1 |
| 9.6 | Alert acknowledgement | Caregiver taps "I'm with the baby" so the parent knows someone responded | Ack flow + escalation timer | Care | P0 |
| 9.7 | Caregiver insights | For the parent: average response time to crying, tasks done on time, time spent with the baby | Event analytics | Parent | P1 |
| 9.8 | Caregiver training | Short videos: safe sleep, bathing, burping, infant CPR, choking first aid | Content library | Care | P1 |
| 9.9 | SOS button | One big button: calls parents and emergency contacts, shares location | Escalation chain | Care | P0 |
| 9.10 | Daycare mode | One caregiver, many babies, each with their own profile and parent | Multi-child roster | Care | P2 |

## 10. Parent experience

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 10.1 | Home status | At a glance: asleep/awake/crying, who is with the baby, last feed, next medicine | Live state from events | Parent | P0 |
| 10.2 | Smart alerts with reason | Every alert says what happened, why it matters and how sure NOEMA is | Engine + NOEMA-Reasoner | Parent | P0 |
| 10.3 | Alert settings | Choose which alerts matter, quiet hours, sensitivity, urgent vs. summary | Preferences | Parent | P0 |
| 10.4 | Escalation chain | Unanswered alert → parent 2 → grandparent/neighbour → phone call → nearest paediatric hospital | Timers + FCM + phone call fallback | Cloud | P0 |
| 10.5 | Day timeline | Everything that happened today in one scrollable timeline with clips | Event store | Parent | P0 |
| 10.6 | Daily story | Evening summary in plain words ("Aarav slept 3 times, fed 6 times, was fussier than usual after 4 pm") | NOEMA-Reasoner | Parent | P1 |
| 10.7 | Ask NOEMA | Chat questions about the baby's history: "When did he last poop?", "Is he sleeping less this week?" | Reasoner over the event database | Parent | P1 |
| 10.8 | Office mode | Discreet notifications at work; hourly digest instead of every event | Notification batching | Parent | P1 |
| 10.9 | Memories | Auto-captures smiles, first steps and cute moments; monthly highlight video | Smile/expression detection + clip picker | Parent | P1 |
| 10.10 | Co-parenting | Shared access, who-is-on-duty handoff | Roles + schedule | Parent | P1 |
| 10.11 | Multiple children | One app, several children, each with their own baseline | Multi-profile | Parent | P1 |
| 10.12 | Parent wellbeing | Postpartum mood check-in (EPDS questionnaire), parent sleep tracking, support resources | Validated questionnaire + content | Parent | P2 |
| 10.13 | Widgets | Home-screen and lock-screen widgets with live status | Android widgets | Parent | P1 |

## 11. Toddler development and routine

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 11.1 | Screen-time tracking | Detects the toddler watching a TV or phone; daily screen-time total | Screen + gaze direction detection | Room | P2 |
| 11.2 | Activity and play time | Active play vs. sitting still; outdoor time logged by the caregiver | Motion analysis + logs | Room, Care | P2 |
| 11.3 | Age-based activities | Daily play and learning ideas for the toddler's age, for the caregiver | Content library | Care | P1 |
| 11.4 | Rhymes and stories in parent's voice | Plays stories and rhymes in mom's or dad's own voice | ElevenLabs voice clone | Room | P1 |
| 11.5 | Tantrum and behaviour log | Tracks tantrums and their triggers over time | Cry + movement events + caregiver notes | Parent | P2 |
| 11.6 | Visual routine chart | Picture schedule for the toddler (wake, brush, eat, play, nap) | Display on the room phone | Room | P2 |

## 12. Doctor connect

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 12.1 | Doctor dashboard | All linked patients, sorted by who needs attention | React web app | Doc | P0 |
| 12.2 | Pre-visit report | One tap: last 7/30 days of sleep, crying, pain scores, feeds, diapers, temperature, medicines, growth | Report generator (PDF + web) | Parent, Doc | P0 |
| 12.3 | Share on WhatsApp | Send the report or an alert clip to any doctor, even one not on NOEMA | PDF link | Parent | P1 |
| 12.4 | Teleconsult | Book and run a video consult inside the app, with live room-camera access if the parent allows | WebRTC + booking | Parent, Doc | P2 |
| 12.5 | Doctor updates prescription | Doctor edits or approves medicines; reminders update automatically | Shared prescription record | Doc | P1 |
| 12.6 | Doctor-set watch rules | Doctor asks for specific monitoring ("alert if fever above 38.5", "count coughs at night") | Custom rules in the engine | Doc | P2 |
| 12.7 | Nearest hospital | Map of nearby paediatric emergency hospitals with one-tap calling | Maps API | Parent, Care | P1 |

## 13. NOEMA intelligence core

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 13.1 | Personal baseline | Learns this baby's normal crying, movement, sleep and feeding by hour of day | Rolling robust statistics (median/MAD, EWMA) → autoencoder later | Cloud | P0 |
| 13.2 | Combined signals | Lines up sound, video, sleep and caregiver logs in time | Time-windowed event alignment | Cloud | P0 |
| 13.3 | Change detection | Flags real changes from the baby's normal, not just loud moments | Anomaly scoring + change-point detection | Cloud | P0 |
| 13.4 | Confidence | Every output carries a confidence level; bad video or noisy audio lowers it | Calibration + signal-quality scores | Cloud | P0 |
| 13.5 | NOEMA-Reasoner | Our fine-tuned model that turns events into plain explanations, summaries and answers | Qwen LoRA on Adaption | Cloud | P0 |
| 13.6 | Pattern insights | "He sleeps 40 min longer on days with an outdoor walk", "Fussier the day after a late feed" | Correlation mining on history | Parent | P1 |
| 13.7 | Predictions | Next nap, next feed, fussy hours ahead | Personalised time-series models | Parent | P1 |
| 13.8 | Learns from feedback | Parent marks alerts as useful / not useful; alerts get better for this baby | Feedback → threshold tuning | Cloud | P1 |

## 14. Privacy and security

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 14.1 | Video stays home | AI runs on the room phone; only events and chosen clips leave | On-device inference | Room | P0 |
| 14.2 | Encrypted streams | Live video and data encrypted end to end | WebRTC DTLS-SRTP, TLS | All | P0 |
| 14.3 | Roles and permissions | Parent decides who sees what (grandparent: live view; nanny: logs only; doctor: reports only) | Role-based access | Cloud | P0 |
| 14.4 | Who-watched log | Parent sees who viewed the camera and when | Access audit log | Parent | P1 |
| 14.5 | Privacy mode | Camera off automatically when a parent is home, or on a schedule | Geofence / schedule | Room | P1 |
| 14.6 | Data control | Retention settings, export everything, delete everything | Data APIs | Parent | P1 |
| 14.7 | App lock | PIN/biometric lock on the parent app | Android biometrics | Parent | P1 |

## 15. India-first and access

| # | Feature | What it does | How | Where | P |
|---|---|---|---|---|---|
| 15.1 | Indian languages | Hindi, Tamil, Telugu, Bengali, Marathi, Kannada + English across all apps and voice | i18n + TTS | All | P0 (Hindi) |
| 15.2 | WhatsApp alerts | Alerts and daily summaries on WhatsApp for family members without the app | WhatsApp Business API | Cloud | P1 |
| 15.3 | SMS and phone-call fallback | Urgent alerts by SMS or automated call when there's no data | SMS/IVR gateway | Cloud | P1 |
| 15.4 | Works on old, cheap phones | Room app runs on Android 8+ with 2 GB RAM | Quantised models, frame skipping | Room | P0 |
| 15.5 | Voice control | Caregiver can say "medicine given" or "baby fed" instead of tapping | On-device speech recognition | Care | P2 |

---

## Suggested demo set (P0) for the next round

Pick these for a live demo that shows every part of NOEMA working together:

1. Room phone setup with QR pairing → live video, talk back
2. Baby tracking, out-of-cot, danger zone and baby-alone alerts
3. Cry detection with likely reason + auto-soothe in mom's voice
4. Automatic sleep logging
5. Pain/discomfort score with breakdown + consolability escalation
6. Personal baseline → one smart alert with reason and confidence (NOEMA-Reasoner)
7. Prescription scan → caregiver voice reminder in Hindi → dose proof → missed-dose alert
8. Caregiver picture app: one-tap logs, acknowledge alert, SOS
9. Escalation chain
10. Doctor pre-visit report on the dashboard
