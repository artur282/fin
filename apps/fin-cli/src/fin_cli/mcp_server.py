"""MCP stdio server exposing Fin API tools through py-core's registry."""

from __future__ import annotations

from datetime import date
from typing import Any

import httpx
import typer
from py_core.mcp.registry import ToolError, ToolRegistry, ToolSpec
from py_core.mcp.stdio import serve_stdio

from fin_cli.client import ApiClient, ApiError
from fin_cli.context import CliContext
from fin_cli.errors import CliError


def _schema(properties: dict[str, Any], required: list[str] | None = None) -> dict[str, Any]:
    return {
        "type": "object",
        "properties": properties,
        "required": required or [],
        "additionalProperties": False,
    }


def _current_month() -> str:
    return date.today().strftime("%Y-%m")


def _require(arguments: dict[str, Any], key: str) -> Any:
    value = arguments.get(key)
    if value is None:
        raise ToolError("invalid_arguments", f"missing required argument: {key}")
    return value


def _request(
    client: ApiClient,
    method: str,
    path: str,
    *,
    json: Any = None,
    params: dict[str, Any] | None = None,
) -> Any:
    """Call the API, translating failures into MCP tool errors."""

    try:
        return client.request(method, path, json=json, params=params)
    except ApiError as exc:
        raise ToolError(exc.code, exc.message) from exc
    except httpx.RequestError as exc:
        raise ToolError("network_error", str(exc)) from exc


def build_registry(client: ApiClient) -> ToolRegistry:
    """Register every Fin MCP tool against one authenticated API client."""

    registry = ToolRegistry(name="fin")

    def list_accounts(arguments: dict[str, Any]) -> dict[str, Any]:
        data = _request(client, "GET", "/v1/accounts/balances")
        return {"accounts": data}

    def query_transactions(arguments: dict[str, Any]) -> Any:
        params: dict[str, Any] = {}
        for key in ("account_id", "from", "to", "q", "limit", "cursor"):
            if arguments.get(key) is not None:
                params[key] = arguments[key]
        return _request(client, "GET", "/v1/transactions", params=params)

    def list_subscriptions(arguments: dict[str, Any]) -> dict[str, Any]:
        params: dict[str, Any] = {}
        for key in ("status", "renewing_days"):
            if arguments.get(key) is not None:
                params[key] = arguments[key]
        data = _request(client, "GET", "/v1/subscriptions", params=params)
        return {"subscriptions": data}

    def budget_status(arguments: dict[str, Any]) -> dict[str, Any]:
        params: dict[str, Any] = {"month": arguments.get("month") or _current_month()}
        if arguments.get("period") is not None:
            params["period"] = arguments["period"]
        data = _request(client, "GET", "/v1/budgets/status", params=params)
        return {"budgets": data}

    def forecast_cashflow(arguments: dict[str, Any]) -> Any:
        months = arguments.get("months")
        params: dict[str, Any] = {"months": 6 if months is None else months}
        if arguments.get("currency") is not None:
            params["currency"] = arguments["currency"]
        return _request(client, "GET", "/v1/forecast", params=params)

    def categorize_transaction(arguments: dict[str, Any]) -> dict[str, Any]:
        transaction_id = _require(arguments, "transaction_id")
        category_id = _require(arguments, "category_id")
        data = _request(
            client,
            "PATCH",
            f"/v1/transactions/{transaction_id}",
            json={"category_id": category_id},
        )
        return {"transaction": data}

    def add_transaction(arguments: dict[str, Any]) -> dict[str, Any]:
        body: dict[str, Any] = {
            "account_id": _require(arguments, "account_id"),
            "date": _require(arguments, "date"),
            "amount_minor": _require(arguments, "amount_minor"),
            "currency": _require(arguments, "currency"),
        }
        for key in ("counterparty", "description", "category_id"):
            if arguments.get(key) is not None:
                body[key] = arguments[key]
        data = _request(client, "POST", "/v1/transactions", json=body)
        return {"transaction": data}

    registry.register(
        ToolSpec(
            name="list_accounts",
            description="List every account with its current balance in minor units.",
            input_schema=_schema({}),
            examples=[{}],
        ),
        list_accounts,
    )
    registry.register(
        ToolSpec(
            name="query_transactions",
            description=(
                "List transactions newest first with optional filters and cursor pagination."
            ),
            input_schema=_schema(
                {
                    "account_id": {"type": "string", "description": "Filter by account UUID."},
                    "from": {"type": "string", "format": "date", "description": "Start date."},
                    "to": {"type": "string", "format": "date", "description": "End date."},
                    "q": {"type": "string", "description": "Search counterparty or description."},
                    "limit": {
                        "type": "integer",
                        "minimum": 1,
                        "maximum": 200,
                        "description": "Page size, default 50.",
                    },
                    "cursor": {"type": "string", "description": "Cursor from the previous page."},
                }
            ),
            examples=[{"from": "2025-01-01", "to": "2025-01-31", "q": "coffee", "limit": 25}],
        ),
        query_transactions,
    )
    registry.register(
        ToolSpec(
            name="list_subscriptions",
            description="List detected subscriptions, filtered by status or renewal window.",
            input_schema=_schema(
                {
                    "status": {
                        "type": "string",
                        "enum": ["detected", "confirmed", "ignored", "cancelled"],
                        "description": "Subscription status filter.",
                    },
                    "renewing_days": {
                        "type": "integer",
                        "minimum": 0,
                        "maximum": 365,
                        "description": "Only renewals within this many days.",
                    },
                }
            ),
            examples=[{"status": "confirmed", "renewing_days": 30}],
        ),
        list_subscriptions,
    )
    registry.register(
        ToolSpec(
            name="budget_status",
            description="Show budget usage for a month, quarter or year.",
            input_schema=_schema(
                {
                    "month": {
                        "type": "string",
                        "pattern": "^[0-9]{4}-[0-9]{2}$",
                        "description": "YYYY-MM label, defaults to the current month.",
                    },
                    "period": {
                        "type": "string",
                        "enum": ["month", "quarter", "year"],
                        "description": "Budget period filter.",
                    },
                }
            ),
            examples=[{"month": "2025-01", "period": "month"}],
        ),
        budget_status,
    )
    registry.register(
        ToolSpec(
            name="forecast_cashflow",
            description="Forecast monthly cash flow from recent activity.",
            input_schema=_schema(
                {
                    "months": {
                        "type": "integer",
                        "minimum": 3,
                        "maximum": 12,
                        "default": 6,
                        "description": "Months to forecast, default 6.",
                    },
                    "currency": {
                        "type": "string",
                        "description": "ISO-4217 code, defaults to the base currency.",
                    },
                }
            ),
            examples=[{"months": 6, "currency": "EUR"}],
        ),
        forecast_cashflow,
    )
    registry.register(
        ToolSpec(
            name="categorize_transaction",
            description="Assign a category to an existing transaction. Changes stored data.",
            input_schema=_schema(
                {
                    "transaction_id": {"type": "string", "description": "Transaction UUID."},
                    "category_id": {"type": "string", "description": "Category UUID."},
                },
                required=["transaction_id", "category_id"],
            ),
            read_only=False,
            examples=[
                {
                    "transaction_id": "0190f5c0-0000-7000-8000-000000000001",
                    "category_id": "0190f5c0-0000-7000-8000-000000000002",
                }
            ],
        ),
        categorize_transaction,
    )
    registry.register(
        ToolSpec(
            name="add_transaction",
            description="Record a new transaction. Changes stored data.",
            input_schema=_schema(
                {
                    "account_id": {"type": "string", "description": "Account UUID."},
                    "date": {"type": "string", "format": "date", "description": "Booking date."},
                    "amount_minor": {
                        "type": "integer",
                        "description": "Amount in minor units; negative for expenses.",
                    },
                    "currency": {"type": "string", "description": "ISO-4217 currency code."},
                    "counterparty": {"type": "string", "description": "Who was paid or paid you."},
                    "description": {"type": "string", "description": "Free-form description."},
                    "category_id": {"type": "string", "description": "Category UUID."},
                },
                required=["account_id", "date", "amount_minor", "currency"],
            ),
            read_only=False,
            examples=[
                {
                    "account_id": "0190f5c0-0000-7000-8000-000000000001",
                    "date": "2025-01-15",
                    "amount_minor": -1299,
                    "currency": "EUR",
                    "counterparty": "Cafe",
                    "description": "Flat white",
                }
            ],
        ),
        add_transaction,
    )
    return registry


def serve(context: CliContext, *, allow_write: bool, assume_yes: bool) -> None:
    """Serve MCP over stdio, confirming the write gate before any request."""

    if (
        allow_write
        and not assume_yes
        and not typer.confirm(
            "MCP write tools can change your data. Continue?", default=False, err=True
        )
    ):
        raise CliError("write tools were not enabled", exit_code=2)
    registry = build_registry(context.client)
    serve_stdio(registry, allow_write=allow_write, server_name="fin")


__all__ = ["build_registry", "serve"]
