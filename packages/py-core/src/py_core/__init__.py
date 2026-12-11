"""Shared platform core for the Portfolio 2027 applications."""

from py_core.config import AppConfig, ProviderConfig, ProviderType, builtin_providers
from py_core.errors import AppError, ErrorCode, ErrorEnvelope
from py_core.ids import utc_now_iso, uuid7
from py_core.money import Money

__version__ = "0.1.0"

__all__ = [
    "AppConfig",
    "AppError",
    "ErrorCode",
    "ErrorEnvelope",
    "Money",
    "ProviderConfig",
    "ProviderType",
    "__version__",
    "builtin_providers",
    "utc_now_iso",
    "uuid7",
]
