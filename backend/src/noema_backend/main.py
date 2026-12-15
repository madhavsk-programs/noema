from __future__ import annotations

import asyncio
import contextlib
import logging
from pathlib import Path
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from noema_contract import SCHEMA_VERSION

from .config import get_settings
from .db import get_database
from .hub import Hub
from .notify import build_notifier
from . import alerting, crying, doctor, home, stage, growth, health, insights, mcp, mcp_connections, mcp_oauth, medicines, reasoning, routine, scan, vaccines, voice
from .routers import auth, babies, data, media, rtc, ws


@asynccontextmanager
async def lifespan(app: FastAPI):  # noqa: D401
    await get_database().create_all()
    tasks = [asyncio.create_task(media.retention_loop()),
             asyncio.create_task(alerting.loop(app.state.hub, app.state.notifier))]
    yield
    for t in tasks:
        t.cancel()
    for t in tasks:
        with contextlib.suppress(asyncio.CancelledError):
            await t


def create_app() -> FastAPI:
    settings = get_settings()
    app = FastAPI(title="NOEMA backend", version="0.1.0", lifespan=lifespan)
    app.state.hub = Hub()
    app.state.notifier = build_notifier(settings.fcm_credentials)
    app.add_middleware(
        CORSMiddleware,
        allow_origins=["http://localhost:5173", "http://127.0.0.1:5173"],  # doctor-web dev server
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
        expose_headers=["Mcp-Session-Id"],
    )
    for r in (auth.router, babies.router, data.router, media.router, rtc.router, ws.router, insights.router, alerting.router, routine.router,
              health.router, medicines.router, scan.router, vaccines.router, growth.router, reasoning.router, voice.router,
              doctor.router, doctor.public, crying.router, stage.router, home.router,
              mcp_oauth.router, mcp_connections.router, mcp.router):
        app.include_router(r)

    # The doctor dashboard (doctor-web/): plain HTML + JavaScript, served at /doctor.
    web = Path(__file__).resolve().parents[3] / "doctor-web" / "app"
    if web.is_dir():
        from fastapi.staticfiles import StaticFiles

        app.mount("/doctor", StaticFiles(directory=web, html=True), name="doctor")

    @app.get("/healthz", tags=["meta"])
    async def healthz():
        return {"ok": True, "contract": SCHEMA_VERSION, "database": "postgres" if settings.is_postgres else "sqlite"}

    return app


app = create_app()


def run() -> None:
    import uvicorn

    logging.basicConfig(level=logging.INFO)
    uvicorn.run("noema_backend.main:app", host="0.0.0.0", port=8000, reload=False)


if __name__ == "__main__":
    run()
