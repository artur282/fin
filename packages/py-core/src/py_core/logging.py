"""Structured JSON logging with secret redaction."""

from __future__ import annotations

import json
import logging
import re
from typing import Any

from py_core.ids import utc_now_iso

_SECRET_PATTERN = re.compile(
    r"(?i)\b(authorization|api[_-]?key|x-api-key|token|secret|password)(\s*[:=]\s*)([^\s,;\"'}]+)"
)
_BEARER_PATTERN = re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+")


def redact_secrets(value: str) -> str:
    """Redact common secret shapes before a string reaches a log sink."""

    redacted = _BEARER_PATTERN.sub("Bearer [REDACTED]", value)
    return _SECRET_PATTERN.sub(r"\1\2[REDACTED]", redacted)


class JsonFormatter(logging.Formatter):
    """One JSON object per line, with stable fields."""

    def format(self, record: logging.LogRecord) -> str:
        payload: dict[str, Any] = {
            "ts": utc_now_iso(),
            "level": record.levelname,
            "logger": record.name,
            "message": redact_secrets(record.getMessage()),
        }
        if record.exc_info:
            payload["exception"] = redact_secrets(self.formatException(record.exc_info))
        return json.dumps(payload, ensure_ascii=False, separators=(",", ":"))


def configure_logging(level: str = "INFO", *, json_output: bool = True) -> None:
    """Install a single stdout handler. Safe to call more than once."""

    handler = logging.StreamHandler()
    if json_output:
        handler.setFormatter(JsonFormatter())
    else:
        handler.setFormatter(logging.Formatter("%(levelname)s %(name)s: %(message)s"))
    root = logging.getLogger()
    root.handlers.clear()
    root.addHandler(handler)
    root.setLevel(level.upper())
