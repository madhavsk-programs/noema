# Setting up the demo

The story is in `DEMO_SCRIPT.md`. This page covers getting the laptop, phones and props ready.

## 1. What to bring

- **Laptop** (backend, doctor dashboard, stage panel) and its charger.
- **Room phone**: the old Android phone, on a stand or clamp 1–1.5 m above the cot, angled down, plugged in.
- **Parent phone** (Priya), mirrored to the projector, and a **Samsung tablet** for the nanny (Sunita), in landscape.
- **Room phone** (NOEMA Eye) on a stand above the cot; the app is landscape only.
- Doll, cot or mat, blanket, a sheathed knife, a Bluetooth speaker with the cry sound, and the paper prescription. Print one with `uv run python -m noema_demo.stage prescription` if you don't have a real one.
- USB cable, for `adb install` and screen recording.
- A phone with a hotspot, as the network fallback.

## 2. Network

All phones and the laptop must be on **one network**: the venue Wi-Fi, or the hotspot if it is unreliable. Nothing needs the
internet except Gemini, ElevenLabs and push. Without them NOEMA falls back to the saved sample reading, the phones' own
voices and live (in-app) alerts.

1. Start the backend in demo mode: `uv run python -m noema_demo.stage up`. It prints the address phones should use, such as `http://192.168.1.23:8000`. If several are listed, use the one on the same network as the phones; `172.x` addresses are usually virtual adapters.
2. **Windows firewall.** The first time, in an *admin* PowerShell:
   `New-NetFirewallRule -DisplayName "NOEMA 8000" -Direction Inbound -Protocol TCP -LocalPort 8000 -Action Allow`
3. On each phone, open `http://<that address>:8000/healthz` in the browser. It should show `{"ok":true,...}`.
4. **If a phone can't reach the laptop** (campus and venue networks often block device-to-device traffic): plug it in by USB, run `adb reverse tcp:8000 tcp:8000`, and use `http://localhost:8000` as the server on that phone.
5. To restart the backend **without unpairing the phones**: `uv run python -m noema_demo.stage up --keep`. Plain `up` resets all the data.

## 3. Phones

1. Install the apps (phone on USB, USB debugging on):
   - `adb install -r room-app/app/build/outputs/apk/debug/app-debug.apk` on the room phone
   - `adb install -r family-app/app/build/outputs/apk/debug/app-debug.apk` on the parent phone and the nanny tablet
2. **Parent phone:** sign in as `priya@noema.demo`. The password is in `demo/out/demo_credentials.json`, and the server is the address above. Allow notifications.
3. **Nanny tablet:** sign in as `sunita@noema.demo`. The app switches to Hindi by itself (her account's language); turn the tablet to landscape for the two-pane layout. Read-aloud is on by default.
4. **Room phone:** open NOEMA Room. In the parent app, go to Now → Add a room phone, then scan the QR code. Keep the room phone on charge, with the screen allowed to dim.
5. **Parent app → Settings:**
   - Auto-soothe on, sound: Your voice.
   - **Noisy room** on, if the venue is loud.
   - Baby alone after 30 s is already set by `stage up`.
6. **Parent app → Now → Your voice:** record 20–40 s of soft talking or humming (the person's own voice, with their consent).
7. Draw the **Bed edge** danger zone and the **Cot** zone: Now → room phone → Draw zones. The cot zone matters: without it, an adult lying in view can be taken for the baby. With it, only someone inside the cot counts as the baby (a doll or teddy is always preferred).

## 4. Before every show

```
uv run python -m noema_demo.stage preflight        # must end with READY
uv run python -m noema_demo.stage rehearse --runs 3   # the whole story, automatically (about 2 minutes)
```

Then open `http://localhost:8000/doctor/stage.html` and press **Reset the stage**.

Do a full run with the real phones at least 5 times. Fix anything that fails twice, and record one perfect run as the backup.

## 5. When something goes wrong

| Problem | What to do |
|---|---|
| Room phone offline / camera or mic fails | Use the stage panel's scene buttons: same alerts, same apps |
| Venue noise triggers crying | Parent app → Settings → **Noisy room**; move the speaker closer to the room phone |
| No internet | Switch everything to the hotspot. The scan uses the saved sample reading (demo mode says so); voices use the phones' own TTS |
| Pushes don't arrive | Alerts still show live in the open apps; check `preflight` for phones with no push token |
| An alert didn't come again on a repeat run | Press **Reset the stage** between runs |
| Everything fails | Play the backup recording and narrate the same lines |
