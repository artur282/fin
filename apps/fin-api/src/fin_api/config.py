"""Environment-driven settings for the Fin API."""

from __future__ import annotations

import re
from functools import lru_cache
from typing import Literal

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
    # In-memory rate limiting (single process). None means enabled outside test.
    rate_limit_enabled: bool | None = None
    rate_limit_window_seconds: int = Field(default=60, ge=1)
    rate_limit_auth_requests: int = Field(default=20, ge=1)
    rate_limit_refresh_requests: int = Field(default=120, ge=1)
    rate_limit_buckets: dict[str, int] = Field(default_factory=dict)
    # Auth mail delivery. Console is a development sink; production verification needs SMTP.
    mailer_backend: Literal["console", "smtp"] = "console"
    mail_from: str = "Fin <no-reply@localhost>"
    smtp_host: str | None = None
    smtp_port: int = Field(default=587, ge=1, le=65535)
    smtp_username: str | None = None
    smtp_password: str | None = None
    smtp_starttls: bool = True
    smtp_timeout_seconds: float = Field(default=10.0, gt=0)
    web_base_url: str = "http://localhost:5173"
    email_verification_required: bool = False
    email_verification_token_minutes: int = Field(default=24 * 60, ge=0)
    password_reset_token_minutes: int = Field(default=30, ge=0)

    @field_validator("base_currency")
    @classmethod
    def _validate_currency(cls, value: str) -> str:
        normalized = value.strip().upper()
        if not re.fullmatch(r"[A-Z0-9]{3,10}", normalized):
            raise ValueError("base_currency must be a 3-10 character uppercase code")
        return normalized

    @field_validator("rate_limit_buckets")
    @classmethod
    def _validate_rate_limit_buckets(cls, value: dict[str, int]) -> dict[str, int]:
        for bucket, limit in value.items():
            if not bucket.strip():
                raise ValueError("rate_limit_buckets keys must not be empty")
            if limit < 1:
                raise ValueError(f"rate_limit_buckets[{bucket!r}] must be at least 1")
        return value

    @field_validator("web_base_url")
    @classmethod
    def _validate_web_base_url(cls, value: str) -> str:
        normalized = value.strip().rstrip("/")
        if not normalized.startswith(("http://", "https://")) or len(normalized) <= len("https://"):
            raise ValueError("web_base_url must start with http:// or https://")
        return normalized

    @model_validator(mode="after")
    def _reject_insecure_production_secret(self) -> Settings:
        if self.environment == "production" and self.jwt_secret == _DEFAULT_JWT_SECRET:
            raise ValueError("FIN_JWT_SECRET must be set in production")
        if self.environment == "production" and len(self.jwt_secret) < 32:
            raise ValueError("FIN_JWT_SECRET must be at least 32 characters in production")
        return self

    @model_validator(mode="after")
    def _validate_mail_configuration(self) -> Settings:
        if not self.mail_from.strip():
            raise ValueError("FIN_MAIL_FROM must not be empty")
        if self.mailer_backend == "smtp" and not (self.smtp_host and self.smtp_host.strip()):
            raise ValueError("FIN_SMTP_HOST must be set when FIN_MAILER_BACKEND=smtp")
        if (
            self.environment == "production"
            and self.email_verification_required
            and self.mailer_backend != "smtp"
        ):
            raise ValueError(
                "FIN_MAILER_BACKEND=smtp is required in production when "
                "FIN_EMAIL_VERIFICATION_REQUIRED is true"
            )
        return self

    @property
    def rate_limit_active(self) -> bool:
        """Rate limiting is off in tests unless explicitly enabled."""
        if self.rate_limit_enabled is not None:
            return self.rate_limit_enabled
        return self.environment != "test"

    def rate_limit_for(self, bucket: str) -> int:
        if bucket in self.rate_limit_buckets:
            return self.rate_limit_buckets[bucket]
        if bucket == "refresh":
            return self.rate_limit_refresh_requests
        return self.rate_limit_auth_requests


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
