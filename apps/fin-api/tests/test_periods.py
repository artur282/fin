"""Calendar helpers: the shared UTC date used for server-side defaults."""

from __future__ import annotations

from datetime import UTC, date, datetime

from fin_api.services import periods


def test_utc_today_uses_utc_clock(monkeypatch) -> None:
    fixed = datetime(2026, 12, 31, 23, 30, tzinfo=UTC)

    class _FakeDateTime:
        @staticmethod
        def now(tz=None):
            assert tz is UTC
            return fixed

    monkeypatch.setattr(periods, "datetime", _FakeDateTime)

    assert periods.utc_today() == date(2026, 12, 31)
