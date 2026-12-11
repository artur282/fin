import pytest

from py_core.errors import AppError, ErrorCode


def test_error_envelope_and_status() -> None:
    error = AppError(ErrorCode.INVALID_INPUT, "bad input", details={"field": "amount"})
    assert error.http_status == 400
    assert error.exit_code == 2
    assert error.to_dict() == {
        "error": {
            "code": "invalid_input",
            "message": "bad input",
            "details": {"field": "amount"},
            "request_id": None,
        }
    }


def test_ai_error_exit_code() -> None:
    error = AppError(ErrorCode.AI_UNAVAILABLE, "no provider")
    assert error.http_status == 503
    assert error.exit_code == 3


def test_invalid_error_code_is_rejected() -> None:
    with pytest.raises(ValueError):
        AppError("not_a_code", "x")  # type: ignore[arg-type]
