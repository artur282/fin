"""In-memory sliding-window rate limiting for auth routes.

This limiter is intentionally process-local: with multiple Uvicorn workers or
API replicas each process keeps its own counters, so distributed deployments
need a shared store (for example Redis or a reverse-proxy limiter). The client
key is the ASGI peer address from request.client. X-Forwarded-For is not
trusted unless an explicit trusted-proxy layer rewrites the peer address.
"""

from __future__ import annotations

import threading
import time
from collections import deque
from collections.abc import Awaitable, Callable

from fastapi import Request
from py_core.errors import AppError, ErrorCode

from fin_api.config import Settings


class RateLimiter:
    """Thread-safe in-memory fixed window log with stale-key pruning."""

    def __init__(self, *, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._entries: dict[tuple[str, str], deque[float]] = {}
        self._lock = threading.Lock()
        self._last_prune = clock()

    def check(self, bucket: str, client_key: str, *, limit: int, window_seconds: int) -> None:
        if limit <= 0:
            return
        now = self._clock()
        cutoff = now - window_seconds
        key = (bucket, client_key)
        with self._lock:
            timestamps = self._entries.get(key)
            if timestamps is None:
                timestamps = deque()
                self._entries[key] = timestamps
            while timestamps and timestamps[0] <= cutoff:
                timestamps.popleft()
            if len(timestamps) >= limit:
                raise AppError(ErrorCode.RATE_LIMITED, "rate limit exceeded")
            timestamps.append(now)
            if now - self._last_prune >= window_seconds or len(self._entries) > 4096:
                self._prune_locked(now, window_seconds)
                self._last_prune = now

    def _prune_locked(self, now: float, window_seconds: int) -> None:
        cutoff = now - window_seconds
        stale = [
            key
            for key, timestamps in self._entries.items()
            if not timestamps or timestamps[-1] <= cutoff
        ]
        for key in stale:
            del self._entries[key]

    @property
    def active_key_count(self) -> int:
        with self._lock:
            return len(self._entries)


def client_key_of(request: Request) -> str:
    client = request.client
    if client is None or not client.host:
        return "unknown"
    return client.host


def rate_limit(bucket: str) -> Callable[..., Awaitable[None]]:
    async def dependency(request: Request) -> None:
        settings: Settings = request.app.state.settings
        if not settings.rate_limit_active:
            return
        limiter: RateLimiter = request.app.state.rate_limiter
        limiter.check(
            bucket=bucket,
            client_key=client_key_of(request),
            limit=settings.rate_limit_for(bucket),
            window_seconds=settings.rate_limit_window_seconds,
        )

    return dependency
