import pytest
from py_core.keyring import MemorySecretStore

from fin_cli.auth import AuthSession


def test_login_state_expiry_and_clear() -> None:
    now = [1000.0]
    store = MemorySecretStore()
    session = AuthSession(store, clock=lambda: now[0])
    assert session.has_session() is False
    assert session.access_token() is None

    session.store_login(
        api_url="http://fin.test",
        email="demo@example.com",
        access_token="access-1",
        refresh_token="refresh-1",
        expires_in=60,
    )
    assert session.configured_api_url() == "http://fin.test"
    assert session.email() == "demo@example.com"
    assert session.has_session() is True
    assert session.access_token() == "access-1"

    now[0] += 31
    assert session.access_token() is None  # inside the 30-second skew
    now[0] = 1000.0
    assert session.access_token() == "access-1"

    session.update_tokens(access_token="access-2", refresh_token="refresh-2", expires_in=60)
    assert session.refresh_token() == "refresh-2"

    session.clear()
    assert session.has_session() is False
    assert session.email() is None
    assert session.access_token() is None


def test_invalid_expiry_is_treated_as_expired() -> None:
    store = MemorySecretStore(
        {
            "access_token": "access",
            "access_expires_at": "not-a-number",
            "refresh_token": "refresh",
        }
    )
    session = AuthSession(store)
    assert session.access_token() is None
    assert session.has_session() is True


@pytest.mark.parametrize("expiry", ["", "0"])
def test_missing_expiry_is_expired(expiry: str) -> None:
    store = MemorySecretStore({"access_token": "access", "access_expires_at": expiry})
    assert AuthSession(store).access_token() is None
