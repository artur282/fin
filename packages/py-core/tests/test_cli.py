import json
from pathlib import Path

from typer.testing import CliRunner

from py_core.cli.main import app
from py_core.config import AppConfig, ProviderConfig

runner = CliRunner()


def test_version_json() -> None:
    result = runner.invoke(app, ["version", "--json"])
    assert result.exit_code == 0
    assert json.loads(result.stdout)["name"] == "py-core"


def test_models_lists_mock_and_builtins(tmp_path: Path) -> None:
    result = runner.invoke(app, ["models", "--config", str(tmp_path / "missing.json")])
    assert result.exit_code == 0
    assert "mock-1" in result.stdout
    assert "gpt-4.1-mini" in result.stdout


def test_models_json_filtered_by_provider(tmp_path: Path) -> None:
    result = runner.invoke(
        app,
        ["models", "--provider", "openai", "--json", "--config", str(tmp_path / "missing.json")],
    )
    assert result.exit_code == 0
    payload = json.loads(result.stdout)
    assert payload
    assert all(entry["provider"] == "openai" for entry in payload)


def test_chat_with_mock_provider(tmp_path: Path) -> None:
    result = runner.invoke(
        app,
        [
            "chat",
            "hola",
            "--provider",
            "mock",
            "--json",
            "--config",
            str(tmp_path / "missing.json"),
        ],
    )
    assert result.exit_code == 0
    payload = json.loads(result.stdout)
    assert payload["text"] == "mock: hola"
    assert payload["provider"] == "mock"


def test_chat_without_model_for_mock_defaults(tmp_path: Path) -> None:
    result = runner.invoke(
        app,
        ["chat", "hola", "--provider", "mock", "--config", str(tmp_path / "missing.json")],
    )
    assert result.exit_code == 0
    assert "mock: hola" in result.stdout


def test_providers_list_json(tmp_path: Path) -> None:
    result = runner.invoke(
        app, ["providers", "list", "--json", "--config", str(tmp_path / "missing.json")]
    )
    assert result.exit_code == 0
    payload = json.loads(result.stdout)
    ids = {entry["id"] for entry in payload}
    assert {"mock", "openai", "ollama"} <= ids


def test_provider_test_missing_key_exits_three(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.delenv("CUSTOM_KEY", raising=False)
    config_path = tmp_path / "config.json"
    AppConfig(
        providers={
            "custom": ProviderConfig(
                id="custom",
                base_url="http://127.0.0.1:9999/v1",
                api_key_env="CUSTOM_KEY",
                models=["m"],
            )
        }
    ).save(config_path)
    result = runner.invoke(
        app, ["providers", "test", "custom", "--json", "--config", str(config_path)]
    )
    assert result.exit_code == 3
    payload = json.loads(result.stdout)
    assert payload["ok"] is False
    assert "CUSTOM_KEY" in payload["message"]


def test_config_shows_defaults(tmp_path: Path) -> None:
    result = runner.invoke(app, ["config", "--json", "--config", str(tmp_path / "missing.json")])
    assert result.exit_code == 0
    payload = json.loads(result.stdout)
    assert payload["default_provider"] == "mock"
    assert payload["exists"] is False
