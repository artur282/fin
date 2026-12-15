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
    def root(
        ctx: typer.Context,
        json_output: bool = typer.Option(False, "--json"),
        no_ai: bool = typer.Option(False, "--no-ai"),
        provider: str | None = typer.Option(None, "--provider"),
        model: str | None = typer.Option(None, "--model"),
    ) -> None:
        auth = AuthSession(secret_store)
        ctx.obj = CliContext(
            api_url=API_URL,
            json_output=json_output,
            no_ai=no_ai,
            provider=provider,
            model=model,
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


PROVIDER = {
    "id": "11111111-1111-1111-1111-111111111111",
    "provider": "openai",
    "model": "gpt-4.1-mini",
    "base_url": "https://api.openai.com/v1",
    "enabled": True,
    "last_used_at": "2026-12-10T09:30:00+00:00",
    "last_error": None,
    "created_at": "2026-12-01T08:00:00+00:00",
    "updated_at": "2026-12-10T09:30:00+00:00",
}

MOCK_PROVIDER = {
    "id": "22222222-2222-2222-2222-222222222222",
    "provider": "mock",
    "model": "mock-1",
    "base_url": None,
    "enabled": True,
    "last_used_at": None,
    "last_error": None,
    "created_at": "2026-12-01T08:00:00+00:00",
    "updated_at": "2026-12-01T08:00:00+00:00",
}

CITED_TRANSACTION = {
    "id": "t-1",
    "account_id": "acc-1",
    "date": "2026-12-02",
    "amount_minor": -1250,
    "currency": "EUR",
    "counterparty": "Cafe Central",
    "description": None,
    "category_id": None,
    "notes": None,
    "source": "manual",
    "external_id": None,
    "version": 1,
    "created_at": "2026-12-02T10:00:00+00:00",
    "updated_at": "2026-12-02T10:00:00+00:00",
}

ASK_RESPONSE = {
    "answer": "(mock) How much did I spend?",
    "insufficient_data": False,
    "citations": {"transaction_ids": ["t-1"], "aggregate_ids": ["month.net"]},
    "cited_transactions": [CITED_TRANSACTION],
    "provider": "mock",
    "model": "mock-1",
    "usage": {"input_tokens": 5, "output_tokens": 6, "total_tokens": 11},
    "context_summary": "accounts=1, categories=2, transactions=20, forecasts=6",
}

INSUFFICIENT_RESPONSE = {
    "answer": "I don't have enough data in your records to answer that.",
    "insufficient_data": True,
    "citations": {"transaction_ids": [], "aggregate_ids": []},
    "cited_transactions": [],
    "provider": "mock",
    "model": "mock-1",
    "usage": {"input_tokens": 4, "output_tokens": 8, "total_tokens": 12},
    "context_summary": "accounts=0, categories=2, transactions=0, forecasts=6",
}

CATEGORIZE = {
    "transaction_id": "t-1",
    "category_id": "c-1",
    "category_name": "Groceries",
    "confidence": 99,
    "source": "history",
    "applied": False,
}

CATEGORIZE_APPLIED = {**CATEGORIZE, "applied": True}


def test_ask_human_shows_answer_citations_and_context() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/ask"): ASK_RESPONSE}, calls)

    result = RUNNER.invoke(app, ["ask", "How much did I spend?"])

    assert result.exit_code == 0, result.output
    assert _json_body(calls[0]) == {"question": "How much did I spend?"}
    assert "(mock) How much did I spend?" in result.output
    assert "t-1" in result.output
    assert "2026-12-02" in result.output
    assert "-12.50 EUR" in result.output
    assert "month.net" in result.output
    assert "Provider: mock (mock-1)" in result.output
    assert "accounts=1, categories=2, transactions=20, forecasts=6" in result.output


def test_ask_json_passes_the_payload_through() -> None:
    app = _app({("POST", "/v1/ai/ask"): ASK_RESPONSE}, [])

    result = RUNNER.invoke(app, ["--json", "ask", "How much did I spend?"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == ASK_RESPONSE


def test_ask_marks_an_insufficient_answer() -> None:
    app = _app({("POST", "/v1/ai/ask"): INSUFFICIENT_RESPONSE}, [])

    result = RUNNER.invoke(app, ["ask", "What is my tax rate?"])

    assert result.exit_code == 0, result.output
    assert "Insufficient data" in result.output


def test_ask_sends_the_provider_id_and_model_from_the_global_flags() -> None:
    calls: list[httpx.Request] = []
    app = _app(
        {
            ("GET", "/v1/ai/providers"): [PROVIDER],
            ("POST", "/v1/ai/ask"): ASK_RESPONSE,
        },
        calls,
    )

    result = RUNNER.invoke(
        app,
        [
            "--json",
            "--provider",
            "openai",
            "--model",
            "gpt-4.1",
            "ask",
            "Where did my money go?",
        ],
    )

    assert result.exit_code == 0, result.output
    assert [(call.method, call.url.path) for call in calls] == [
        ("GET", "/v1/ai/providers"),
        ("POST", "/v1/ai/ask"),
    ]
    assert _json_body(calls[1]) == {
        "question": "Where did my money go?",
        "provider_id": PROVIDER["id"],
        "model": "gpt-4.1",
    }


def test_ask_with_an_unknown_provider_exits_3() -> None:
    calls: list[httpx.Request] = []
    app = _app({("GET", "/v1/ai/providers"): [PROVIDER]}, calls)

    result = RUNNER.invoke(app, ["--provider", "gemini", "ask", "hello"])

    assert result.exit_code == 3
    assert "gemini" in result.output
    assert [(call.method, call.url.path) for call in calls] == [("GET", "/v1/ai/providers")]


def test_ask_with_no_ai_exits_3_without_calling_the_api() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["--no-ai", "ask", "How much did I spend?"])

    assert result.exit_code == 3
    assert calls == []
    assert "--no-ai" in result.output


def test_ask_503_maps_to_exit_3() -> None:
    failure = httpx.Response(
        503,
        json={"error": {"code": "ai_unavailable", "message": "no AI provider is configured"}},
    )

    human = RUNNER.invoke(_app({("POST", "/v1/ai/ask"): failure}, []), ["ask", "hello"])
    assert human.exit_code == 3, human.output
    assert "no AI provider is configured" in human.output

    machine = RUNNER.invoke(_app({("POST", "/v1/ai/ask"): failure}, []), ["--json", "ask", "hello"])
    assert machine.exit_code == 3, machine.output
    error = json.loads(machine.output)["error"]
    assert error["code"] == "ai_unavailable"
    assert error["exit_code"] == 3


def test_ask_human_prints_usage_and_estimated_cost() -> None:
    response = {
        **ASK_RESPONSE,
        "usage": {
            "input_tokens": 5,
            "output_tokens": 6,
            "total_tokens": 11,
            "estimated_cost_micros": 123,
        },
    }
    app = _app({("POST", "/v1/ai/ask"): response}, [])

    result = RUNNER.invoke(app, ["ask", "How much did I spend?"])

    assert result.exit_code == 0, result.output
    assert "Usage: 11 tokens, estimated cost 123 micros" in result.output


def test_ask_cost_cap_exceeded_maps_to_exit_3() -> None:
    failure = httpx.Response(
        429,
        json={
            "error": {
                "code": "cost_cap_exceeded",
                "message": "the daily AI cost cap is reached",
            }
        },
    )

    human = RUNNER.invoke(_app({("POST", "/v1/ai/ask"): failure}, []), ["ask", "hello"])
    assert human.exit_code == 3, human.output
    assert "the daily AI cost cap is reached" in human.output

    machine = RUNNER.invoke(_app({("POST", "/v1/ai/ask"): failure}, []), ["--json", "ask", "hello"])
    assert machine.exit_code == 3, machine.output
    error = json.loads(machine.output)["error"]
    assert error["code"] == "cost_cap_exceeded"
    assert error["exit_code"] == 3


def test_providers_list_table_and_json() -> None:
    human = RUNNER.invoke(
        _app({("GET", "/v1/ai/providers"): [PROVIDER]}, []), ["providers", "list"]
    )
    assert human.exit_code == 0, human.output
    assert "openai" in human.output
    assert "gpt-4.1-mini" in human.output
    assert "yes" in human.output
    assert "2026-12-10" in human.output
    assert "09:30" in human.output

    machine = RUNNER.invoke(
        _app({("GET", "/v1/ai/providers"): [PROVIDER]}, []), ["--json", "providers", "list"]
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == [PROVIDER]


def test_providers_list_reports_no_providers() -> None:
    human = RUNNER.invoke(_app({("GET", "/v1/ai/providers"): []}, []), ["providers", "list"])
    assert human.exit_code == 0, human.output
    assert "AI providers" in human.output

    machine = RUNNER.invoke(
        _app({("GET", "/v1/ai/providers"): []}, []), ["--json", "providers", "list"]
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == []


def test_providers_add_sends_the_key_and_never_prints_it() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/providers"): PROVIDER}, calls)

    result = RUNNER.invoke(
        app,
        [
            "providers",
            "add",
            "openai",
            "--model",
            "gpt-4.1-mini",
            "--api-key",
            "sk-super-secret",
            "--base-url",
            "https://api.openai.com/v1",
        ],
    )

    assert result.exit_code == 0, result.output
    assert "sk-super-secret" not in result.output
    assert "Provider stored: openai (gpt-4.1-mini)" in result.output
    assert _json_body(calls[0]) == {
        "provider": "openai",
        "model": "gpt-4.1-mini",
        "api_key": "sk-super-secret",
        "base_url": "https://api.openai.com/v1",
    }


def test_providers_add_prompts_hidden_for_the_key() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/providers"): PROVIDER}, calls)

    result = RUNNER.invoke(
        app,
        ["providers", "add", "openai", "--model", "gpt-4.1-mini"],
        input="sk-prompted\n",
    )

    assert result.exit_code == 0, result.output
    assert "sk-prompted" not in result.output
    assert _json_body(calls[0])["api_key"] == "sk-prompted"


def test_providers_add_mock_needs_no_key() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/providers"): MOCK_PROVIDER}, calls)

    result = RUNNER.invoke(app, ["providers", "add", "mock", "--model", "mock-1"])

    assert result.exit_code == 0, result.output
    assert _json_body(calls[0]) == {"provider": "mock", "model": "mock-1"}


def test_providers_test_reports_the_probe() -> None:
    probe = {"provider": "openai", "ok": True, "message": "1 model available"}
    calls: list[httpx.Request] = []
    path = f"/v1/ai/providers/{PROVIDER['id']}/test"
    app = _app({("POST", path): probe}, calls)

    result = RUNNER.invoke(app, ["providers", "test", PROVIDER["id"]])

    assert result.exit_code == 0, result.output
    assert "openai test: ok" in result.output
    assert "1 model available" in result.output
    assert [(call.method, call.url.path) for call in calls] == [("POST", path)]


def test_providers_remove_deletes_without_a_prompt() -> None:
    calls: list[httpx.Request] = []
    path = f"/v1/ai/providers/{PROVIDER['id']}"
    app = _app({("DELETE", path): httpx.Response(204)}, calls)

    result = RUNNER.invoke(app, ["providers", "remove", PROVIDER["id"]])

    assert result.exit_code == 0, result.output
    assert "removed" in result.output
    assert [(call.method, call.url.path) for call in calls] == [("DELETE", path)]

    machine = RUNNER.invoke(
        _app({("DELETE", path): httpx.Response(204)}, []),
        ["--json", "providers", "remove", PROVIDER["id"]],
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == {"ok": True}


def test_categorize_shows_the_suggestion_without_applying() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/categorize"): CATEGORIZE}, calls)

    result = RUNNER.invoke(app, ["categorize", "t-1"])

    assert result.exit_code == 0, result.output
    assert _json_body(calls[0]) == {"transaction_id": "t-1", "apply": False}
    assert "Category: Groceries (history, 99%)" in result.output
    assert "not applied" in result.output.lower()


def test_categorize_apply_sends_apply_and_passes_json_through() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/categorize"): CATEGORIZE_APPLIED}, calls)

    result = RUNNER.invoke(app, ["--json", "categorize", "t-1", "--apply"])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == CATEGORIZE_APPLIED
    assert _json_body(calls[0]) == {"transaction_id": "t-1", "apply": True}

    human = RUNNER.invoke(
        _app({("POST", "/v1/ai/categorize"): CATEGORIZE_APPLIED}, []),
        ["categorize", "t-1", "--apply"],
    )
    assert human.exit_code == 0, human.output
    assert "Applied." in human.output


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


# --- fx rates --------------------------------------------------------------

FX_RATE = {
    "id": "fx-1",
    "from_currency": "USD",
    "to_currency": "EUR",
    "rate_date": "2026-12-14",
    "rate_micros": 1085000,
    "version": 1,
    "created_at": "2026-12-14T09:00:00+00:00",
    "updated_at": "2026-12-14T09:00:00+00:00",
}


def test_fx_list_table_and_json() -> None:
    human = RUNNER.invoke(_app({("GET", "/v1/fx-rates"): [FX_RATE]}, []), ["fx", "list"])
    assert human.exit_code == 0, human.output
    assert "USD" in human.output
    assert "EUR" in human.output
    assert "2026-12-14" in human.output
    assert "1.085" in human.output

    machine = RUNNER.invoke(
        _app({("GET", "/v1/fx-rates"): [FX_RATE]}, []), ["--json", "fx", "list"]
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == [FX_RATE]


@pytest.mark.parametrize(
    ("rate", "micros"),
    [
        ("1.085", 1085000),
        ("1", 1000000),
        ("0.5", 500000),
        ("0.000001", 1),
        ("123.456789", 123456789),
    ],
)
def test_fx_add_parses_the_decimal_rate_exactly(rate: str, micros: int) -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/fx-rates"): FX_RATE}, calls)

    result = RUNNER.invoke(
        app,
        [
            "--json",
            "fx",
            "add",
            "USD",
            "EUR",
            "--rate",
            rate,
            "--date",
            "2026-12-14",
        ],
    )

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == FX_RATE
    assert [(call.method, call.url.path) for call in calls] == [("POST", "/v1/fx-rates")]
    assert _json_body(calls[0]) == {
        "from_currency": "USD",
        "to_currency": "EUR",
        "rate_date": "2026-12-14",
        "rate_micros": micros,
    }


def test_fx_add_defaults_to_today_and_prints_confirmation() -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/fx-rates"): FX_RATE}, calls)

    result = RUNNER.invoke(app, ["fx", "add", "USD", "EUR", "--rate", "1.085"])

    assert result.exit_code == 0, result.output
    assert _json_body(calls[0])["rate_date"] == date.today().isoformat()
    assert "FX rate stored: USD -> EUR 1.085" in result.output
    assert "fx-1" in result.output


@pytest.mark.parametrize("rate", ["-1", "0", "0.0000001", "abc", "1e3", "1.2.3"])
def test_fx_add_rejects_an_invalid_rate_without_calling_the_api(rate: str) -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(app, ["fx", "add", "USD", "EUR", "--rate", rate])

    assert result.exit_code == 2
    assert calls == []
    assert "rate" in result.output.lower()

    machine = RUNNER.invoke(_app({}, []), ["--json", "fx", "add", "USD", "EUR", "--rate", rate])
    assert machine.exit_code == 2
    error = json.loads(machine.output)["error"]
    assert error["exit_code"] == 2
    assert "rate" in error["message"].lower()


def test_fx_add_rejects_an_invalid_date_without_calling_the_api() -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)

    result = RUNNER.invoke(
        app, ["fx", "add", "USD", "EUR", "--rate", "1.1", "--date", "14/12/2026"]
    )

    assert result.exit_code == 2
    assert calls == []
    assert "--date" in result.output


def test_fx_remove_deletes_and_reports_json() -> None:
    calls: list[httpx.Request] = []
    app = _app({("DELETE", "/v1/fx-rates/fx-1"): httpx.Response(204)}, calls)

    result = RUNNER.invoke(app, ["fx", "remove", "fx-1"])

    assert result.exit_code == 0, result.output
    assert "removed" in result.output
    assert [(call.method, call.url.path) for call in calls] == [("DELETE", "/v1/fx-rates/fx-1")]

    machine = RUNNER.invoke(
        _app({("DELETE", "/v1/fx-rates/fx-1"): httpx.Response(204)}, []),
        ["--json", "fx", "remove", "fx-1"],
    )
    assert machine.exit_code == 0, machine.output
    assert json.loads(machine.output) == {"ok": True}


def test_report_and_forecast_pass_currency_for_conversion() -> None:
    report_body = {**REPORT, "currency": "USD", "converted_transactions": 2}
    report_calls: list[httpx.Request] = []
    report_result = RUNNER.invoke(
        _app({("GET", "/v1/reports/monthly"): report_body}, report_calls),
        ["report", "--currency", "USD"],
    )
    assert report_result.exit_code == 0, report_result.output
    assert report_calls[0].url.params["currency"] == "USD"
    assert "3 000.00 USD" in report_result.output

    forecast_body = {**FORECAST, "currency": "USD", "converted_transactions": 2}
    forecast_calls: list[httpx.Request] = []
    forecast_result = RUNNER.invoke(
        _app({("GET", "/v1/forecast"): forecast_body}, forecast_calls),
        ["forecast", "--currency", "USD", "--months", "3"],
    )
    assert forecast_result.exit_code == 0, forecast_result.output
    assert forecast_calls[0].url.params["currency"] == "USD"
    assert "3 000.00 USD" in forecast_result.output
    assert "Converted 2 transactions to USD" in forecast_result.output


# --- receipt OCR -----------------------------------------------------------

OCR_RESPONSE = {
    "merchant": "Mock Merchant",
    "date": "2026-01-15",
    "amount_minor": 1250,
    "currency": "EUR",
    "provider": "mock",
    "model": "mock-1",
    "usage": {
        "input_tokens": 10,
        "output_tokens": 15,
        "total_tokens": 25,
        "estimated_cost_micros": 0,
    },
}


def _image(tmp_path: Any) -> Any:
    path = tmp_path / "receipt.png"
    path.write_bytes(b"\x89PNG\r\n\x1a\nreceipt-bytes")
    return path


def test_ocr_human_prints_fields_provider_and_usage(tmp_path: Any) -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/ocr"): OCR_RESPONSE}, calls)
    path = _image(tmp_path)

    result = RUNNER.invoke(app, ["ocr", str(path)])

    assert result.exit_code == 0, result.output
    assert [(call.method, call.url.path) for call in calls] == [("POST", "/v1/ai/ocr")]
    assert _json_body(calls[0]) == {
        "image_base64": base64.b64encode(path.read_bytes()).decode("ascii")
    }
    assert "Merchant: Mock Merchant" in result.output
    assert "Date: 2026-01-15" in result.output
    assert "Amount: 12.50 EUR" in result.output
    assert "Provider: mock (mock-1)" in result.output
    assert "Usage: 25 tokens, estimated cost 0 micros" in result.output


def test_ocr_json_passes_payload_through(tmp_path: Any) -> None:
    calls: list[httpx.Request] = []
    app = _app({("POST", "/v1/ai/ocr"): OCR_RESPONSE}, calls)
    path = _image(tmp_path)

    result = RUNNER.invoke(app, ["--json", "ocr", str(path)])

    assert result.exit_code == 0, result.output
    assert json.loads(result.output) == OCR_RESPONSE
    body = _json_body(calls[0])
    assert base64.b64decode(body["image_base64"]) == path.read_bytes()


def test_ocr_sends_provider_id_and_model_from_global_flags(tmp_path: Any) -> None:
    calls: list[httpx.Request] = []
    app = _app(
        {
            ("GET", "/v1/ai/providers"): [PROVIDER],
            ("POST", "/v1/ai/ocr"): OCR_RESPONSE,
        },
        calls,
    )
    path = _image(tmp_path)

    result = RUNNER.invoke(
        app,
        [
            "--json",
            "--provider",
            "openai",
            "--model",
            "gpt-4.1",
            "ocr",
            str(path),
        ],
    )

    assert result.exit_code == 0, result.output
    assert [(call.method, call.url.path) for call in calls] == [
        ("GET", "/v1/ai/providers"),
        ("POST", "/v1/ai/ocr"),
    ]
    body = _json_body(calls[1])
    assert body["provider_id"] == PROVIDER["id"]
    assert body["model"] == "gpt-4.1"
    assert base64.b64decode(body["image_base64"]) == path.read_bytes()


def test_ocr_with_no_ai_exits_3_without_calling_the_api(tmp_path: Any) -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)
    path = _image(tmp_path)

    result = RUNNER.invoke(app, ["--no-ai", "ocr", str(path)])

    assert result.exit_code == 3
    assert calls == []
    assert "--no-ai" in result.output


def test_ocr_missing_file_exits_2_without_calling_the_api(tmp_path: Any) -> None:
    calls: list[httpx.Request] = []
    app = _app({}, calls)
    missing = tmp_path / "missing.png"

    result = RUNNER.invoke(app, ["ocr", str(missing)])

    assert result.exit_code == 2
    assert calls == []
    assert "cannot read" in result.output


def test_ocr_503_maps_to_exit_3(tmp_path: Any) -> None:
    failure = httpx.Response(
        503,
        json={
            "error": {
                "code": "ai_unavailable",
                "message": "no vision-capable AI provider is configured",
            }
        },
    )
    path = _image(tmp_path)

    human = RUNNER.invoke(_app({("POST", "/v1/ai/ocr"): failure}, []), ["ocr", str(path)])
    assert human.exit_code == 3, human.output
    assert "no vision-capable AI provider is configured" in human.output

    machine = RUNNER.invoke(
        _app({("POST", "/v1/ai/ocr"): failure}, []), ["--json", "ocr", str(path)]
    )
    assert machine.exit_code == 3, machine.output
    error = json.loads(machine.output)["error"]
    assert error["code"] == "ai_unavailable"
    assert error["exit_code"] == 3


def test_ocr_400_maps_to_exit_2(tmp_path: Any) -> None:
    failure = httpx.Response(
        400,
        json={"error": {"code": "invalid_input", "message": "unsupported image type"}},
    )
    path = _image(tmp_path)

    human = RUNNER.invoke(_app({("POST", "/v1/ai/ocr"): failure}, []), ["ocr", str(path)])
    assert human.exit_code == 2, human.output
    assert "unsupported image type" in human.output

    machine = RUNNER.invoke(
        _app({("POST", "/v1/ai/ocr"): failure}, []), ["--json", "ocr", str(path)]
    )
    assert machine.exit_code == 2, machine.output
    error = json.loads(machine.output)["error"]
    assert error["code"] == "invalid_input"
    assert error["exit_code"] == 2


def test_ocr_cost_cap_exceeded_maps_to_exit_3(tmp_path: Any) -> None:
    failure = httpx.Response(
        429,
        json={
            "error": {
                "code": "cost_cap_exceeded",
                "message": "the daily AI cost cap is reached",
            }
        },
    )
    path = _image(tmp_path)

    result = RUNNER.invoke(
        _app({("POST", "/v1/ai/ocr"): failure}, []), ["--json", "ocr", str(path)]
    )
    assert result.exit_code == 3, result.output
    error = json.loads(result.output)["error"]
    assert error["code"] == "cost_cap_exceeded"
    assert error["exit_code"] == 3
