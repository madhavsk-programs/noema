# NOEMA event contract (v1)

The one message format shared by the room phone, backend, family app, doctor dashboard and NOEMA-Reasoner. **The source of truth is [`src/noema_contract/models.py`](src/noema_contract/models.py).**

- [`schema/envelope.schema.json`](schema/envelope.schema.json): JSON Schema, for generating Kotlin, Dart and TypeScript types
- [`examples/`](examples/): one valid example of each message

After any change to `models.py`, regenerate them (from the repo root):

```
uv run python -m noema_contract.export
```

## Envelope

```json
{
  "schema_version": "1.0",
  "id": "uuid — unique; resending the same id is safe",
  "type": "reading | detection | heartbeat | care_log | alert | alert_update | command",
  "baby_id": "uuid",
  "device_id": "uuid or null",
  "source": "room | family | doctor | engine | backend",
  "ts": "ISO-8601 with timezone",
  "payload": { "depends on type" }
}
```

| type | sent by | how often | what's in payload |
|---|---|---|---|
| `reading` | room phone | every minute | crying seconds, movement, sleep state, baby in view/cot, adult present, noise, light, breathing, pain score, signal quality |
| `detection` | room phone | when something happens | `kind`: cry, cough, zone, presence, unknown_adult, hazard_object, dangerous_sound, body, room_condition, device_health |
| `heartbeat` | room phone | every 30 s | battery, charging, temperature, storage, fps, camera/mic ok, Rewind minutes and start, video source, demo video files, frames analysed, bytes sent |
| `care_log` | family app, doctor | when someone logs | `kind`: feed, diaper, sleep, medicine, temperature, symptom, growth, activity |
| `alert` | engine | when the engine decides | severity, category, title, message, reasons (observed vs usual), confidence, recommended action |
| `alert_update` | family app, doctor, engine | on tap | with_baby, dismissed, escalated, resolved, feedback_useful / not_useful |
| `command` | family app (parents; `rewind_request` also grandparents) | on tap | play_sound, stop_sound, night_light, snapshot, set_zones, set_settings, rewind_request, use_video_source |
| `signal` | family app ↔ room phone | live video set-up | WebRTC offer / answer / ice / hangup; relayed, never stored |
| `clip` | backend | after an upload | a snapshot, event clip or Rewind minute is ready: fetch `GET /v1/babies/{id}/clips/{clip_id}/file` |

Rules: every time has a timezone; fractions are 0..1; zone coordinates are 0..1 of the camera frame, origin top-left; unknown fields are rejected.

## Where to send them

| Who | How |
|---|---|
| Room phone | WebSocket `/ws/device?token=<device token>` (send one envelope or a list; receives commands) or `POST /v1/device/envelopes` (offline flush) |
| Family app / doctor | WebSocket `/ws/app?token=<user token>&baby_id=<id>` (receives everything their role may see; can send care logs, alert updates, commands) or `POST /v1/babies/{id}/envelopes` |
