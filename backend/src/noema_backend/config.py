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

    @property
    def is_postgres(self) -> bool:
        return self.database_url.startswith("postgresql")


@lru_cache
def get_settings() -> Settings:
    return Settings()
