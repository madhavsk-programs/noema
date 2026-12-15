from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="NOEMA_", env_file=".env", extra="ignore")

    database_url: str = "sqlite+aiosqlite:///./noema.db"
    public_url: str | None = None  # optional override for tunnels / reverse proxies (e.g. https://noema.example.com)
    jwt_secret: str = "dev-only-change-me-noema-local-secret-0001"
    jwt_days: int = 30
    mcp_access_ttl_seconds: int = 3600
    mcp_refresh_days: int = 30
    pairing_code_minutes: int = 10
    fcm_credentials: str | None = None
    timezone: str = "Asia/Kolkata"
    # Demo mode: stage-sized timers, the stage panel (/doctor/stage.html) and scene buttons. Never in real use.
    demo_mode: bool = False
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
    # Prescription scanning (Gemini). Without a key the family app falls back to typing medicines in.
    gemini_api_key: str | None = None
    gemini_model: str = "gemini-2.5-flash"
    # NOEMA-Reasoner: any OpenAI-compatible chat endpoint serving the fine-tuned model.
    # Without it, NOEMA writes with its built-in templates (and Gemini for open questions, if set).
    reasoner_url: str | None = None
    reasoner_model: str = "noema-reasoner"
    reasoner_api_key: str | None = None
    # ElevenLabs: natural voices, the parent's own voice, spoken voice-note translations.
    elevenlabs_api_key: str | None = None
    elevenlabs_voice_id: str = "EXAVITQu4vr4xnSDxMaL"  # "Sarah, mature and reassuring": a premade voice the free plan allows
    elevenlabs_model: str = "eleven_multilingual_v2"  # speaks English, Hindi and Tamil
    # Open-source voice engine used when there is no ElevenLabs key: a Kyutai Pocket TTS server
    # (e.g. https://tts.example.org). English only; clones a voice from a short recording.
    tts_url: str | None = None
    tts_api_key: str | None = None
    tts_voice: str = "alba"  # a stock voice for when no parent voice is set up

    @property
    def is_postgres(self) -> bool:
        return self.database_url.startswith("postgresql")


@lru_cache
def get_settings() -> Settings:
    return Settings()
