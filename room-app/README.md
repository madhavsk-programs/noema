# room-app

The room phone app (spare Android phone in the baby's room). **Built in Phase 1.**

- Kotlin, CameraX, AudioRecord, MediaCodec, LiteRT (TFLite), OpenCV, MediaPipe, WebRTC
- Runs as a foreground service with the screen off
- Sends readings and detections to the backend as envelopes defined in [`contract/`](../contract/README.md)
- Receives `command` envelopes (lullaby, night light, zones, live video)
