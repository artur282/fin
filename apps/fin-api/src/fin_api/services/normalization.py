"""Deterministic counterparty normalization shared by rules, imports and insights."""

from __future__ import annotations

import re

_WHITESPACE = re.compile(r"\s+")
_PAYMENT_PREFIXES = (
    "mercado pago",
    "card payment",
    "transferencia",
    "merpago",
    "paypal",
    "purchase",
    "payment to",
    "transfer",
    "mastercard",
    "compra",
    "payment",
    "visa",
    "debit",
    "sepa",
    "pos",
    "dd",
)
_EDGE_PUNCTUATION = " -*.,;:_#"


def collapse_whitespace(value: str) -> str:
    return _WHITESPACE.sub(" ", value).strip()


def _strip_prefixes(value: str) -> str:
    current = value
    changed = True
    while changed:
        changed = False
        lowered = current.casefold()
        for prefix in _PAYMENT_PREFIXES:
            if not lowered.startswith(prefix):
                continue
            rest = current[len(prefix) :]
            if rest[:1] not in ("*", " ", "-", ":"):
                continue
            candidate = rest.lstrip(" *-:").strip()
            if not candidate or candidate.casefold() == lowered:
                continue
            current = candidate
            changed = True
            break
    return current.strip(_EDGE_PUNCTUATION)


def clean_counterparty(value: str | None) -> str | None:
    """Return a readable counterparty with payment noise removed, preserving case."""

    if value is None:
        return None
    cleaned = _strip_prefixes(collapse_whitespace(value))
    if not cleaned:
        return None
    if cleaned.isupper():
        cleaned = cleaned.title()
    return cleaned[:160]


def normalize_counterparty(value: str | None) -> str:
    """Return the match key used by learned rules and duplicate detection."""

    if value is None:
        return ""
    cleaned = _strip_prefixes(collapse_whitespace(value)).casefold()
    return _WHITESPACE.sub(" ", cleaned).strip()
