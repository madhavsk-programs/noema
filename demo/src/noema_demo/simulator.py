"""Room-phone simulator: behaves like the nursery phone, so the family app and backend
can be tested without a real phone.

    uv run python -m noema_demo.simulator                     # uses demo/out/demo_credentials.json
    uv run python -m noema_demo.simulator --pair ABC123       # pair as a new room phone first
    uv run python -m noema_demo.simulator --script demo       # play a scripted scenario, then exit
    uv run python -m noema_demo.simulator --phone kitchen     # act as the second (kitchen) room phone

While running, type a letter + Enter:
    c  cry for 4 minutes (sends readings + cry start/end)     z  baby enters the "Bed edge" danger zone
    a  baby alone (no adult)                                  n  an adult comes back
    o  out of cot                                             i  back in the cot
    v  baby out of the camera's view                          r  back in view
    k  knife near the baby                                    s  smoke alarm
    p  pain-like signs (face 2, cry 2, activity 1)            f  face covered while asleep
    h  a smile (saved to Memories)                            x  someone not registered in the room
    b  camera blocked                                         u  camera OK again
    q  quit
Readings are sent every `--minute` seconds (default 60; use e.g. 5 to speed time up).
Commands from the parent app (lullaby, night light, zones, live video offers) are printed.
Like the real room phone it sends a snapshot with important events, an event clip for urgent
ones, and answers Rewind requests by uploading the requested minute (placeholder video bytes).
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import json
import random
import sys
import threading
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx
import websockets

CREDS = Path("demo/out/demo_credentials.json")
# 1x1 JPEG and a stand-in MP4 header: the backend stores them like real uploads.
TINY_JPEG = base64.b64decode(
    "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP////////////////////////////////////////////////////////"
    "//////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA=")
FAKE_MP4 = b"\x00\x00\x00\x18ftypmp42\x00\x00\x00\x00mp42isom" + b"\x00" * 4096


class Room:
    def __init__(self, baby_id: str, device_id: str):
        self.baby_id, self.device_id = baby_id, device_id
        self.frames = 0
        self.started = datetime.now(timezone.utc)
        self.crying_minutes_left = 0
        self.adult_present = 0.8
        self.camera_blocked = False
        self.asleep = False

    def env(self, type_: str, payload: dict, ts: datetime | None = None) -> dict:
        return {"type": type_, "id": str(uuid.uuid4()), "baby_id": self.baby_id, "device_id": self.device_id,
                "source": "room", "ts": (ts or datetime.now(timezone.utc)).isoformat(), "payload": payload}

    def detection(self, payload: dict) -> dict:
        return self.env("detection", payload)

    def reading(self, window_start: datetime) -> dict:
        crying = self.crying_minutes_left > 0
        if crying:
            self.crying_minutes_left -= 1
        return self.env("reading", {
            "window_start": window_start.isoformat(),
            "cry_seconds": round(random.uniform(35, 55), 1) if crying else 0.0,
            "cry_intensity": 0.7 if crying else None,
            "movement": round(random.uniform(0.55, 0.8) if crying else random.uniform(0.2, 0.4), 3),
            "sleep_state": "asleep" if self.asleep else "awake",
            "baby_in_view": 0.0 if self.camera_blocked else 0.95,
            "baby_in_cot": 0.9,
            "adult_present": self.adult_present,
            "noise_db": 72.0 if crying else 45.0,
            "light_lux": 180.0,
            "quality": {"video": 0.05 if self.camera_blocked else 0.9, "audio": 0.95,
                        "camera_blocked": self.camera_blocked},
        })

    def heartbeat(self) -> dict:
        self.frames += 300
        rewind_from = max(self.started - timedelta(hours=3), datetime.now(timezone.utc) - timedelta(hours=4))
        return self.env("heartbeat", {"battery_pct": 87, "charging": True, "temperature_c": 34.0,
                                      "storage_free_mb": 6100, "fps": 8.0, "camera_ok": not self.camera_blocked,
                                      "mic_ok": True, "rewind_minutes": 180, "rewind_from": rewind_from.isoformat(),
                                      "video_source": "camera", "video_files": ["demo_infant_cry.mp4", "demo_sleep.mp4"],
                                      "frames_analysed": self.frames, "bytes_sent": self.frames * 3,
                                      "app_version": "simulator", "model_versions": {"yolo": "sim", "cry": "sim"}})

    URGENT = {"z", "k", "s", "a", "o", "f", "x"}
    SNAPSHOT = {"c", "z", "k", "s", "a", "o", "v", "p", "f", "x"}

    def action(self, key: str) -> list[dict]:
        if key == "c":
            self.crying_minutes_left = 4
            return [self.detection({"kind": "cry", "phase": "start", "confidence": 0.93, "intensity": 0.7,
                                    "reason_hint": {"label": "tired", "confidence": 0.55}})]
        if key == "z":
            return [self.detection({"kind": "zone", "zone_id": "z-bed-edge", "zone_name": "Bed edge",
                                    "zone_kind": "danger", "transition": "enter", "confidence": 0.9})]
        if key == "a":
            self.adult_present = 0.0
            return [self.detection({"kind": "presence", "what": "baby_alone", "alone_seconds": 600,
                                    "confidence": 0.9})]
        if key == "o":
            return [self.detection({"kind": "presence", "what": "out_of_cot", "confidence": 0.88})]
        if key == "i":
            return [self.detection({"kind": "presence", "what": "in_cot", "confidence": 0.9})]
        if key == "n":
            self.adult_present = 0.9
            return [self.detection({"kind": "presence", "what": "adult_returned", "confidence": 0.9})]
        if key == "v":
            return [self.detection({"kind": "presence", "what": "out_of_view", "confidence": 0.8})]
        if key == "r":
            return [self.detection({"kind": "presence", "what": "back_in_view", "confidence": 0.85})]
        if key == "p":
            return [self.detection({"kind": "body", "what": "pain_signs", "pain_score": 8.3,
                                    "signs": {"face": 2, "cry": 2, "activity": 1}, "confidence": 0.7})]
        if key == "f":
            self.asleep = True
            return [self.detection({"kind": "body", "what": "face_covered", "confidence": 0.6})]
        if key == "h":
            return [self.detection({"kind": "body", "what": "smile", "confidence": 0.8})]
        if key == "x":
            return [self.detection({"kind": "unknown_adult", "best_match_score": 0.31, "confidence": 0.7})]
        if key == "k":
            return [self.detection({"kind": "hazard_object", "label": "knife", "distance": 0.15,
                                    "confidence": 0.86})]
        if key == "s":
            return [self.detection({"kind": "dangerous_sound", "label": "smoke_alarm", "loudness_db": 88,
                                    "confidence": 0.94})]
        if key == "b":
            self.camera_blocked = True
            return [self.detection({"kind": "device_health", "what": "camera_blocked", "confidence": 0.99})]
        if key == "u":
            self.camera_blocked = False
            return [self.detection({"kind": "device_health", "what": "camera_ok", "confidence": 0.99})]
        return []


def _stdin_keys(loop: asyncio.AbstractEventLoop, queue: asyncio.Queue) -> None:
    for line in sys.stdin:
        loop.call_soon_threadsafe(queue.put_nowait, line.strip().lower()[:1])
    loop.call_soon_threadsafe(queue.put_nowait, "q")


SCRIPTS = {
    # (delay seconds, key)
    "demo": [(2, "c"), (8, "z"), (4, "k"), (4, "b"), (3, "u")],
    # Phase 3: perception events, each followed by its "situation over" event
    "perception": [(2, "v"), (3, "r"), (2, "a"), (3, "n"), (2, "p"), (2, "f"), (2, "h"), (2, "x"), (2, "o"), (3, "i")],
}


def upload(base: str, token: str, kind: str, data: bytes, ctype: str, **meta) -> str:
    clip_id = str(uuid.uuid4())
    m = {"clip_id": clip_id, "kind": kind, "start": datetime.now(timezone.utc).isoformat(),
         "duration_s": 60 if ctype == "video/mp4" else 0, **meta}
    r = httpx.post(f"{base}/v1/device/clips", headers={"Authorization": f"Bearer {token}"},
                   data={"meta": json.dumps(m)}, files={"file": ("clip", data, ctype)}, timeout=30)
    print(f"  -> uploaded {kind}: {r.status_code}")
    return clip_id


async def run(base: str, token: str, baby_id: str, device_id: str, minute: float, script: str | None) -> None:
    room = Room(baby_id, device_id)
    ws_url = base.replace("http", "ws", 1) + f"/ws/device?token={token}"
    async with websockets.connect(ws_url) as ws:
        print(f"Connected as room phone {device_id[:8]} for baby {baby_id[:8]}")

        async def send(envs: list[dict]) -> None:
            if envs:
                await ws.send(json.dumps(envs))

        async def act(key: str) -> None:
            envs = room.action(key)
            snap_id = None
            if envs and key in Room.SNAPSHOT:
                snap_id = str(uuid.uuid4())
                envs[0]["payload"]["snapshot_id"] = snap_id
            await send(envs)
            if not envs:
                return
            event_id = envs[0]["id"]
            await asyncio.sleep(0.3)  # let the backend raise the alert first
            if snap_id:
                await asyncio.to_thread(upload, base, token, "snapshot", TINY_JPEG, "image/jpeg",
                                        clip_id=snap_id, event_id=event_id)
            if key == "h":
                await asyncio.to_thread(upload, base, token, "memory", TINY_JPEG, "image/jpeg", event_id=event_id)
            if key in Room.URGENT:
                await asyncio.to_thread(upload, base, token, "event", FAKE_MP4, "video/mp4", event_id=event_id)

        async def receiver() -> None:
            async for raw in ws:
                msg = json.loads(raw)
                if "ack" in msg or "error" in msg:
                    if msg.get("error"):
                        print("  backend error:", msg["error"])
                    continue
                p = msg.get("payload", {})
                print(f"  <- {msg.get('type')}: {p.get('action') or p.get('kind')} {json.dumps(p)[:120]}")
                if p.get("action") == "rewind_request":
                    asyncio.create_task(asyncio.to_thread(
                        upload, base, token, "rewind", FAKE_MP4, "video/mp4",
                        request_id=p["request_id"], start=p["start"]))

        async def clock() -> None:
            # Each tick reports the window that just ended, in real time, so alerts and the
            # timeline line up with "now" even when --minute speeds things up.
            beat = 0
            while True:
                await asyncio.sleep(minute)
                window = datetime.now(timezone.utc).replace(microsecond=0) - timedelta(minutes=1)
                await send([room.reading(window)] + ([room.heartbeat()] if beat % 2 == 0 else []))
                beat += 1

        tasks = [asyncio.create_task(receiver()), asyncio.create_task(clock())]
        await send([room.heartbeat()])
        try:
            if script:
                for delay, key in SCRIPTS[script]:
                    await asyncio.sleep(delay)
                    print(f"[script] {key}")
                    await act(key)
                await asyncio.sleep(max(3, minute * 5))  # let the crying minutes play out
                return
            queue: asyncio.Queue[str] = asyncio.Queue()
            threading.Thread(target=_stdin_keys, args=(asyncio.get_running_loop(), queue), daemon=True).start()
            print("Keys: c cry, z zone, a alone, o out of cot, k knife, s smoke, b blocked, u ok, q quit")
            while (key := await queue.get()) != "q":
                await act(key)
        finally:
            for t in tasks:
                t.cancel()


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="NOEMA room-phone simulator")
    ap.add_argument("--base", default="http://localhost:8000")
    ap.add_argument("--pair", help="pairing code from the parent app; pairs as a new room phone")
    ap.add_argument("--minute", type=float, default=60.0, help="seconds per simulated minute")
    ap.add_argument("--script", choices=sorted(SCRIPTS), help="play a scripted scenario and exit")
    ap.add_argument("--phone", choices=["nursery", "kitchen"], default="nursery", help="which seeded room phone to be")
    args = ap.parse_args(argv)

    if args.pair:
        r = httpx.post(f"{args.base}/v1/devices/pair", json={"code": args.pair, "name": "Simulated room phone"})
        r.raise_for_status()
        d = r.json()
        token, baby_id, device_id = d["device_token"], d["baby_id"], d["device_id"]
    else:
        c = json.loads(CREDS.read_text(encoding="utf-8"))
        phone = c["room_phone"] if args.phone == "nursery" else c["kitchen_phone"]
        token, baby_id, device_id = phone["device_token"], c["baby_id"], phone["device_id"]
    try:
        asyncio.run(run(args.base, token, baby_id, device_id, args.minute, args.script))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
