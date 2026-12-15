"""Demo mode: one switch (NOEMA_DEMO_MODE=true) that makes NOEMA's waits stage-sized.

Real timers are minutes long (a missed dose after 30 min, the same alert not repeated for
10 min). On stage they are divided by 15, never below 10 seconds, so a whole story fits in
a few minutes. Nothing else changes: the same rules run.
"""

from __future__ import annotations

from datetime import timedelta

from .config import get_settings

DEMO_FACTOR = 15
DEMO_FLOOR = timedelta(seconds=10)


def demo() -> bool:
    return get_settings().demo_mode


def scaled(td: timedelta) -> timedelta:
    return max(DEMO_FLOOR, td / DEMO_FACTOR) if demo() else td


class Waits(dict):
    """A dict of timedeltas that are scaled in demo mode when read."""

    def __getitem__(self, key):
        return scaled(super().__getitem__(key))
