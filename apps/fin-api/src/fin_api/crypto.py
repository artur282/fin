"""AES-256-GCM encryption for per-user AI provider keys.

The master key comes from FIN_MASTER_KEY (base64, 32 bytes) and never leaves
the process. Stored blobs are nonce || ciphertext || tag; the AAD binds a secret
to its user and provider so a copied blob cannot be replayed on another row.
"""

from __future__ import annotations

import base64
import os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from py_core.errors import AppError, ErrorCode

from fin_api.config import Settings

_NONCE_BYTES = 12


def decode_master_key(raw: str | None, *, env_name: str = "FIN_MASTER_KEY") -> bytes:
    """Decode one base64 32-byte master key, naming the env var without echoing it."""

    if not raw:
        raise AppError(ErrorCode.INTERNAL_ERROR, f"{env_name} is not set")
    try:
        key = base64.b64decode(raw, validate=True)
    except Exception as exc:
        raise AppError(
            ErrorCode.INTERNAL_ERROR,
            f"{env_name} must be base64-encoded 32 bytes",
        ) from exc
    if len(key) != 32:
        raise AppError(
            ErrorCode.INTERNAL_ERROR,
            f"{env_name} must be base64-encoded 32 bytes",
        )
    return key


def master_key_bytes(settings: Settings) -> bytes | None:
    """Decode FIN_MASTER_KEY, or return None when AI storage is disabled."""

    raw = settings.master_key
    if not raw:
        return None
    return decode_master_key(raw)


def encrypt_secret(key: bytes, plaintext: str, aad: str) -> bytes:
    nonce = os.urandom(_NONCE_BYTES)
    ciphertext = AESGCM(key).encrypt(nonce, plaintext.encode("utf-8"), aad.encode("utf-8"))
    return nonce + ciphertext


def decrypt_secret(key: bytes, blob: bytes, aad: str) -> str:
    if len(blob) <= _NONCE_BYTES:
        raise AppError(ErrorCode.INTERNAL_ERROR, "stored provider key is invalid")
    try:
        plaintext = AESGCM(key).decrypt(
            blob[:_NONCE_BYTES], blob[_NONCE_BYTES:], aad.encode("utf-8")
        )
    except Exception as exc:
        raise AppError(
            ErrorCode.INTERNAL_ERROR,
            "stored provider key cannot be decrypted",
        ) from exc
    return plaintext.decode("utf-8")
