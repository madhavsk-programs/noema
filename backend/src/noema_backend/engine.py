"""NOEMA engine hook.

Every stored envelope passes through `on_envelope`. It returns any alerts the engine
decides to raise; ingest stores them, sends them to the apps and pushes notifications.

Phase 0: no rules yet. Phase 1 adds the first cry rule; Phase 4 adds the personal
baseline, combined signals, confidence and escalation.
"""

from __future__ import annotations

from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertEnvelope, Envelope


async def on_envelope(session: AsyncSession, env: Envelope) -> list[AlertEnvelope]:
    return []
