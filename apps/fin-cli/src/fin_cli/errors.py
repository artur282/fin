"""CLI error types and the exit-code contract from the plan."""

from __future__ import annotations

import httpx

EXIT_OK = 0
EXIT_INVALID = 2
EXIT_AI_UNAVAILABLE = 3
EXIT_CONFLICT = 4
EXIT_NETWORK = 5


class CliError(Exception):
    """An error that ends the command with a stable exit code."""

    def __init__(self, message: str, *, exit_code: int = EXIT_INVALID) -> None:
        super().__init__(message)
        self.message = message
        self.exit_code = exit_code


def exit_code_for_status(status: int) -> int:
    if status == 409:
        return EXIT_CONFLICT
    if status in (400, 422):
        return EXIT_INVALID
    return EXIT_NETWORK


def network_error(exc: httpx.RequestError) -> CliError:
    return CliError(
        f"cannot reach the Fin API: {exc}",
        exit_code=EXIT_NETWORK,
    )
