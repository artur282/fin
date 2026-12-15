"""Shared refresh-cookie helpers for auth, password reset and deletion."""

from __future__ import annotations

from fastapi import Response

from fin_api.config import Settings

REFRESH_COOKIE = "fin_refresh"
REFRESH_COOKIE_PATH = "/v1/auth"


def set_refresh_cookie(response: Response, settings: Settings, token: str) -> None:
    """Web clients keep the refresh token in an httpOnly cookie; native clients use the body."""

    response.set_cookie(
        REFRESH_COOKIE,
        token,
        max_age=settings.refresh_token_days * 86_400,
        path=REFRESH_COOKIE_PATH,
        httponly=True,
        secure=settings.environment == "production",
        samesite="lax",
    )


def clear_refresh_cookie(response: Response) -> None:
    response.delete_cookie(REFRESH_COOKIE, path=REFRESH_COOKIE_PATH)
