"""Deterministic counterparty normalization shared by rules, imports and insights."""

from __future__ import annotations

import re

_WHITESPACE = re.compile(r"\s+")
_PAYMENT_PREFIXES = (
    "merpago*",
    "merpago ",
    "card payment*",
    "card payment ",
    "pos ",
    "compra ",
    "purchase ",
    "payment to ",
    "payment ",
    "visa ",
    "mastercard ",
    "debit ",
    "sepa ",
    "transfer ",
    "transferencia ",
    "paypal*",
    "paypal ",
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
        if "*" in current:
            head, tail = current.split("*", 1)
            if tail.strip() and " " not in head.strip() and len(head.strip()) <= 24:
                current = tail.strip()
                changed = True
                continue
        for prefix in _PAYMENT_PREFIXES:
            if lowered.startswith(prefix):
                current = current[len(prefix) :]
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
