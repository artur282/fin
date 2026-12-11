"""Synchronous Fin API client with transparent refresh-token rotation."""

from __future__ import annotations

from typing import Any, cast

import httpx

from fin_cli.auth import AuthSession
from fin_cli.config import DEVICE_NAME, DEVICE_PLATFORM
from fin_cli.errors import exit_code_for_status


class ApiError(Exception):
    """A typed API failure with the envelope fields and a CLI exit code."""

    def __init__(
        self,
        status: int,
        code: str,
        message: str,
        *,
        details: dict[str, Any] | None = None,
        request_id: str | None = None,
    ) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message
        self.details = details or {}
        self.request_id = request_id

    @property
    def exit_code(self) -> int:
        return exit_code_for_status(self.status)


class ApiClient:
    """One place for auth, refresh rotation and error decoding.

    The transport is injectable so tests never touch the network.
    """

    def __init__(
        self,
        base_url: str,
        auth: AuthSession,
        *,
        transport: httpx.BaseTransport | None = None,
        timeout: float = 30.0,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self._auth = auth
        self._http = httpx.Client(
            base_url=self.base_url,
            timeout=timeout,
            transport=transport,
        )

    def close(self) -> None:
        self._http.close()

    def login(
        self,
        *,
        email: str,
        password: str,
        device_name: str = DEVICE_NAME,
        platform: str = DEVICE_PLATFORM,
    ) -> dict[str, Any]:
        response = self._http.post(
            "/v1/auth/login",
            json={
                "email": email,
                "password": password,
                "device_name": device_name,
                "platform": platform,
            },
        )
        data = self._decode(response)
        tokens = data["tokens"]
        self._auth.store_login(
            api_url=self.base_url,
            email=data["user"]["email"],
            access_token=tokens["access_token"],
            refresh_token=tokens["refresh_token"],
            expires_in=int(tokens["expires_in"]),
        )
        return cast(dict[str, Any], data)

    def logout(self) -> None:
        try:
            if self._auth.has_session():
                self.request("POST", "/v1/auth/logout")
        finally:
            self._auth.clear()

    def refresh(self) -> str:
        refresh_token = self._auth.refresh_token()
        if not refresh_token:
            raise ApiError(401, "not_authenticated", "run 'fin login' first")
        response = self._http.post("/v1/auth/refresh", json={"refresh_token": refresh_token})
        data = self._decode(response)
        tokens = data["tokens"]
        self._auth.update_tokens(
            access_token=tokens["access_token"],
            refresh_token=tokens["refresh_token"],
            expires_in=int(tokens["expires_in"]),
        )
        self._auth.set_email(data["user"]["email"])
        return str(tokens["access_token"])

    def request(
        self,
        method: str,
        path: str,
        *,
        json: Any = None,
        params: dict[str, Any] | None = None,
        headers: dict[str, str] | None = None,
        authenticated: bool = True,
    ) -> Any:
        response = self._send(
            method,
            path,
            json=json,
            params=params,
            headers=headers,
            authenticated=authenticated,
        )
        if response.status_code == 401 and authenticated:
            self.refresh()
            response = self._send(
                method,
                path,
                json=json,
                params=params,
                headers=headers,
                authenticated=True,
            )
        return self._decode(response)

    def _send(
        self,
        method: str,
        path: str,
        *,
        json: Any,
        params: dict[str, Any] | None,
        headers: dict[str, str] | None,
        authenticated: bool,
    ) -> httpx.Response:
        request_headers = dict(headers or {})
        if authenticated:
            token = self._auth.access_token()
            if token is None:
                token = self.refresh()
            request_headers["Authorization"] = f"Bearer {token}"
        return self._http.request(
            method,
            path,
            json=json,
            params=params,
            headers=request_headers,
        )

    def _decode(self, response: httpx.Response) -> Any:
        if response.status_code >= 400:
            payload: dict[str, Any] = {}
            try:
                parsed = response.json()
            except ValueError:
                parsed = {}
            if isinstance(parsed, dict):
                payload = parsed
            error = payload.get("error")
            if isinstance(error, dict):
                raise ApiError(
                    response.status_code,
                    str(error.get("code", "http_error")),
                    str(error.get("message", f"HTTP {response.status_code}")),
                    details=error.get("details") if isinstance(error.get("details"), dict) else {},
                    request_id=error.get("request_id"),
                )
            raise ApiError(
                response.status_code,
                "http_error",
                f"HTTP {response.status_code} from {response.request.url}",
            )
        if response.status_code == 204 or not response.content:
            return None
        return response.json()


__all__ = ["ApiClient", "ApiError"]
