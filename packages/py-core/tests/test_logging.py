import json
import logging

from py_core.logging import JsonFormatter, redact_secrets


def test_redacts_bearer_and_key_value() -> None:
    value = "Authorization: Bearer abc.def api_key=supersecret"
    redacted = redact_secrets(value)
    assert "abc.def" not in redacted
    assert "supersecret" not in redacted
    assert "[REDACTED]" in redacted


def test_json_formatter_emits_one_object() -> None:
    record = logging.LogRecord(
        name="test",
        level=logging.INFO,
        pathname=__file__,
        lineno=1,
        msg="token=secret",
        args=(),
        exc_info=None,
    )
    payload = json.loads(JsonFormatter().format(record))
    assert payload["level"] == "INFO"
    assert payload["message"] == "token=[REDACTED]"
