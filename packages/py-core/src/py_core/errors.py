"""Typed application errors and the shared JSON error envelope."""

from __future__ import annotations

from enum import StrEnum
from typing import Any

from pydantic import BaseModel, Field


class ErrorCode(StrEnum):
    """Stable error codes shared by the API, CLI and MCP surfaces."""

    INVALID_INPUT = "invalid_input"
    UNAUTHORIZED = "unauthorized"
    FORBIDDEN = "forbidden"
    NOT_FOUND = "not_found"
    CONFLICT = "conflict"
    RATE_LIMITED = "rate_limited"
    AI_UNAVAILABLE = "ai_unavailable"
    AI_INVALID_RESPONSE = "ai_invalid_response"
    COST_CAP_EXCEEDED = "cost_cap_exceeded"
    MISSING_API_KEY = "missing_api_key"
    UNSUPPORTED_PROVIDER = "unsupported_provider"
    NETWORK_ERROR = "network_error"
    INTERNAL_ERROR = "internal_error"


_HTTP_STATUS: dict[ErrorCode, int] = {
    ErrorCode.INVALID_INPUT: 400,
    ErrorCode.UNAUTHORIZED: 401,
    ErrorCode.FORBIDDEN: 403,
    ErrorCode.NOT_FOUND: 404,
    ErrorCode.CONFLICT: 409,
    ErrorCode.RATE_LIMITED: 429,
    ErrorCode.AI_UNAVAILABLE: 503,
    ErrorCode.AI_INVALID_RESPONSE: 502,
    ErrorCode.COST_CAP_EXCEEDED: 429,
    ErrorCode.MISSING_API_KEY: 503,
    ErrorCode.UNSUPPORTED_PROVIDER: 400,
    ErrorCode.NETWORK_ERROR: 502,
    ErrorCode.INTERNAL_ERROR: 500,
}

_EXIT_CODE: dict[ErrorCode, int] = {
    ErrorCode.INVALID_INPUT: 2,
    ErrorCode.UNAUTHORIZED: 1,
    ErrorCode.FORBIDDEN: 1,
    ErrorCode.NOT_FOUND: 2,
    ErrorCode.CONFLICT: 4,
    ErrorCode.RATE_LIMITED: 5,
    ErrorCode.AI_UNAVAILABLE: 3,
    ErrorCode.AI_INVALID_RESPONSE: 3,
    ErrorCode.COST_CAP_EXCEEDED: 3,
    ErrorCode.MISSING_API_KEY: 3,
    ErrorCode.UNSUPPORTED_PROVIDER: 2,
    ErrorCode.NETWORK_ERROR: 5,
    ErrorCode.INTERNAL_ERROR: 1,
}


class ErrorDetail(BaseModel):
    code: str
    message: str
    details: dict[str, Any] = Field(default_factory=dict)
    request_id: str | None = None


class ErrorEnvelope(BaseModel):
    error: ErrorDetail


class AppError(Exception):
    """An expected failure with a machine-readable code and a safe message."""

    def __init__(
        self,
        code: ErrorCode,
        message: str,
        *,
        details: dict[str, Any] | None = None,
        request_id: str | None = None,
        http_status: int | None = None,
        exit_code: int | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code if isinstance(code, ErrorCode) else ErrorCode(code)
        self.message = message
        self.details = details or {}
        self.request_id = request_id
        self._http_status = http_status
        self._exit_code = exit_code

    @property
    def http_status(self) -> int:
        return self._http_status if self._http_status is not None else _HTTP_STATUS[self.code]

    @property
    def exit_code(self) -> int:
        return self._exit_code if self._exit_code is not None else _EXIT_CODE[self.code]

    def to_envelope(self) -> ErrorEnvelope:
        return ErrorEnvelope(
            error=ErrorDetail(
                code=self.code.value,
                message=self.message,
                details=self.details,
                request_id=self.request_id,
            )
        )

    def to_dict(self) -> dict[str, Any]:
        return self.to_envelope().model_dump()

    def __str__(self) -> str:
        return f"{self.code.value}: {self.message}"
