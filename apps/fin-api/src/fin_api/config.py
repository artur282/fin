"""Environment-driven settings for the Fin API."""

from __future__ import annotations

from functools import lru_cache

from py_core.pricing import ModelPricing
from pydantic import Field, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

_DEFAULT_JWT_SECRET = "dev-insecure-change-me"


class Settings(BaseSettings):
    """Every value comes from the environment (prefix FIN_) or a local .env file."""

    model_config = SettingsConfigDict(env_prefix="FIN_", env_file=".env", extra="ignore")

    environment: str = "development"
    database_url: str = "postgresql+asyncpg://fin:fin@127.0.0.1:55432/fin"
    jwt_secret: str = _DEFAULT_JWT_SECRET
    jwt_algorithm: str = "HS256"
    access_token_minutes: int = 15
    refresh_token_days: int = 30
    single_user: bool = True
    base_currency: str = "EUR"
    cors_origins: list[str] = ["http://localhost:5173", "http://127.0.0.1:5173"]
    log_level: str = "INFO"
    docs_enabled: bool = True
    # Base64-encoded 32-byte AES-256-GCM master key for per-user AI provider keys.
    # Optional: the deterministic core works without it; only AI provider storage needs it.
    master_key: str | None = None
    # AI cost controls in integer micros. 0 or unset disables the corresponding cap.
    ai_max_cost_micros_per_request: int = Field(default=0, ge=0)
    ai_daily_cost_cap_micros: int = Field(default=0, ge=0)
    # Optional per-model pricing overrides as JSON in FIN_AI_PRICING.
    ai_pricing: dict[str, dict[str, ModelPricing]] = Field(default_factory=dict)

    @field_validator("base_currency")
    @classmethod
    def _validate_currency(cls, value: str) -> str:
        normalized = value.strip().upper()
        if len(normalized) != 3 or not normalized.isalpha():
            raise ValueError("base_currency must be a three-letter ISO-4217 code")
        return normalized

    @model_validator(mode="after")
    def _reject_insecure_production_secret(self) -> Settings:
        if self.environment == "production" and self.jwt_secret == _DEFAULT_JWT_SECRET:
            raise ValueError("FIN_JWT_SECRET must be set in production")
        if self.environment == "production" and len(self.jwt_secret) < 32:
            raise ValueError("FIN_JWT_SECRET must be at least 32 characters in production")
        return self


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
