"""Configuration model and the built-in provider catalog."""

from __future__ import annotations

import json
import os
from enum import StrEnum
from pathlib import Path
from typing import Any

from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator

from py_core.errors import AppError, ErrorCode
from py_core.pricing import ModelPricing, resolve_model_pricing


class ProviderType(StrEnum):
    OPENAI_COMPATIBLE = "openai-compatible"
    ANTHROPIC = "anthropic"
    GEMINI = "gemini"


class ProviderConfig(BaseModel):
    """One provider entry. It never contains the secret itself, only the env name."""

    model_config = ConfigDict(extra="forbid")

    id: str = Field(pattern=r"^[a-z0-9][a-z0-9_-]*$")
    type: ProviderType = ProviderType.OPENAI_COMPATIBLE
    base_url: str
    api_key_env: str | None = None
    models: list[str] = Field(default_factory=list)
    capabilities: list[str] = Field(default_factory=lambda: ["chat"])
    timeout_ms: int = Field(default=60_000, gt=0)
    max_retries: int = Field(default=2, ge=0, le=10)
    default_model: str | None = None
    pricing: dict[str, ModelPricing] = Field(default_factory=dict)
    default_pricing: ModelPricing = Field(default_factory=ModelPricing)
    # Extra request headers a provider needs on every call (for example OpenCode's
    # x-opencode-session routing header).
    extra_headers: dict[str, str] = Field(default_factory=dict)

    @field_validator("base_url")
    @classmethod
    def _normalize_base_url(cls, value: str) -> str:
        normalized = value.strip().rstrip("/")
        if not normalized.startswith(("http://", "https://")):
            raise ValueError("base_url must start with http:// or https://")
        return normalized

    @field_validator("models")
    @classmethod
    def _dedupe_models(cls, value: list[str]) -> list[str]:
        return list(dict.fromkeys(model for model in value if model))


class AppConfig(BaseModel):
    """User configuration. Built-in providers are merged at registry time, not saved here."""

    model_config = ConfigDict(extra="forbid")

    providers: dict[str, ProviderConfig] = Field(default_factory=dict)
    default_provider: str = "mock"
    default_model: str = "mock-1"
    data_dir: str | None = None

    @classmethod
    def default_path(cls) -> Path:
        env_path = os.environ.get("PY_CORE_CONFIG")
        if env_path:
            return Path(env_path).expanduser()
        xdg = os.environ.get("XDG_CONFIG_HOME")
        root = Path(xdg).expanduser() if xdg else Path.home() / ".config"
        return root / "py-core" / "config.json"

    @classmethod
    def load(cls, path: Path | str | None = None) -> AppConfig:
        config_path = Path(path).expanduser() if path is not None else cls.default_path()
        if not config_path.exists():
            return cls()
        try:
            raw: Any = json.loads(config_path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                f"invalid JSON configuration: {conf_path_safe(config_path)}",
                details={"line": exc.lineno, "column": exc.colno},
            ) from exc
        try:
            return cls.model_validate(raw)
        except ValidationError as exc:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                f"invalid configuration: {conf_path_safe(config_path)}",
                details={"errors": exc.errors(include_url=False)},
            ) from exc

    def save(self, path: Path | str | None = None) -> Path:
        config_path = Path(path).expanduser() if path is not None else self.default_path()
        config_path.parent.mkdir(parents=True, exist_ok=True)
        temporary = config_path.with_name(config_path.name + ".tmp")
        temporary.write_text(
            json.dumps(self.model_dump(mode="json"), indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        temporary.replace(config_path)
        return config_path

    def merged_providers(self) -> dict[str, ProviderConfig]:
        providers = builtin_providers()
        providers.update(self.providers)
        return providers

    def provider(self, provider_id: str) -> ProviderConfig:
        providers = self.merged_providers()
        try:
            return providers[provider_id]
        except KeyError as exc:
            raise AppError(
                ErrorCode.UNSUPPORTED_PROVIDER,
                f"unknown provider: {provider_id}",
                details={"provider": provider_id, "available": sorted(providers)},
            ) from exc

    def effective_provider(self, provider_id: str | None = None) -> str:
        return provider_id or self.default_provider

    def effective_model(self, provider_id: str, model: str | None = None) -> str:
        if model:
            return model
        provider = self.provider(provider_id)
        return provider.default_model or self.default_model

    def pricing_for(self, provider_id: str, model: str) -> ModelPricing:
        return resolve_model_pricing(provider_id, model, providers=self.merged_providers())


def conf_path_safe(path: Path) -> str:
    """Never echo the user's full home path in a configuration error."""

    return str(path).replace(str(Path.home()), "~")


def builtin_providers() -> dict[str, ProviderConfig]:
    """A useful catalog without secrets. Every entry can be overridden by user config."""

    def price(input_micros: int, output_micros: int) -> ModelPricing:
        return ModelPricing(
            input_micros_per_million=input_micros,
            output_micros_per_million=output_micros,
        )

    entries = [
        ProviderConfig(
            id="mock",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="http://mock.invalid",
            api_key_env=None,
            models=["mock-1"],
            capabilities=["chat", "vision"],
            default_model="mock-1",
            pricing={"mock-1": price(0, 0)},
        ),
        ProviderConfig(
            id="openai",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://api.openai.com/v1",
            api_key_env="OPENAI_API_KEY",
            models=["gpt-4.1-mini", "gpt-4.1"],
            capabilities=["chat", "vision", "embeddings"],
            default_model="gpt-4.1-mini",
            pricing={
                "gpt-4.1-mini": price(400_000, 1_600_000),
                "gpt-4.1": price(2_000_000, 8_000_000),
            },
        ),
        ProviderConfig(
            id="anthropic",
            type=ProviderType.ANTHROPIC,
            base_url="https://api.anthropic.com",
            api_key_env="ANTHROPIC_API_KEY",
            models=["claude-sonnet-4-5", "claude-haiku-4-5"],
            capabilities=["chat", "vision"],
            default_model="claude-sonnet-4-5",
            pricing={
                "claude-sonnet-4-5": price(3_000_000, 15_000_000),
                "claude-haiku-4-5": price(1_000_000, 5_000_000),
            },
        ),
        ProviderConfig(
            id="gemini",
            type=ProviderType.GEMINI,
            base_url="https://generativelanguage.googleapis.com",
            api_key_env="GEMINI_API_KEY",
            models=["gemini-2.5-pro", "gemini-2.5-flash"],
            capabilities=["chat", "vision"],
            default_model="gemini-2.5-flash",
            pricing={
                "gemini-2.5-pro": price(1_250_000, 10_000_000),
                "gemini-2.5-flash": price(300_000, 2_500_000),
            },
        ),
        ProviderConfig(
            id="openrouter",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://openrouter.ai/api/v1",
            api_key_env="OPENROUTER_API_KEY",
            models=["openai/gpt-4.1-mini", "anthropic/claude-sonnet-4-5"],
            capabilities=["chat", "vision"],
            default_model="openai/gpt-4.1-mini",
            pricing={
                "openai/gpt-4.1-mini": price(400_000, 1_600_000),
                "anthropic/claude-sonnet-4-5": price(3_000_000, 15_000_000),
            },
        ),
        ProviderConfig(
            id="groq",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://api.groq.com/openai/v1",
            api_key_env="GROQ_API_KEY",
            models=["llama-3.3-70b-versatile"],
            default_model="llama-3.3-70b-versatile",
            pricing={"llama-3.3-70b-versatile": price(590_000, 790_000)},
        ),
        ProviderConfig(
            id="deepseek",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://api.deepseek.com/v1",
            api_key_env="DEEPSEEK_API_KEY",
            models=["deepseek-chat", "deepseek-reasoner"],
            default_model="deepseek-chat",
            pricing={
                "deepseek-chat": price(270_000, 1_100_000),
                "deepseek-reasoner": price(550_000, 2_190_000),
            },
        ),
        ProviderConfig(
            id="mistral",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://api.mistral.ai/v1",
            api_key_env="MISTRAL_API_KEY",
            models=["mistral-large-latest", "mistral-small-latest"],
            default_model="mistral-small-latest",
            pricing={
                "mistral-large-latest": price(2_000_000, 6_000_000),
                "mistral-small-latest": price(100_000, 300_000),
            },
        ),
        ProviderConfig(
            id="together",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://api.together.xyz/v1",
            api_key_env="TOGETHER_API_KEY",
            models=["meta-llama/Llama-3.3-70B-Instruct-Turbo"],
            default_model="meta-llama/Llama-3.3-70B-Instruct-Turbo",
            pricing={
                "meta-llama/Llama-3.3-70B-Instruct-Turbo": price(880_000, 880_000),
            },
        ),
        ProviderConfig(
            id="opencode",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="https://opencode.ai/zen/go/v1",
            api_key_env="OPENCODE_API_KEY",
            models=["deepseek-v4.1-flash"],
            capabilities=["chat", "vision"],
            default_model="deepseek-v4.1-flash",
            pricing={"deepseek-v4.1-flash": price(120_000, 480_000)},
        ),
        ProviderConfig(
            id="ollama",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="http://127.0.0.1:11434/v1",
            api_key_env=None,
            models=["llama3.2", "qwen2.5"],
            default_model="llama3.2",
            pricing={
                "llama3.2": price(0, 0),
                "qwen2.5": price(0, 0),
            },
        ),
        ProviderConfig(
            id="lmstudio",
            type=ProviderType.OPENAI_COMPATIBLE,
            base_url="http://127.0.0.1:1234/v1",
            api_key_env=None,
            models=["local-model"],
            default_model="local-model",
            pricing={"local-model": price(0, 0)},
        ),
    ]
    return {entry.id: entry for entry in entries}
