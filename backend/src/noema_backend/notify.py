"""Push notifications. Uses Firebase Cloud Messaging when credentials are configured,
otherwise logs (and remembers) what would have been sent."""

from __future__ import annotations

import asyncio
import logging
from dataclasses import dataclass, field

log = logging.getLogger(__name__)


@dataclass
class PushMessage:
    tokens: list[str]
    title: str
    body: str
    data: dict[str, str]
    urgent: bool


class Notifier:
    async def send(self, msg: PushMessage) -> None:  # pragma: no cover - interface
        raise NotImplementedError


@dataclass
class LogNotifier(Notifier):
    sent: list[PushMessage] = field(default_factory=list)

    async def send(self, msg: PushMessage) -> None:
        self.sent.append(msg)
        log.info("PUSH (not sent, no FCM) to %d device(s): %s - %s", len(msg.tokens), msg.title, msg.body)


class FcmNotifier(Notifier):
    def __init__(self, credentials_path: str):
        import firebase_admin  # optional dependency: uv sync --extra fcm
        from firebase_admin import credentials

        if not firebase_admin._apps:
            firebase_admin.initialize_app(credentials.Certificate(credentials_path))

    async def send(self, msg: PushMessage) -> None:
        if not msg.tokens:
            return
        from firebase_admin import messaging

        message = messaging.MulticastMessage(
            tokens=msg.tokens,
            notification=messaging.Notification(title=msg.title, body=msg.body),
            data=msg.data,
            android=messaging.AndroidConfig(priority="high" if msg.urgent else "normal"),
        )
        await asyncio.to_thread(messaging.send_each_for_multicast, message)


def build_notifier(credentials_path: str | None) -> Notifier:
    if credentials_path:
        try:
            return FcmNotifier(credentials_path)
        except Exception:
            log.exception("FCM setup failed; falling back to log-only notifications")
    return LogNotifier()
