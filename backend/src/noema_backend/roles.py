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
    # Nanny / daycare: logs, alerts and the routine, but no live video or history charts.
    Role.caregiver: {
        Perm.view_alerts, Perm.ack_alerts, Perm.view_care_logs, Perm.write_care_logs,
    },
    Role.doctor: {
        Perm.view_timeline, Perm.view_readings, Perm.view_alerts, Perm.view_care_logs,
        Perm.write_care_logs, Perm.view_reports, Perm.manage_medicines,
    },
}


def has_perm(role: str, perm: Perm) -> bool:
    return perm in PERMISSIONS.get(role, set())
