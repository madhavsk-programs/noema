# family-app

One Flutter app for parents, grandparents and caregivers; the user's role decides which screens show. **Built from Phase 1.**

- Parent: home status, alerts, timeline, live video, Rewind, settings, danger zones
- Caregiver: picture-and-voice screens, one-tap logs, routine, acknowledgements, SOS
- Talks to the backend over REST + the `/ws/app` WebSocket using the envelopes in [`contract/`](../contract/README.md)
