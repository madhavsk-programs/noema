# room-app: NOEMA Room

The spare Android phone in the baby's room. Native Kotlin. It runs as a foreground service, so it keeps working with the screen dimmed or off.

## What it does (Phase 1)
- **Pairing**: scan the QR code from the family app (ML Kit, on-device) or type the code and server address.
- **Camera** (CameraX, about 640×480):
  - motion and brightness every frame
  - object detection about 4 times a second (MediaPipe EfficientDet-Lite0): the baby (a person or a doll/teddy), other people, a knife or scissors
  - danger and cot zones from the parent app
  - camera-blocked detection
- **Microphone** (MediaPipe YAMNet, about 1 s windows):
  - crying (an episode starts after 2 of 3 crying windows and ends after 6 quiet ones)
  - coughs, smoke alarms, breaking glass
  - loudness
- **Every minute**: a `reading` with crying seconds, movement, sleep guess, baby in view or in the cot, adult present, noise, light and quality.
- **Every 30 s**: a `heartbeat` with battery, charging, temperature and storage. It also sends `device_health` detections for camera blocked, unplugged, battery low and overheating.
- **Commands from parents**: lullaby, white noise and shush (all generated on the phone), stop, night light (the screen glows amber), danger zones.
- **Live video and talk back** (WebRTC). It uses the same camera frames, so monitoring continues while a parent watches. The microphone is shared with the call, so cry detection pauses during live view.
- **Privacy**: video and audio are analysed on the phone. Only small event records go to the backend. Live video goes directly phone to phone.

Everything it sends follows [`contract/`](../contract/README.md).

## Build and install
You need JDK 17+, the Android SDK and `local.properties` containing `sdk.dir=C\:\\Android\\sdk`.

```
gradlew :app:downloadModels
gradlew :app:installDebug
```

`downloadModels` fetches `yamnet.tflite` (~4 MB) and `efficientdet_lite0.tflite` (~4.5 MB) from Google's MediaPipe model storage into `app/src/main/assets/`. They're git-ignored.

## Phase 2 additions
- **Rewind**: H.264 + AAC encoded on the phone into 1-minute MP4s in app storage, kept for the parents' chosen 0–4 hours. Uploaded only when a family member asks for a moment (`rewind_request`).
- **Snapshots and event clips**: a small JPEG with important events, and the minute around urgent ones. Both follow the parents' privacy settings (`set_settings`).
- **Outbox**: every message is saved in SQLite until the backend acknowledges it, so nothing is lost when Wi-Fi drops or the phone restarts.
- **Recorded-video input** (`use_video_source`): analyse a file from `Android/data/app.noema.room/files/videos/` instead of the camera. Copy files with `adb push demo.mp4 /sdcard/Android/data/app.noema.room/files/videos/`.
- **Setup wizard**: live checks for baby in view, light, noise and charging.
- **Room conditions**: too noisy or too bright for 2+ minutes while asleep.
- **Privacy panel**: frames analysed on the phone vs. bytes actually sent.

## Phase 3 additions (on-phone perception)
- **Baby tracking** (ByteTrack idea, single target): low-confidence detections keep the track alive through brief misses. Sends `out_of_view` / `back_in_view` and `out_of_cot` / `in_cot` (cot zone).
- **Baby alone**: awake, visible and no adult for the parents' chosen time (`alone_minutes`), then `adult_returned`.
- **Faces** (MediaPipe Face Landmarker, `face_landmarker.task`):
  - closed eyes feed the sleep tracker
  - a FLACC-style face sign from grimace (brow down, eyes squeezed, nose wrinkled, mouth stretched)
  - smiles are saved to Memories
  - face covered: asleep, the face was seen recently and is now hidden for 30 s while very still
- **Sleep tracker**: eyes, movement and crying. Falling asleep must hold for 2 minutes; waking is reported within about 20 s.
- **Pain-like signs**, every minute: face + cry (strength and continuity) + activity, each 0–2, scaled to 0–10. Two minutes at 5 or more sends `pain_signs` with the breakdown and a photo. These are signs often seen with pain or discomfort, not a diagnosis.
- **Breathing rate** from brightness changes in the chest region while asleep and still. It's reported only when the estimate is reliable. A persistently out-of-range rate sends `breathing_irregular`. "No motion" emergencies are deliberately not sent (a doll would trigger them).
- **Caregiver recognition**: register people on the room phone screen (`mobilenet_v3_small` image embeddings, stored on the phone only). A face that matches no one sends `unknown_adult`. This is demo-grade and switched off until someone is registered.
- **Cry pitch** (autocorrelation, ~250–800 Hz) is attached to cry events.

## Limits (improved in later phases)
- Telling the baby apart from adults is a heuristic: a doll/teddy, or the smallest person, is the baby. Phase 3 trains a proper model.
- Face Landmarker and the image embedder are trained mostly on adults; infant faces and doll faces are detected less reliably.
- The camera AI and Rewind share the camera. During live view the microphone goes to the call, so crying detection and Rewind audio pause.
