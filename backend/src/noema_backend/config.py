from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="NOEMA_", env_file=".env", extra="ignore")

    database_url: str = "sqlite+aiosqlite:///./noema.db"
    jwt_secret: str = "dev-only-change-me-noema-local-secret-0001"
    jwt_days: int = 30
    pairing_code_minutes: int = 10
    fcm_credentials: str | None = None
    timezone: str = "Asia/Kolkata"
    data_dir: str = "data"  # uploaded snapshots and clips (git-ignored)
    max_upload_mb: int = 60
    # How long uploads are kept on the backend (the room phone keeps its own Rewind).
    keep_rewind_hours: int = 24
    keep_event_clip_days: int = 7
    keep_snapshot_days: int = 7
    # WebRTC: STUN finds each phone's public address; TURN relays video when phones
    # can't connect directly (e.g. mobile data). Add a TURN server for demos across networks.
    stun_urls: list[str] = ["stun:stun.l.google.com:19302"]
    turn_url: str | None = None
    turn_username: str | None = None
    turn_credential: str | None = None

    @property
    def is_postgres(self) -> bool:
        return self.database_url.startswith("postgresql")


@lru_cache
def get_settings() -> Settings:
    return Settings()
