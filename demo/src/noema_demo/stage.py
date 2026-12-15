"""Stage tools for the live demo.

    uv run python -m noema_demo.stage up            # reset the demo family (stage timings) and start the backend in demo mode
    uv run python -m noema_demo.stage preflight     # is everything ready? (run with the backend up)
    uv run python -m noema_demo.stage rehearse --runs 3   # the whole story, automatically, N times in a row
    uv run python -m noema_demo.stage prescription  # print-ready sample prescription (matches the saved demo reading)

See docs/DEMO_SCRIPT.md for the story and docs/DEMO_SETUP.md for the room.
"""

from __future__ import annotations

import argparse
import asyncio
import io
import json
import os
import shutil
import subprocess
import sys
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path

import httpx

BASE = "http://127.0.0.1:8000"
CREDS = Path("demo/out/demo_credentials.json")
OK, BAD, WARN = "OK  ", "FAIL", "WARN"


def _out(s: str) -> None:
    print(s, flush=True)


def _creds() -> dict:
    if not CREDS.exists():
        sys.exit("No demo family yet: run  uv run python -m noema_demo.stage up")
    return json.loads(CREDS.read_text(encoding="utf-8"))


def _login(c: httpx.Client, email: str, pw: str) -> dict:
    r = c.post("/v1/auth/login", json={"email": email, "password": pw})
    r.raise_for_status()
    return {"Authorization": "Bearer " + r.json()["token"]}


def _demo_baby(babies: list[dict]) -> str:
    """Ask the server, not the credentials file (the file can be from an older seed)."""
    return next((b["id"] for b in babies if b["name"] == "Aarav"), babies[0]["id"])


# ------------------------------------------------------------------ up


def up(args) -> None:
    os.environ["NOEMA_DEMO_MODE"] = "true"
    from noema_backend.config import get_settings

    get_settings.cache_clear()
    from . import seed

    if not args.keep:
        seed.main(["--reset", "--stage"])
    else:
        _out("Keeping the current data (paired phones stay paired).")
    from noema_backend.stage import lan_addresses

    _out("\nDemo mode is ON: short timers, stage panel and scene buttons.")
    for ip in lan_addresses() or ["127.0.0.1"]:
        _out(f"  Phones use:        http://{ip}:8000")
    _out(f"  Doctor dashboard:  http://localhost:8000/doctor/")
    _out(f"  Stage panel:       http://localhost:8000/doctor/stage.html")
    _out(f"  Logins:            {CREDS} (same password for everyone)\n")
    import uvicorn

    uvicorn.run("noema_backend.main:app", host="0.0.0.0", port=8000, reload=False)


# ------------------------------------------------------------------ preflight


def preflight(args) -> None:
    creds = _creds()
    pw, baby = creds["password_for_all_demo_accounts"], creds["baby_id"]
    fails = 0

    def line(state: str, text: str, fix: str = "") -> None:
        nonlocal fails
        fails += state == BAD
        _out(f"[{state}] {text}" + (f"\n        -> {fix}" if fix and state != OK else ""))

    with httpx.Client(base_url=args.server, timeout=10) as c:
        try:
            h = c.get("/healthz").json()
            line(OK, f"Backend is up ({h['database']})")
        except Exception:
            line(BAD, f"Backend not reachable at {args.server}", "start it: uv run python -m noema_demo.stage up")
            sys.exit(1)
        hp = _login(c, "priya@noema.demo", pw)
        baby = _demo_baby(c.get("/v1/babies", headers=hp).json())
        st = c.get("/v1/demo/status", headers=hp, params={"baby_id": baby})
        if st.status_code == 404:
            line(BAD, "Demo mode is off", "restart with: uv run python -m noema_demo.stage up")
            st = None
        else:
            st = st.json()
            line(OK, "Demo mode is on")
        for email in ("priya@noema.demo", "sunita@noema.demo", "dr.mehta@noema.demo"):
            try:
                _login(c, email, pw)
                line(OK, f"Login works: {email}")
            except Exception:
                line(BAD, f"Login fails: {email}", "reseed: uv run python -m noema_demo.stage up")
        if st:
            s = st["settings"]
            line(OK if s.get("alone_minutes", 5) <= 1 else WARN, f"Baby-alone alert after {s.get('alone_minutes', 5)} min",
                 "use stage timings (stage up) or set it in the parent app's settings")
            for d in st["devices"]:
                fresh = d["seconds_ago"] is not None and d["seconds_ago"] < 120
                state = OK if d["connected"] and fresh else BAD if d["room"].lower() == "nursery" else WARN
                extra = f", battery {d['battery_pct']}%" if d.get("battery_pct") is not None else ""
                line(state, f"Room phone '{d['name']}': {'connected' if d['connected'] else 'not connected'}"
                            f"{', seen ' + str(d['seconds_ago']) + ' s ago' if d['seconds_ago'] is not None else ''}{extra}",
                     "open NOEMA Room on it and check it shows the server address below; or use the stage panel's scenes")
                if d.get("camera_ok") is False:
                    line(BAD, f"'{d['name']}' reports its camera is not working", "uncover the lens / restart the app")
            sv = st["services"]
            line(OK if sv["push"] else BAD, "Push notifications (Firebase) configured", "set NOEMA_FCM_CREDENTIALS in .env")
            line(OK if sv["gemini"] else WARN, "Gemini key (prescription scan, translation)",
                 "without it the scan uses the saved sample reading; set NOEMA_GEMINI_API_KEY")
            line(OK if sv["elevenlabs"] else WARN, "ElevenLabs key (natural voice, parent's cloned voice)",
                 "without it phones use their own voice; set NOEMA_ELEVENLABS_API_KEY")
            line(OK if sv["reasoner"] else WARN, "NOEMA-Reasoner endpoint", "without it NOEMA writes with its templates")
            for p in st["people"]:
                if p["role"] in ("parent", "caregiver"):
                    state = OK if p["push_tokens"] else (BAD if p["name"].startswith(("Priya", "Sunita")) else WARN)
                    line(state, f"{p['name']} ({p['role']}): {p['push_tokens']} phone(s) for push",
                         "sign in on that phone in the NOEMA app and allow notifications")
            line(OK if st["open_alerts"] == 0 else WARN, f"{st['open_alerts']} open alerts", "press Reset on the stage panel")
            _out("        Phones should use one of: " + ", ".join(st["server_addresses"] or ["(no network found)"]))
    root = Path.cwd()
    for app in ("room-app", "family-app"):
        apk = root / app / "app/build/outputs/apk/debug/app-debug.apk"
        line(OK if apk.exists() else BAD, f"{app} APK built", f"cd {app}; .\\gradlew.bat :app:assembleDebug")
    models = list((root / "room-app/app/src/main/assets").glob("*.tflite")) + list((root / "room-app/app/src/main/assets").glob("*.task"))
    line(OK if len(models) >= 4 else BAD, f"{len(models)} AI models in the room app", "cd room-app; .\\gradlew.bat downloadModels")
    adb = shutil.which("adb")
    if adb:
        out = subprocess.run([adb, "devices"], capture_output=True, text=True).stdout.strip().splitlines()[1:]
        phones = [x.split()[0] for x in out if x.strip().endswith("device")]
        line(OK if phones else WARN, f"{len(phones)} phone(s) on USB (adb)", "optional: plug in to install APKs or record the screen")
    _out("\nWindows firewall: phones must reach port 8000. If they can't, run once in an admin PowerShell:\n"
         '  New-NetFirewallRule -DisplayName "NOEMA 8000" -Direction Inbound -Protocol TCP -LocalPort 8000 -Action Allow')
    _out(f"\n{'READY' if not fails else str(fails) + ' problem(s) to fix'}")
    sys.exit(1 if fails else 0)


# ------------------------------------------------------------------ rehearse


def _jpeg_prescription() -> bytes:
    from PIL import Image, ImageDraw

    img = Image.new("RGB", (1240, 1754), "white")
    d = ImageDraw.Draw(img)
    lines = ["Dr. Ananya Mehta, MD (Paediatrics)", "Child care clinic", "", "Name: Aarav     Age: 7 months     Weight: 8.5 kg", "",
             "Rx", "1. Calpol 120 mg/5 ml syrup  -  4 ml  SOS if fever above 100 F",
             "2. Zinc syrup 20 mg/5 ml  -  5 ml  OD after feed  x 10 days",
             "3. Cetzine drops  -  ?  1-0-?  x 5 days", "", "Review after 5 days.", "", "Sign: A. Mehta"]
    for i, t in enumerate(lines):
        d.text((110, 140 + i * 60), t, fill="black", font_size=36)
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=88)
    return buf.getvalue()


def prescription(args) -> None:
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(_jpeg_prescription())
    _out(f"Sample prescription: {out} (print it, or show it on a screen to the parent phone's camera)")


async def _run_once(server: str, creds: dict, n: int, wait_escalation: bool) -> list[tuple[str, bool, str, float]]:
    import websockets

    pw, baby = creds["password_for_all_demo_accounts"], creds["baby_id"]
    steps: list[tuple[str, bool, str, float]] = []
    async with httpx.AsyncClient(base_url=server, timeout=30) as c:
        tok = {}
        for who, email in (("parent", "priya@noema.demo"), ("nanny", "sunita@noema.demo"), ("doctor", "dr.mehta@noema.demo")):
            r = await c.post("/v1/auth/login", json={"email": email, "password": pw})
            tok[who] = r.json()["token"]
        H = {k: {"Authorization": "Bearer " + v} for k, v in tok.items()}
        baby = _demo_baby((await c.get("/v1/babies", headers=H["parent"])).json())
        q = {"baby_id": baby}

        async def step(name: str, coro):
            t0 = time.perf_counter()
            try:
                detail = await coro
                steps.append((name, True, detail or "", time.perf_counter() - t0))
            except Exception as e:  # noqa: BLE001
                steps.append((name, False, f"{type(e).__name__}: {e}", time.perf_counter() - t0))

        async def alerts_since(t: datetime) -> list[dict]:
            al = (await c.get(f"/v1/babies/{baby}/alerts", headers=H["parent"])).json()
            return [a for a in al if datetime.fromisoformat(a["ts"]) >= t]

        async def scene(name: str) -> dict:
            r = await c.post(f"/v1/demo/scene/{name}", headers=H["parent"], params=q)
            assert r.status_code == 200, r.text
            return r.json()

        async def s_reset():
            r = await c.post("/v1/demo/reset", headers=H["parent"], params=q)
            assert r.status_code == 200, r.text
            return f"closed {r.json()['resolved']} alerts"

        async def s_cry():
            t = datetime.now(timezone.utc)
            await scene("cry")
            got = [a for a in await alerts_since(t) if a["category"].startswith(("crying", "soothe", "pattern"))]
            assert got, "no crying alert"
            a = next((x for x in got if x["severity"] != "info"), got[0])
            r = await c.post(f"/v1/babies/{baby}/envelopes", headers=H["nanny"], json={
                "type": "alert_update", "id": str(uuid.uuid4()), "baby_id": baby, "source": "family",
                "ts": datetime.now(timezone.utc).isoformat(), "payload": {"alert_id": a["alert_id"], "action": "with_baby"}})
            assert r.status_code == 200, r.text
            await scene("all_clear")
            return f"'{a['title']}' -> nanny: I'm with the baby"

        async def s_zone():
            t = datetime.now(timezone.utc)
            await scene("zone")
            z = [a for a in await alerts_since(t) if a["category"] == "safety:zone_enter"]
            assert z, "no danger-zone alert"
            await scene("all_clear")
            after = [a for a in (await c.get(f"/v1/babies/{baby}/alerts", headers=H["parent"])).json() if a["alert_id"] == z[0]["alert_id"]]
            assert after[0]["status"] == "resolved", f"zone alert is {after[0]['status']} after the baby left the zone"
            return "alert, then closed itself when the baby left the zone"

        async def s_face():
            t = datetime.now(timezone.utc)
            await scene("face_covered")
            e = [a for a in await alerts_since(t) if a["category"] == "safety:face_covered"]
            assert e and e[0]["severity"] == "emergency", "no emergency"
            detail = "emergency raised"
            if wait_escalation:
                for _ in range(25):
                    await asyncio.sleep(2)
                    a = [x for x in (await c.get(f"/v1/babies/{baby}/alerts", headers=H["parent"])).json() if x["alert_id"] == e[0]["alert_id"]][0]
                    if a["escalation_level"] >= 1:
                        detail += f", escalated (step {a['escalation_level']})"
                        break
                else:
                    raise AssertionError("no escalation within 50 s")
            await scene("all_clear")
            return detail

        async def s_dose():
            r = await scene("dose")
            doses = (await c.get(f"/v1/babies/{baby}/doses/today", headers=H["nanny"])).json()
            z = [d for d in doses if d["name"] == "Zinc syrup" and d.get("status") in ("due", "missed")]
            assert z, "no zinc dose due"
            photo = (await c.post(f"/v1/babies/{baby}/photos", headers=H["nanny"], data={"kind": "dose"},
                                  files={"file": ("p.jpg", _jpeg_prescription()[:4000] + b"\xff\xd9", "image/jpeg")})).json()["photo_id"]
            env = {"type": "care_log", "id": str(uuid.uuid4()), "baby_id": baby, "source": "family",
                   "ts": datetime.now(timezone.utc).isoformat(),
                   "payload": {"occurred_at": datetime.now(timezone.utc).isoformat(), "kind": "medicine", "medicine_name": "Zinc syrup",
                               "medicine_id": z[0]["medicine_id"], "dose_id": z[0]["dose_id"], "amount": 5, "unit": "ml",
                               "status": "given", "photo_id": photo}}
            assert (await c.post(f"/v1/babies/{baby}/envelopes", headers=H["nanny"], json=env)).status_code == 200
            after = [d for d in (await c.get(f"/v1/babies/{baby}/doses/today", headers=H["parent"])).json() if d.get("dose_id") == z[0]["dose_id"]]
            assert after[0]["status"] == "given", after
            return f"reminder sent ({r['reminders_sent']}), given with photo"

        async def s_fever():
            t = datetime.now(timezone.utc)
            await scene("fever")
            f = [a for a in await alerts_since(t) if a["category"] == "health:fever"]
            assert f, "no fever alert (maybe one in the last 4 h: press Reset between runs)"
            return f[0]["title"]

        async def s_ask():
            a = (await c.post(f"/v1/babies/{baby}/ask", headers=H["parent"], json={"question": "When did Aarav last eat?"})).json()
            assert a["intent"] == "last_feed" and a["answer"], a
            hi = (await c.post(f"/v1/babies/{baby}/ask", headers=H["nanny"], json={"question": "आज कितना रोया?"})).json()
            assert any("ऀ" <= ch <= "ॿ" for ch in hi["answer"]), hi
            return a["answer"][:70]

        async def s_story():
            s = (await c.get(f"/v1/babies/{baby}/story", headers=H["parent"])).json()
            assert len(s["text"]) > 60, s
            return s["text"][:70]

        async def s_scan():
            r = await c.post(f"/v1/babies/{baby}/prescriptions/scan", headers=H["parent"],
                             files={"file": ("rx.jpg", _jpeg_prescription(), "image/jpeg")})
            assert r.status_code == 201, r.text
            cards = r.json()["medicines"]
            assert cards and all(m["status"] == "pending_review" for m in cards)
            for m in cards:  # keep the stage tidy: scanned cards are removed again
                await c.delete(f"/v1/babies/{baby}/medicines/{m['id']}", headers=H["parent"])
            return f"{len(cards)} cards for review" + (" (saved sample reading)" if r.json()["notes"] else "")

        async def s_doctor():
            pts = (await c.get("/v1/doctor/patients", headers=H["doctor"])).json()
            assert pts and pts[0]["name"] in ("Diya", "Aarav"), pts
            meds = (await c.get(f"/v1/babies/{baby}/medicines", headers=H["doctor"])).json()
            vit = next(m for m in meds if m["name"].startswith("Vitamin"))
            uri = server.replace("http", "ws") + f"/ws/app?token={tok['nanny']}&baby_id={baby}"
            async with websockets.connect(uri) as ws:
                t0 = time.perf_counter()
                times = ["09:00"] if n % 2 else ["09:00", "18:00"]  # alternate, so every run is a real change
                r = await c.put(f"/v1/babies/{baby}/medicines/{vit['id']}", headers=H["doctor"], json={
                    "name": vit["name"], "strength": vit["strength"], "form": vit["form"], "instructions": vit["instructions"],
                    "doses": [{"time_of_day": x, "amount": 1, "unit": "ml"} for x in times]})
                assert r.status_code == 200, r.text
                while True:
                    msg = json.loads(await asyncio.wait_for(ws.recv(), 10))
                    if msg.get("type") == "notice":
                        break
                lag = time.perf_counter() - t0
            return f"{pts[0]['name']} first; dose edit reached the nanny in {lag:.2f} s"

        async def s_report():
            r = await c.get(f"/v1/babies/{baby}/report.pdf", headers=H["parent"], params={"days": 7})
            assert r.status_code == 200 and r.content.startswith(b"%PDF"), r.status_code
            link = (await c.post(f"/v1/babies/{baby}/report/share", headers=H["parent"], json={"days": 7})).json()["url"]
            path = "/" + link.split("://", 1)[1].split("/", 1)[1]
            assert (await c.get(path)).content.startswith(b"%PDF")
            return f"PDF {len(r.content) // 1024} KB, share link works"

        for name, coro in (("Reset the stage", s_reset), ("Cry, alert, nanny responds", s_cry), ("Danger zone", s_zone),
                           ("Face covered: emergency", s_face), ("Dose reminder and proof", s_dose), ("Fever", s_fever),
                           ("Ask NOEMA (English, Hindi)", s_ask), ("Daily story", s_story), ("Prescription scan", s_scan),
                           ("Doctor: patients, live dose edit", s_doctor), ("Report and share link", s_report),
                           ("Reset the stage", s_reset)):
            await step(name, coro())
    return steps


def rehearse(args) -> None:
    creds = _creds()
    passed = 0
    for n in range(1, args.runs + 1):
        _out(f"\nRun {n} of {args.runs}")
        steps = asyncio.run(_run_once(args.server, creds, n, not args.quick))
        for name, ok, detail, secs in steps:
            _out(f"  [{'OK  ' if ok else 'FAIL'}] {name:34s} {secs:5.1f} s  {detail}")
        good = all(ok for _, ok, _, _ in steps)
        passed += good
        if not good and args.stop:
            break
    _out(f"\n{passed} of {args.runs} runs passed")
    sys.exit(0 if passed == args.runs else 1)


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="NOEMA stage tools")
    sub = ap.add_subparsers(dest="cmd", required=True)
    u = sub.add_parser("up", help="reset the demo family and start the backend in demo mode")
    u.add_argument("--keep", action="store_true", help="don't reset the data (keeps paired phones and sign-ins)")
    p = sub.add_parser("preflight", help="check everything before going on stage")
    p.add_argument("--server", default=BASE)
    r = sub.add_parser("rehearse", help="run the whole story automatically")
    r.add_argument("--server", default=BASE)
    r.add_argument("--runs", type=int, default=3)
    r.add_argument("--quick", action="store_true", help="don't wait for the escalation step")
    r.add_argument("--stop", action="store_true", help="stop at the first failed run")
    s = sub.add_parser("prescription", help="write the sample prescription image")
    s.add_argument("--out", default="demo/out/sample_prescription.jpg")
    a = ap.parse_args(argv)
    if sys.stdout.encoding and sys.stdout.encoding.lower() != "utf-8":
        sys.stdout.reconfigure(encoding="utf-8")
    {"up": up, "preflight": preflight, "rehearse": rehearse, "prescription": prescription}[a.cmd](a)


if __name__ == "__main__":
    main()
