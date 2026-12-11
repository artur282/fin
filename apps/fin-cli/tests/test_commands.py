"""Tests for the Fin CLI commands: one mock transport, never the network."""

from __future__ import annotations

import base64
import json
from datetime import date
from typing import Any

import httpx
import pytest
import typer
from py_core.keyring import MemorySecretStore
from typer.testing import CliRunner

from fin_cli.auth import AuthSession
from fin_cli.client import ApiClient
from fin_cli.commands import register
from fin_cli.context import CliContext

API_URL = "http://fin.test"
RUNNER = CliRunner()


def _store() -> MemorySecretStore:
    return MemorySecretStore(
        {
            "access_token": "access-token",
            "access_expires_at": "9999999999",
            "refresh_token": "refresh-token",
            "email": "demo@example.com",
        }
    )


def _app(
    routes: dict[tuple[str, str], Any],
    calls: list[httpx.Request],
    store: MemorySecretStore | None = None,
) -> typer.Typer:
    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request)
        route = routes.get((request.method, request.url.path))
        if route is None:
            return httpx.Response(
                404,
                json={
                    "error": {
                        "code": "not_found",
                        "message": f"no route: {request.method} {request.url.path}",
                    }
                },
            )
        if isinstance(route, httpx.Response):
            return route
        if callable(route):
            return route(request)  # type: ignore[no-any-return]
        return httpx.Response(200, json=route)

    app = typer.Typer(add_completion=False)
    secret_store = store if store is not None else _store()

    @app.callback()
    def root(ctx: typer.Context, json_output: bool = typer.Option(False, "--json")) -> None:
        auth = AuthSession(secret_store)
        ctx.obj = CliContext(
            api_url=API_URL,
            json_output=json_output,
            no_ai=False,
            provider=None,
            model=None,
            auth=auth,
            client=ApiClient(API_URL, auth, transport=httpx.MockTransport(handler)),
        )

    register(app)
    return app


def _json_body(request: httpx.Request) -> Any:
    return json.loads(request.content)


AUTH_PAYLOAD = {
    "user": {"id": "u-1", "email": "demo@example.com", "base_currency": "EUR"},
    "tokens": {
        "access_token": "access-secret",
        "refresh_token": "refresh-secret",
        "token_type": "bearer",
        "expires_in": 900,
    },
}

BALANCES = [
    {"account_id": "acc-1", "name": "Main", "currency": "EUR", "balance_minor": 123456},
    {"account_id": "acc-2", "name": "Old", "currency": "EUR", "balance_minor": -98765},
]

BUDGET_ROW = {
    "budget_id": "b-1",
    "category_id": None,
    "category_name": None,
    "currency": "EUR",
    "period": "month",
    "window_start": "2026-12-01",
    "window_end": "2026-12-31",
    "amount_minor": 100000,
    "spent_minor": 85000,
    "remaining_minor": 15000,
    "percent": 85,
    "alert": "warning",
}

REPORT = {
    "month": "2026-12",
    "currency": "EUR",
    "income_minor": 300000,
    "expenses_minor": 100000,
    "net_minor": 200000,
    "top_categories": [{"category_id": None, "name": "Cafe", "amount_minor": 50000}],
    "top_counterparties": [{"counterparty": "Mercadona", "amount_minor": 40000}],
    "subscriptions": {"count": 2, "monthly_minor": 4599},
    "budget_variance": [BUDGET_ROW],
    "excluded_transactions": 1,
    "note": "Amounts are not converted; the FX rate is a note.",
}

FORECAST = {
    "currency": "EUR",
    "method": "average",
    "based_on_months": 3,
    "months": [
        {
            "month": "2027-01",
            "expected_income_minor": 300000,
            "expected_expenses_minor": 200000,
            "expected_net_minor": 100000,
            "lower_minor": 50000,
            "upper_minor": 150000,
            "renewals": [
                {
                    "subscription_id": "s-1",
                    "merchant": "Netflix",
                    "amount_minor": 1299,
                    "expected_date": "2027-01-15",
                }
            ],
        }
    ],
}

PREVIEW = {
    "import_id": "imp-1",
    "rows": [],
    "rows_ok": 2,
    "rows_error": 0,
    "duplicates": 1,
}

COMMIT = {
    "import_id": "imp-1",
    "created": 2,
    "skipped": 0,
    "errors": 0,
    "status": "committed",
}

BOOTSTRAP = {
    "accounts": [{"id": "acc-1"}],
    "categories": [{"id": "c-1"}, {"id": "c-2"}],
    "transactions": [{"id": "t-1"}, {"id": "t-2"}, {"id": "t-3"}],
    "subscriptions": [{"id": "s-1"}],
    "budgets": [{"id": "b-1"}],
    "goals": [{"id": "g-1"}],
    "last_seq": 42,
}


def _csv(tmp_path: Any) -> Any:
    path = tmp_path / "statement.csv"
    path.write_text("date,amount,counterparty\n2026-01-02,-12.50,Cafe\n", encoding="utf-8")
    return path


# --- login and logout ------------------------------------------------------


def test_login_json_hides_tokens() -> None:
    calls: list[httpx.Request] = []
    store = MemorySecretStore()
    app = _app({("POST", "/v1/auth/login"): AUTH_PAYLOAD}, calls, store)

    result = RUNNER.invoke(
        app,
        ["--json", "login", "--email", "demo@example.com", "--password", "pw"],
    )

    assert result.exit_code == 0, result.output
    payload = json.loads(result.output)
    assert payload["user"]["email"] == "demo@example.com"
    assert payload["api_url"] == API_URL
    assert "tokens" not in payload
    assert "access-secret" not in result.output
    assert "refresh-secret" not in result.output
    body = _json_body(calls[0])
    assert body["email"] == "demo@example.com"
    assert body["password"] == "pw"
    assert store.get("refresh_token") == "refresh-secret"


def test_login_prompts_for_missing_credentials() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/auth/login"): AUTH_PAYLOAD}, calls)

    result = RUNNER.invoke(app, ["login"], input="demo@example.com\npw-123\n")

    assert result.exit_code == 0, result.output
    assert "Logged in as demo@example.com" in result.output
    assert f"API: {API_URL}" in result.output
    assert "pw-123" not in result.output
    body = _json_body(calls[0])
    assert body["email"] == "demo@example.com"
    assert body["password"] == "pw-123"


def test_logout_clears_the_session() -> None:
    calls: list[httpx.Request] = []
    store = _store()
    app = _app({("POST", "/v1/auth/logout"): httpx.Response(204)}, calls, store)

    result = RUNNER.invoke(app, ["--json", "logout"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == {"ok": True}
    assert [(call.method, call.url.path) for call in calls] == [("POST", "/v1/auth/logout")]
    assert calls[0].headers.get("authorization") == "Bearer access-token"
    assert store.get("refresh_token") is None
    assert store.get("email") is None


def test_logout_prints_a_confirmation() -> None:
    app = _app({("POST", "/v1/auth/logout"): httpx.Response(204)}, [], _store())

    result = RUNNER.invoke(app, ["logout"])

    assert result.exit_code == 0, result.output
    assert "Logged out" in result.output


# --- accounts --------------------------------------------------------------


@pytest.mark.parametrize(
    ("args", "expected"),
    [([], "false"), (["--include-archived"], "true")],
)
def test_accounts_list_json(args: list[str], expected: str) -> None:
    calls: list[httpx.Request] = []
    app = _app({("GET", "/v1/accounts/balances"): BALANCES}, calls)

    result = RUNNER.invoke(app, ["--json", "accounts", "list", *args])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == BALANCES
    assert calls[0].url.params["include_archived"] == expected


def test_accounts_list_table() -> None:
    app = _app({("GET", "/v1/accounts/balances"): BALANCES}, [])

    result = RUNNER.invoke(app, ["accounts", "list"])

    assert result.exit_code == 0, result.output
    assert "Main" in result.output
    assert "1 234.56 EUR" in result.output
    assert "-987.65 EUR" in result.output


# --- transactions ----------------------------------------------------------


def test_transactions_list_sends_filters() -> None:
    calls: list[httpx.Request] = []
    page: dict[str, Any] = {"items": [], "next_cursor": None}
    app = _app({("GET", "/v1/transactions"): page}, calls)

    result = RUNNER.invoke(
        app,
        [
            "--json",
            "transactions",
            "list",
            "--account",
            "acc-1",
            "--from",
            "2026-01-01",
            "--to",
            "2026-03-31",
            "--q",
            "coffee",
            "--limit",
            "5",
            "--cursor",
            "cur-0",
        ],
    )

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == page
    assert dict(calls[0].url.params) == {
        "limit": "5",
        "account_id": "acc-1",
        "from": "2026-01-01",
        "to": "2026-03-31",
        "q": "coffee",
        "cursor": "cur-0",
    }


def test_transactions_list_shows_account_name_and_cursor() -> None:
    page = {
        "items": [
            {
                "id": "t-1",
                "account_id": "acc-1",
                "date": "2026-02-01",
                "amount_minor": -1250,
                "currency": "EUR",
                "counterparty": "Cafe Central",
                "description": None,
            }
        ],
        "next_cursor": "cur-1",
    }
    routes = {
        ("GET", "/v1/transactions"): page,
        ("GET", "/v1/accounts"): [{"id": "acc-1", "name": "Main"}],
    }
    app = _app(routes, [])

    result = RUNNER.invoke(app, ["transactions", "list"])

    assert result.exit_code == 0, result.output
    assert "Cafe Central" in result.output
    assert "Main" in result.output
    assert "-12.50" in result.output
    assert "next cursor: cur-1" in result.output


# --- subscriptions ---------------------------------------------------------


@pytest.mark.parametrize(("value", "days"), [("30d", "30"), ("45", "45")])
def test_subscriptions_renewing(value: str, days: str) -> None:
    subscription = {
        "id": "s-1",
        "merchant": "Netflix",
        "amount_minor": 1299,
        "currency": "EUR",
        "cadence": "monthly",
        "next_renewal": "2027-01-15",
        "status": "active",
        "confidence": 85,
    }
    calls: list[httpx.Request] = []
    app = _app({("GET", "/v1/subscriptions"): [subscription]}, calls)

    result = RUNNER.invoke(app, ["subscriptions", "--status", "active", "--renewing", value])

    assert result.exit_code == 0, result.output
    assert dict(calls[0].url.params) == {"status": "active", "renewing_days": days}
    assert "Netflix" in result.output
    assert "12.99 EUR" in result.output
    assert "85%" in result.output


def test_invalid_renewing_exits_2_without_calling_the_api() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["subscriptions", "--renewing", "month"])

    assert result.exit_code == 2
    assert calls == []
    assert "--renewing" in result.output


def test_invalid_renewing_json_prints_an_error_envelope() -> None:
    app = _app({}, [])

    result = RUNNER.invoke(app, ["--json", "subscriptions", "--renewing", "month"])

    assert result.exit_code == 2
    error = json.loads(result.output)["error"]
    assert error["exit_code"] == 2
    assert "--renewing" in error["message"]


# --- budgets ---------------------------------------------------------------


def test_budget_status_defaults_to_the_current_month() -> None:
    calls: list[httpx.Request] = []
    app = _app({("GET", "/v1/budgets/status"): [BUDGET_ROW]}, calls)

    result = RUNNER.invoke(app, ["budget", "status"])

    assert result.exit_code == 0, result.output
    assert calls[0].url.params["month"] == date.today().strftime("%Y-%m")
    assert "period" not in calls[0].url.params
    assert "All categories" in result.output
    assert "85%" in result.output


def test_budget_status_sends_period() -> None:
    calls: list[httpx.Request] = []
    app = _app({("GET", "/v1/budgets/status"): [BUDGET_ROW]}, calls)

    result = RUNNER.invoke(
        app, ["--json", "budget", "status", "--month", "2026-12", "--period", "quarter"]
    )

    assert result.exit_code == 0, result.output
    assert dict(calls[0].url.params) == {"month": "2026-12", "period": "quarter"}


def test_budget_status_rejects_unknown_period() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["budget", "status", "--period", "week"])

    assert result.exit_code == 2
    assert calls == []
    assert "--period" in result.output


# --- report and forecast ---------------------------------------------------


def test_report_renders_summary_and_json() -> None:
    html_calls: list[httpx.Request] = []
    human = RUNNER.invoke(
        _app({("GET", "/v1/reports/monthly"): REPORT}, html_calls),
        ["report", "--month", "2026-12", "--currency", "EUR"],
    )
    assert human.exit_code == 0, human.output
    assert dict(html_calls[0].url.params) == {"month": "2026-12", "currency": "EUR"}
    assert "Income" in human.output
    assert "3 000.00 EUR" in human.output
    assert "2 000.00 EUR" in human.output
    assert "Cafe" in human.output
    assert "Mercadona" in human.output
    assert "Subscriptions: 2 tracked, 45.99 EUR per month" in human.output
    assert "Budget variance" in human.output
    assert "Note: Amounts are not converted" in human.output

    json_calls: list[httpx.Request] = []
    machine = RUNNER.invoke(
        _app({("GET", "/v1/reports/monthly"): REPORT}, json_calls),
        ["--json", "report"],
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == REPORT
    assert dict(json_calls[0].url.params) == {}


def test_forecast_table_and_json() -> None:
    human_calls: list[httpx.Request] = []
    human = RUNNER.invoke(
        _app({("GET", "/v1/forecast"): FORECAST}, human_calls),
        ["forecast", "--months", "3", "--currency", "EUR"],
    )
    assert human.exit_code == 0, human.output
    assert dict(human_calls[0].url.params) == {"months": "3", "currency": "EUR"}
    assert "2027-01" in human.output
    assert "Netflix" in human.output
    assert "1 000.00 EUR" in human.output

    json_calls: list[httpx.Request] = []
    machine = RUNNER.invoke(
        _app({("GET", "/v1/forecast"): FORECAST}, json_calls), ["--json", "forecast"]
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == FORECAST
    assert dict(json_calls[0].url.params) == {"months": "6"}


# --- imports ---------------------------------------------------------------


def test_csv_import_previews_with_full_mapping(tmp_path: Any) -> None:
    path = _csv(tmp_path)
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/imports/preview"): PREVIEW}, calls)

    result = RUNNER.invoke(
        app,
        [
            "import",
            str(path),
            "--account",
            "acc-1",
            "--delimiter",
            ";",
            "--date-column",
            "booked",
            "--amount-column",
            "value",
            "--counterparty-column",
            "payee",
            "--date-format",
            "%d/%m/%Y",
        ],
    )

    assert result.exit_code == 0, result.output
    assert len(calls) == 1
    body = _json_body(calls[0])
    assert body["account_id"] == "acc-1"
    assert body["filename"] == "statement.csv"
    assert body["content"] == path.read_text(encoding="utf-8")
    assert body["mapping"] == {
        "delimiter": ";",
        "date_column": "booked",
        "amount_column": "value",
        "counterparty_column": "payee",
        "description_column": None,
        "currency_column": None,
        "external_id_column": None,
        "date_format": "%d/%m/%Y",
    }
    assert "Import: imp-1" in result.output
    assert "Rows ok: 2, rows error: 0, duplicates: 1" in result.output


def test_csv_import_commit_returns_preview_and_commit(tmp_path: Any) -> None:
    path = _csv(tmp_path)
    calls: list[httpx.Request] = []
    app = _app(
        {
            ("POST", "/v1/imports/preview"): PREVIEW,
            ("POST", "/v1/imports/imp-1/commit"): COMMIT,
        },
        calls,
    )

    result = RUNNER.invoke(app, ["--json", "import", str(path), "--account", "acc-1", "--commit"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == {"preview": PREVIEW, "commit": COMMIT}
    assert [(call.method, call.url.path) for call in calls] == [
        ("POST", "/v1/imports/preview"),
        ("POST", "/v1/imports/imp-1/commit"),
    ]


def test_csv_import_commit_prints_totals(tmp_path: Any) -> None:
    path = _csv(tmp_path)
    app = _app(
        {
            ("POST", "/v1/imports/preview"): PREVIEW,
            ("POST", "/v1/imports/imp-1/commit"): COMMIT,
        },
        [],
    )

    result = RUNNER.invoke(app, ["import", str(path), "--account", "acc-1", "--commit"])

    assert result.exit_code == 0, result.output
    assert "Committed: created 2, skipped 0, errors 0" in result.output


def test_pdf_import_uses_preview_pdf_with_base64(tmp_path: Any) -> None:
    path = tmp_path / "statement.pdf"
    raw = b"%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n"
    path.write_bytes(raw)
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/imports/preview-pdf"): PREVIEW}, calls)

    result = RUNNER.invoke(app, ["--json", "import", str(path), "--account", "acc-1"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == PREVIEW
    assert calls[0].url.path == "/v1/imports/preview-pdf"
    body = _json_body(calls[0])
    assert body["filename"] == "statement.pdf"
    assert base64.b64decode(body["content_base64"]) == raw
    assert body["mapping"]["date_column"] == "date"
    assert body["mapping"]["counterparty_column"] is None


def test_import_requires_an_account(tmp_path: Any) -> None:
    path = _csv(tmp_path)
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["import", str(path)])

    assert result.exit_code == 2
    assert calls == []
    assert "--account" in result.output


def test_import_by_id_commits_only() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/imports/imp-9/commit"): COMMIT}, calls)

    result = RUNNER.invoke(app, ["--json", "import", "--import-id", "imp-9"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == {"preview": None, "commit": COMMIT}
    assert [(call.method, call.url.path) for call in calls] == [
        ("POST", "/v1/imports/imp-9/commit")
    ]


# --- sync, providers and ask -----------------------------------------------


def test_sync_reports_counts_and_last_seq() -> None:
    human = RUNNER.invoke(_app({("GET", "/v1/sync/bootstrap"): BOOTSTRAP}, []), ["sync"])
    assert human.exit_code == 0, human.output
    assert "Accounts" in human.output
    assert "Transactions" in human.output
    assert "42" in human.output

    machine = RUNNER.invoke(
        _app({("GET", "/v1/sync/bootstrap"): BOOTSTRAP}, []), ["--json", "sync"]
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == BOOTSTRAP


def test_providers_list_reports_empty() -> None:
    human = RUNNER.invoke(_app({}, []), ["providers", "list"])
    assert human.exit_code == 0, human.output
    assert "No providers configured; the AI gateway is not implemented yet." in human.output

    machine = RUNNER.invoke(_app({}, []), ["--json", "providers", "list"])
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == {"providers": []}


def test_providers_add_is_unavailable() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["providers", "add", "openai"])

    assert result.exit_code == 3
    assert calls == []
    assert "issue #17" in result.output


def test_ask_returns_ai_unavailable() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["ask", "How much did I spend?"])

    assert result.exit_code == 3
    assert calls == []
    assert "the AI gateway is not available yet (issue #17)" in result.output


# --- error handling and exit codes -----------------------------------------


@pytest.mark.parametrize(
    ("status", "code", "expected"),
    [(422, "invalid_input", 2), (409, "conflict", 4), (500, "internal_error", 5)],
)
def test_api_error_exit_codes(status: int, code: str, expected: int) -> None:
    failure = httpx.Response(
        status,
        json={"error": {"code": code, "message": f"{code} happened"}},
    )
    app = _app({("GET", "/v1/sync/bootstrap"): failure}, [])

    result = RUNNER.invoke(app, ["sync"])

    assert result.exit_code == expected, result.output
    assert f"{code} happened" in result.output


def test_api_error_json_envelope() -> None:
    failure = httpx.Response(
        422,
        json={
            "error": {
                "code": "invalid_input",
                "message": "bad month",
                "details": {"month": "x"},
                "request_id": "rid-1",
            }
        },
    )
    app = _app({("GET", "/v1/reports/monthly"): failure}, [])

    result = RUNNER.invoke(app, ["--json", "report", "--month", "x"])

    assert result.exit_code == 2
    error = json.loads(result.output)["error"]
    assert error["message"] == "bad month"
    assert error["code"] == "invalid_input"
    assert error["status"] == 422
    assert error["request_id"] == "rid-1"
    assert error["exit_code"] == 2


def test_network_error_exits_5() -> None:
    def boom(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("connection refused")

    app = _app({("GET", "/v1/sync/bootstrap"): boom}, [])

    result = RUNNER.invoke(app, ["sync"])

    assert result.exit_code == 5, result.output
    assert "cannot reach the Fin API" in result.output
