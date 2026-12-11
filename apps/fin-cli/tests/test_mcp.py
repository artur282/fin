from __future__ import annotations

import json
from datetime import date
from typing import Any

import httpx
import pytest
from py_core.keyring import MemorySecretStore
from py_core.mcp.registry import ToolError

from fin_cli.auth import AuthSession
from fin_cli.client import ApiClient
from fin_cli.context import CliContext
from fin_cli.errors import CliError
from fin_cli.mcp_server import build_registry, serve

TOOL_NAMES = [
    "add_transaction",
    "budget_status",
    "categorize_transaction",
    "forecast_cashflow",
    "list_accounts",
    "list_subscriptions",
    "query_transactions",
]


def _client(handler: httpx.MockTransport) -> ApiClient:
    store = MemorySecretStore({"access_token": "token", "access_expires_at": "9999999999"})
    return ApiClient("http://fin.test", AuthSession(store), transport=handler)


def _registry(handler: Any) -> Any:
    return build_registry(_client(httpx.MockTransport(handler)))


def _context() -> CliContext:
    client = _client(httpx.MockTransport(lambda request: httpx.Response(200, json=[])))
    return CliContext(
        api_url=client.base_url,
        json_output=False,
        no_ai=False,
        provider=None,
        model=None,
        auth=AuthSession(MemorySecretStore()),
        client=client,
    )


def test_specs_cover_the_seven_tools_with_schemas_and_examples() -> None:
    registry = build_registry(
        _client(httpx.MockTransport(lambda request: httpx.Response(200, json=[])))
    )
    specs = {spec["name"]: spec for spec in registry.specs()}
    assert sorted(specs) == TOOL_NAMES
    for spec in specs.values():
        assert spec["description"].strip()
        schema = spec["inputSchema"]
        assert schema["type"] == "object"
        assert isinstance(schema["properties"], dict)
        assert isinstance(schema["required"], list)
        assert schema["additionalProperties"] is False
        assert spec["examples"]
        for example in spec["examples"]:
            assert isinstance(example, dict)
            assert set(example) <= set(schema["properties"])
            assert set(schema["required"]) <= set(example)


def test_list_accounts_reads_live_balances() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.url.path == "/v1/accounts/balances"
        return httpx.Response(200, json=[{"id": "a1", "balance_minor": 1250}])

    registry = _registry(handler)
    assert registry.call("list_accounts") == {"accounts": [{"id": "a1", "balance_minor": 1250}]}


def test_query_transactions_forwards_every_provided_filter() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.url.path == "/v1/transactions"
        seen.update(dict(request.url.params))
        return httpx.Response(200, json={"items": [{"id": "t1"}], "next_cursor": "next"})

    registry = _registry(handler)
    result = registry.call(
        "query_transactions",
        {
            "account_id": "a1",
            "from": "2025-01-01",
            "to": "2025-01-31",
            "q": "coffee",
            "limit": 50,
            "cursor": "c1",
        },
    )
    assert seen == {
        "account_id": "a1",
        "from": "2025-01-01",
        "to": "2025-01-31",
        "q": "coffee",
        "limit": "50",
        "cursor": "c1",
    }
    assert result == {"items": [{"id": "t1"}], "next_cursor": "next"}


def test_query_transactions_sends_only_the_provided_filters() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen.update(dict(request.url.params))
        return httpx.Response(200, json={"items": [], "next_cursor": None})

    registry = _registry(handler)
    registry.call("query_transactions", {"limit": 10})
    assert seen == {"limit": "10"}


def test_list_subscriptions_forwards_filters() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.url.path == "/v1/subscriptions"
        seen.update(dict(request.url.params))
        return httpx.Response(200, json=[{"id": "s1"}])

    registry = _registry(handler)
    result = registry.call("list_subscriptions", {"status": "confirmed", "renewing_days": 30})
    assert seen == {"status": "confirmed", "renewing_days": "30"}
    assert result == {"subscriptions": [{"id": "s1"}]}


def test_budget_status_defaults_to_the_current_month() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.url.path == "/v1/budgets/status"
        seen.update(dict(request.url.params))
        return httpx.Response(200, json=[{"id": "b1"}])

    registry = _registry(handler)
    result = registry.call("budget_status")
    assert seen == {"month": date.today().strftime("%Y-%m")}
    assert result == {"budgets": [{"id": "b1"}]}


def test_budget_status_forwards_month_and_period() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen.update(dict(request.url.params))
        return httpx.Response(200, json=[])

    registry = _registry(handler)
    registry.call("budget_status", {"month": "2025-03", "period": "quarter"})
    assert seen == {"month": "2025-03", "period": "quarter"}


def test_forecast_cashflow_defaults_to_six_months() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.url.path == "/v1/forecast"
        seen.update(dict(request.url.params))
        return httpx.Response(200, json={"months": []})

    registry = _registry(handler)
    assert registry.call("forecast_cashflow") == {"months": []}
    assert seen == {"months": "6"}


def test_forecast_cashflow_forwards_months_and_currency() -> None:
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen.update(dict(request.url.params))
        return httpx.Response(200, json={"months": []})

    registry = _registry(handler)
    registry.call("forecast_cashflow", {"months": 9, "currency": "USD"})
    assert seen == {"months": "9", "currency": "USD"}


def test_write_tools_are_refused_without_allow_write() -> None:
    registry = build_registry(
        _client(httpx.MockTransport(lambda request: httpx.Response(200, json={})))
    )
    with pytest.raises(ToolError) as caught:
        registry.call("categorize_transaction", {"transaction_id": "t1", "category_id": "c1"})
    assert caught.value.code == "write_not_allowed"
    with pytest.raises(ToolError) as caught:
        registry.call(
            "add_transaction",
            {"account_id": "a1", "date": "2025-01-15", "amount_minor": -500, "currency": "EUR"},
        )
    assert caught.value.code == "write_not_allowed"


def test_categorize_transaction_patches_and_wraps_the_result() -> None:
    bodies: list[Any] = []

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "PATCH"
        assert request.url.path == "/v1/transactions/t1"
        bodies.append(json.loads(request.content))
        return httpx.Response(200, json={"id": "t1", "category_id": "c1"})

    registry = _registry(handler)
    result = registry.call(
        "categorize_transaction",
        {"transaction_id": "t1", "category_id": "c1"},
        allow_write=True,
    )
    assert bodies == [{"category_id": "c1"}]
    assert result == {"transaction": {"id": "t1", "category_id": "c1"}}


def test_add_transaction_posts_the_exact_body_and_wraps_the_result() -> None:
    bodies: list[Any] = []

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "POST"
        assert request.url.path == "/v1/transactions"
        bodies.append(json.loads(request.content))
        return httpx.Response(201, json={"id": "t9"})

    registry = _registry(handler)
    arguments = {
        "account_id": "a1",
        "date": "2025-01-15",
        "amount_minor": -1299,
        "currency": "EUR",
        "counterparty": "Cafe",
        "description": "Flat white",
        "category_id": "c1",
    }
    result = registry.call("add_transaction", arguments, allow_write=True)
    assert bodies == [arguments]
    assert result == {"transaction": {"id": "t9"}}


def test_add_transaction_omits_absent_optionals() -> None:
    bodies: list[Any] = []

    def handler(request: httpx.Request) -> httpx.Response:
        bodies.append(json.loads(request.content))
        return httpx.Response(201, json={"id": "t9"})

    registry = _registry(handler)
    registry.call(
        "add_transaction",
        {"account_id": "a1", "date": "2025-01-15", "amount_minor": 500, "currency": "EUR"},
        allow_write=True,
    )
    assert bodies == [
        {"account_id": "a1", "date": "2025-01-15", "amount_minor": 500, "currency": "EUR"}
    ]


def test_api_error_becomes_a_tool_error_with_the_api_code() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            404,
            json={"error": {"code": "not_found", "message": "account not found"}},
        )

    registry = _registry(handler)
    with pytest.raises(ToolError) as caught:
        registry.call("list_accounts")
    assert (caught.value.code, caught.value.message) == ("not_found", "account not found")


def test_network_failure_becomes_a_tool_error() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("connection refused", request=request)

    registry = _registry(handler)
    with pytest.raises(ToolError) as caught:
        registry.call("list_accounts")
    assert caught.value.code == "network_error"
    assert "connection refused" in caught.value.message


def test_serve_declines_write_tools_when_confirmation_says_no(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    prompts: list[tuple[str, Any, Any]] = []
    served: list[tuple[bool, str]] = []

    def fake_confirm(message: str, **kwargs: Any) -> bool:
        prompts.append((message, kwargs.get("default"), kwargs.get("err")))
        return False

    monkeypatch.setattr("fin_cli.mcp_server.typer.confirm", fake_confirm)
    monkeypatch.setattr(
        "fin_cli.mcp_server.serve_stdio",
        lambda registry, **kwargs: served.append((kwargs["allow_write"], kwargs["server_name"])),
    )
    with pytest.raises(CliError) as caught:
        serve(_context(), allow_write=True, assume_yes=False)
    assert caught.value.exit_code == 2
    assert caught.value.message == "write tools were not enabled"
    assert prompts == [("MCP write tools can change your data. Continue?", False, True)]
    assert served == []


def test_serve_runs_stdio_with_write_tools_once_confirmed(monkeypatch: pytest.MonkeyPatch) -> None:
    served: list[tuple[bool, str]] = []
    monkeypatch.setattr("fin_cli.mcp_server.typer.confirm", lambda message, **kwargs: True)
    monkeypatch.setattr(
        "fin_cli.mcp_server.serve_stdio",
        lambda registry, **kwargs: served.append((kwargs["allow_write"], kwargs["server_name"])),
    )
    serve(_context(), allow_write=True, assume_yes=False)
    assert served == [(True, "fin")]


def test_serve_assume_yes_skips_the_confirmation(monkeypatch: pytest.MonkeyPatch) -> None:
    prompts: list[str] = []
    served: list[tuple[bool, str]] = []

    def fake_confirm(message: str, **kwargs: Any) -> bool:
        prompts.append(message)
        return False

    monkeypatch.setattr("fin_cli.mcp_server.typer.confirm", fake_confirm)
    monkeypatch.setattr(
        "fin_cli.mcp_server.serve_stdio",
        lambda registry, **kwargs: served.append((kwargs["allow_write"], kwargs["server_name"])),
    )
    serve(_context(), allow_write=True, assume_yes=True)
    assert prompts == []
    assert served == [(True, "fin")]


def test_serve_read_only_never_prompts(monkeypatch: pytest.MonkeyPatch) -> None:
    prompts: list[str] = []
    served: list[tuple[bool, str]] = []
    monkeypatch.setattr(
        "fin_cli.mcp_server.typer.confirm",
        lambda message, **kwargs: prompts.append(message),
    )
    monkeypatch.setattr(
        "fin_cli.mcp_server.serve_stdio",
        lambda registry, **kwargs: served.append((kwargs["allow_write"], kwargs["server_name"])),
    )
    serve(_context(), allow_write=False, assume_yes=False)
    assert prompts == []
    assert served == [(False, "fin")]
