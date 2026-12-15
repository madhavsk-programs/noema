"""Who can do what for a baby. Parents decide everyone else's role."""

from enum import StrEnum

from .models import Role


class Perm(StrEnum):
    view_live = "view_live"
    view_timeline = "view_timeline"
    view_readings = "view_readings"
    view_alerts = "view_alerts"
    ack_alerts = "ack_alerts"
    view_care_logs = "view_care_logs"
    write_care_logs = "write_care_logs"
    send_commands = "send_commands"
    manage_members = "manage_members"
    manage_devices = "manage_devices"
    view_reports = "view_reports"
    manage_medicines = "manage_medicines"


PERMISSIONS: dict[str, set[Perm]] = {
    Role.parent: set(Perm),
    Role.grandparent: {
        Perm.view_live, Perm.view_timeline, Perm.view_readings, Perm.view_alerts,
        Perm.ack_alerts, Perm.view_care_logs, Perm.write_care_logs,
    },
    # Nanny / daycare: logs, alerts and the routine, plus the live picture and Talk / Soothe, since the home's
    # tablet is the baby control panel she uses. No history (timeline, Rewind, charts) and no settings.
    Role.caregiver: {
        Perm.view_alerts, Perm.ack_alerts, Perm.view_care_logs, Perm.write_care_logs,
        Perm.view_live, Perm.send_commands,
    },
    Role.doctor: {
        Perm.view_timeline, Perm.view_readings, Perm.view_alerts, Perm.view_care_logs,
        Perm.write_care_logs, Perm.view_reports, Perm.manage_medicines,
    },
}


def has_perm(role: str, perm: Perm) -> bool:
    return perm in PERMISSIONS.get(role, set())


# Alerts a caregiver (nanny) doesn't need: planning and housekeeping that parents handle.
PARENT_ONLY_ALERTS = ("health:vaccine", "health:growth", "room:", "device:", "pattern:", "routine:missed",
                      "medicine:missed", "medicine:not_given", "medicine:too_soon", "medicine:too_many", "medicine:double")


def can_see_clip(role: str, kind: str) -> bool:
    """Snapshots and alert clips go with the live picture; Rewind minutes and memories are history (parents' side)."""
    if kind == "snapshot":
        return has_perm(role, Perm.view_live) or has_perm(role, Perm.view_timeline)
    if kind == "event":
        return has_perm(role, Perm.view_live)
    return has_perm(role, Perm.view_live) and has_perm(role, Perm.view_timeline)


def role_sees_alert(role: str, category: str | None) -> bool:
    """Caregivers see what needs them now (safety, crying, health, SOS); parents and others see everything."""
    if role != "caregiver" or not category:
        return True
    return not any(category == p or (p.endswith(":") and category.startswith(p)) for p in PARENT_ONLY_ALERTS)
