"""Identifier and timestamp helpers shared by every service."""

from __future__ import annotations

import secrets
import time
from datetime import UTC, datetime
from uuid import UUID


def uuid7(timestamp_ms: int | None = None) -> UUID:
    """Return a UUIDv7: 48-bit Unix milliseconds, version, variant and 74 random bits."""

    ms = timestamp_ms if timestamp_ms is not None else int(time.time() * 1000)
    if ms < 0 or ms >= 1 << 48:
        raise ValueError("timestamp_ms must fit in 48 bits")
    rand_a = secrets.randbits(12)
    rand_b = secrets.randbits(62)
    value = (ms << 80) | (0x7 << 76) | (rand_a << 64) | (0b10 << 62) | rand_b
    return UUID(int=value)


def utc_now_iso() -> str:
    """Return the current UTC time as ISO-8601 with millisecond precision and a Z suffix."""

    return datetime.now(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z")
