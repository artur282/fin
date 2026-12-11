import pytest

from py_core.errors import AppError, ErrorCode
from py_core.keyring import ChainSecretStore, EnvSecretStore, MemorySecretStore


def test_memory_store() -> None:
    store = MemorySecretStore({"openai": "secret"})
    assert store.get("openai") == "secret"
    store.set("openai", "new")
    assert store.get("openai") == "new"
    store.delete("openai")
    assert store.get("openai") is None


def test_env_store_reads_and_refuses_writes(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("PROVIDER_KEY", "value")
    store = EnvSecretStore()
    assert store.get("PROVIDER_KEY") == "value"
    with pytest.raises(AppError) as info:
        store.set("PROVIDER_KEY", "other")
    assert info.value.code == ErrorCode.INVALID_INPUT


def test_chain_falls_through_to_env(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("PROVIDER_KEY", "env-value")
    store = ChainSecretStore(MemorySecretStore(), EnvSecretStore())
    assert store.get("PROVIDER_KEY") == "env-value"


def test_chain_writes_to_first_store() -> None:
    first = MemorySecretStore()
    second = MemorySecretStore()
    store = ChainSecretStore(first, second)
    store.set("key", "value")
    assert first.get("key") == "value"
    assert second.get("key") is None
