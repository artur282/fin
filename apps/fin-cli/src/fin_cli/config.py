"""Static CLI configuration. Secrets live in the keyring, never here."""

from __future__ import annotations

DEFAULT_API_URL = "http://127.0.0.1:8000"
KEYRING_SERVICE = "fin-cli"
ENV_PREFIX = "FIN_CLI_"
DEVICE_NAME = "Fin CLI"
DEVICE_PLATFORM = "cli"

KEY_API_URL = "api_url"
KEY_EMAIL = "email"
KEY_ACCESS_TOKEN = "access_token"
KEY_ACCESS_EXPIRES_AT = "access_expires_at"
KEY_REFRESH_TOKEN = "refresh_token"

ACCESS_SKEW_SECONDS = 30
