"""The Fin command surface: auth, accounts, transactions and reports."""

from __future__ import annotations

import base64
import re
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import date
from pathlib import Path
from typing import Any

import httpx
import typer

from fin_cli.client import ApiError
from fin_cli.context import CliContext
from fin_cli.errors import EXIT_AI_UNAVAILABLE, EXIT_INVALID, EXIT_NETWORK, CliError
from fin_cli.render import (
    emit_json,
    emit_json_error,
    format_amount,
    format_money,
    print_error,
    render_summary,
    render_table,
)

_BUDGET_PERIODS = ("month", "quarter", "year")
_MAX_INT64 = 9_223_372_036_854_775_807
_RATE_PATTERN = re.compile(r"^(?:\d+(?:\.\d{1,6})?|\.\d{1,6})$")


# --- shared plumbing -------------------------------------------------------


def _cli(ctx: typer.Context) -> CliContext:
    if not isinstance(ctx.obj, CliContext):
        raise CliError("the CLI context is not initialized")
    return ctx.obj


def _report_error(
    cli: CliContext,
    message: str,
    *,
    exit_code: int,
    code: str | None = None,
    status: int | None = None,
    request_id: str | None = None,
    details: dict[str, Any] | None = None,
) -> None:
    if cli.json_output:
        emit_json_error(
            message=message,
            exit_code=exit_code,
            code=code,
            status=status,
            request_id=request_id,
            details=details,
        )
    else:
        print_error(message)


@contextmanager
def _errors(ctx: typer.Context) -> Iterator[CliContext]:
    """Map typed failures to their exit codes and the right output stream."""

    try:
        cli = _cli(ctx)
    except CliError as exc:
        typer.echo(f"Error: {exc.message}", err=True)
        raise typer.Exit(exc.exit_code) from exc
    try:
        yield cli
    except ApiError as exc:
        # A 503 from the AI gateway means "AI unavailable", not a server fault.
        exit_code = EXIT_AI_UNAVAILABLE if exc.status == 503 else exc.exit_code
        if exc.code == "cost_cap_exceeded":
            exit_code = EXIT_AI_UNAVAILABLE
        _report_error(
            cli,
            exc.message,
            exit_code=exit_code,
            code=exc.code,
            status=exc.status,
            request_id=exc.request_id,
            details=exc.details,
        )
        raise typer.Exit(exit_code) from exc
    except httpx.RequestError as exc:
        _report_error(
            cli,
            f"cannot reach the Fin API: {exc}",
            exit_code=EXIT_NETWORK,
            code="network_error",
        )
        raise typer.Exit(EXIT_NETWORK) from exc
    except CliError as exc:
        _report_error(cli, exc.message, exit_code=exc.exit_code)
        raise typer.Exit(exc.exit_code) from exc


# --- login and logout ------------------------------------------------------


def login(
    ctx: typer.Context,
    email: str | None = typer.Option(None, "--email", help="Account email."),
    password: str | None = typer.Option(None, "--password", help="Account password."),
) -> None:
    """Log in and store the session in the OS keyring."""

    with _errors(ctx) as cli:
        if email is None:
            email = typer.prompt("Email")
        if password is None:
            password = typer.prompt("Password", hide_input=True)
        data = cli.client.login(email=email, password=password)
        user = data.get("user") or {}
        if cli.json_output:
            emit_json({"user": user, "api_url": cli.api_url})
            return
        typer.echo(f"Logged in as {user.get('email', email)}")
        typer.echo(f"API: {cli.api_url}")


def logout(ctx: typer.Context) -> None:
    """Revoke the device and clear the local session."""

    with _errors(ctx) as cli:
        cli.client.logout()
        if cli.json_output:
            emit_json({"ok": True})
            return
        typer.echo("Logged out. The local session was cleared.")


# --- accounts --------------------------------------------------------------


def list_accounts(
    ctx: typer.Context,
    include_archived: bool = typer.Option(
        False, "--include-archived", help="Include archived accounts."
    ),
) -> None:
    """List accounts with their live balance."""

    with _errors(ctx) as cli:
        data = cli.client.request(
            "GET",
            "/v1/accounts/balances",
            params={"include_archived": include_archived},
        )
        if cli.json_output:
            emit_json(data)
            return
        rows = [
            (
                str(row.get("name", "")),
                str(row.get("currency", "")),
                format_money(int(row["balance_minor"]), str(row.get("currency", ""))),
            )
            for row in data
        ]
        render_table("Accounts", ["Name", "Currency", "Balance"], rows)


# --- transactions ----------------------------------------------------------


def _account_names(cli: CliContext) -> dict[str, str]:
    accounts = cli.client.request("GET", "/v1/accounts")
    return {str(row.get("id", "")): str(row.get("name", "")) for row in accounts}


def list_transactions(
    ctx: typer.Context,
    account: str | None = typer.Option(None, "--account", help="Filter by account id."),
    from_date: str | None = typer.Option(None, "--from", help="Start date (YYYY-MM-DD)."),
    to_date: str | None = typer.Option(None, "--to", help="End date (YYYY-MM-DD)."),
    q: str | None = typer.Option(None, "--q", help="Search counterparty or description."),
    limit: int = typer.Option(20, "--limit", min=1, max=200, help="Rows per page."),
    cursor: str | None = typer.Option(None, "--cursor", help="Cursor returned by a previous page."),
) -> None:
    """List transactions with filters and cursor pagination."""

    with _errors(ctx) as cli:
        params: dict[str, Any] = {"limit": limit}
        if account is not None:
            params["account_id"] = account
        if from_date is not None:
            params["from"] = from_date
        if to_date is not None:
            params["to"] = to_date
        if q is not None:
            params["q"] = q
        if cursor is not None:
            params["cursor"] = cursor
        page = cli.client.request("GET", "/v1/transactions", params=params)
        if cli.json_output:
            emit_json(page)
            return
        names = _account_names(cli)
        rows = [
            (
                str(item.get("date", "")),
                str(item.get("counterparty") or ""),
                format_amount(int(item["amount_minor"])),
                str(item.get("currency", "")),
                names.get(str(item.get("account_id", "")), str(item.get("account_id", ""))),
            )
            for item in page.get("items") or []
        ]
        render_table(
            "Transactions",
            ["Date", "Counterparty", "Amount", "Currency", "Account"],
            rows,
        )
        next_cursor = page.get("next_cursor")
        if next_cursor:
            typer.echo(f"next cursor: {next_cursor}")


# --- subscriptions ---------------------------------------------------------


def _parse_renewing(value: str) -> int:
    text = value.strip().lower()
    if text.endswith("d"):
        text = text[:-1]
    if not text.isdigit():
        raise CliError(
            f"--renewing expects a number of days such as 30d, got {value!r}",
            exit_code=EXIT_INVALID,
        )
    days = int(text)
    if days > 365:
        raise CliError("--renewing cannot exceed 365 days", exit_code=EXIT_INVALID)
    return days


def subscriptions(
    ctx: typer.Context,
    status: str | None = typer.Option(None, "--status", help="Filter by subscription status."),
    renewing: str | None = typer.Option(
        None, "--renewing", help="Only renewals within N days, e.g. 30d."
    ),
) -> None:
    """List detected subscriptions, optionally renewing soon."""

    with _errors(ctx) as cli:
        days = _parse_renewing(renewing) if renewing is not None else None
        params: dict[str, Any] = {}
        if status is not None:
            params["status"] = status
        if days is not None:
            params["renewing_days"] = days
        data = cli.client.request("GET", "/v1/subscriptions", params=params)
        if cli.json_output:
            emit_json(data)
            return
        rows = [
            (
                str(row.get("merchant", "")),
                format_money(int(row["amount_minor"]), str(row.get("currency", ""))),
                str(row.get("cadence", "")),
                str(row.get("next_renewal", "")),
                str(row.get("status", "")),
                f"{row.get('confidence', 0)}%",
            )
            for row in data
        ]
        render_table(
            "Subscriptions",
            ["Merchant", "Amount", "Cadence", "Next renewal", "Status", "Confidence"],
            rows,
        )


# --- budgets ---------------------------------------------------------------


def _budget_row(row: Any) -> tuple[str, str, str, str, str, str]:
    currency = str(row.get("currency", ""))
    return (
        str(row.get("category_name") or "All categories"),
        str(row.get("period", "")),
        format_money(int(row["amount_minor"]), currency),
        format_money(int(row["spent_minor"]), currency),
        f"{row.get('percent', 0)}%",
        str(row.get("alert", "")),
    )


def budget_status(
    ctx: typer.Context,
    month: str | None = typer.Option(
        None, "--month", help="Month label YYYY-MM; defaults to the current month."
    ),
    period: str | None = typer.Option(None, "--period", help="month, quarter or year."),
) -> None:
    """Show budgets against actual spending."""

    with _errors(ctx) as cli:
        if period is not None and period not in _BUDGET_PERIODS:
            raise CliError(
                f"--period must be one of {', '.join(_BUDGET_PERIODS)}",
                exit_code=EXIT_INVALID,
            )
        params: dict[str, Any] = {"month": month or date.today().strftime("%Y-%m")}
        if period is not None:
            params["period"] = period
        data = cli.client.request("GET", "/v1/budgets/status", params=params)
        if cli.json_output:
            emit_json(data)
            return
        render_table(
            "Budget status",
            ["Category", "Period", "Amount", "Spent", "Percent", "Alert"],
            [_budget_row(row) for row in data],
        )


# --- report and forecast ---------------------------------------------------


def report(
    ctx: typer.Context,
    month: str | None = typer.Option(None, "--month", help="Month label YYYY-MM."),
    currency: str | None = typer.Option(None, "--currency", help="ISO-4217 code."),
) -> None:
    """Summarize one month: totals, top movers and budgets."""

    with _errors(ctx) as cli:
        params: dict[str, Any] = {}
        if month is not None:
            params["month"] = month
        if currency is not None:
            params["currency"] = currency
        data = cli.client.request("GET", "/v1/reports/monthly", params=params)
        if cli.json_output:
            emit_json(data)
            return
        resolved = str(data.get("currency", ""))
        render_summary(
            [
                ("Income", format_money(int(data["income_minor"]), resolved)),
                ("Expenses", format_money(int(data["expenses_minor"]), resolved)),
                ("Net", format_money(int(data["net_minor"]), resolved)),
            ],
            title=f"Monthly report {data.get('month', '')} ({resolved})",
        )
        render_table(
            "Top categories",
            ["Category", "Amount"],
            [
                (str(row.get("name", "")), format_money(int(row["amount_minor"]), resolved))
                for row in data.get("top_categories") or []
            ],
        )
        render_table(
            "Top counterparties",
            ["Counterparty", "Amount"],
            [
                (
                    str(row.get("counterparty", "")),
                    format_money(int(row["amount_minor"]), resolved),
                )
                for row in data.get("top_counterparties") or []
            ],
        )
        subscription_summary = data.get("subscriptions") or {}
        typer.echo(
            f"Subscriptions: {subscription_summary.get('count', 0)} tracked, "
            f"{format_money(int(subscription_summary.get('monthly_minor', 0)), resolved)} "
            "per month"
        )
        render_table(
            "Budget variance",
            ["Category", "Period", "Amount", "Spent", "Percent", "Alert"],
            [_budget_row(row) for row in data.get("budget_variance") or []],
        )
        note = data.get("note")
        if note:
            typer.echo(f"Note: {note}")


def forecast(
    ctx: typer.Context,
    months: int = typer.Option(6, "--months", min=3, max=12, help="Months to project."),
    currency: str | None = typer.Option(None, "--currency", help="ISO-4217 code."),
) -> None:
    """Project cash flow and upcoming renewals."""

    with _errors(ctx) as cli:
        params: dict[str, Any] = {"months": months}
        if currency is not None:
            params["currency"] = currency
        data = cli.client.request("GET", "/v1/forecast", params=params)
        if cli.json_output:
            emit_json(data)
            return
        resolved = str(data.get("currency", ""))
        rows: list[tuple[str, ...]] = []
        for item in data.get("months") or []:
            renewals = ", ".join(
                str(renewal.get("merchant", "")) for renewal in item.get("renewals") or []
            )
            rows.append(
                (
                    str(item.get("month", "")),
                    format_money(int(item["expected_income_minor"]), resolved),
                    format_money(int(item["expected_expenses_minor"]), resolved),
                    format_money(int(item["expected_net_minor"]), resolved),
                    (
                        f"{format_money(int(item['lower_minor']), resolved)} to "
                        f"{format_money(int(item['upper_minor']), resolved)}"
                    ),
                    renewals,
                )
            )
        render_table(
            "Cash flow forecast",
            ["Month", "Income", "Expenses", "Net", "Range", "Renewals"],
            rows,
        )
        converted = int(data.get("converted_transactions") or 0)
        if converted:
            typer.echo(f"Converted {converted} transactions to {resolved} using FX rates.")


# --- fx rates --------------------------------------------------------------


def _format_rate_micros(rate_micros: int) -> str:
    """Render integer micros as an exact decimal without float arithmetic."""

    units, fraction = divmod(rate_micros, 1_000_000)
    if fraction == 0:
        return str(units)
    return f"{units}.{fraction:06d}".rstrip("0")


def _parse_rate_micros(value: str) -> int:
    text = value.strip()
    if not _RATE_PATTERN.fullmatch(text):
        raise CliError(
            "--rate must be a positive decimal number with at most 6 decimal places",
            exit_code=EXIT_INVALID,
        )
    whole, _, fraction = text.partition(".")
    units = int(whole) if whole else 0
    micros = units * 1_000_000 + (int(fraction.ljust(6, "0")) if fraction else 0)
    if micros <= 0:
        raise CliError("--rate must be greater than zero", exit_code=EXIT_INVALID)
    if micros > _MAX_INT64:
        raise CliError("--rate is too large", exit_code=EXIT_INVALID)
    return micros


def _parse_fx_date(value: str | None) -> str:
    if value is None:
        return date.today().isoformat()
    try:
        return date.fromisoformat(value).isoformat()
    except ValueError as exc:
        raise CliError(
            "--date must be an ISO date such as 2026-12-14", exit_code=EXIT_INVALID
        ) from exc


def list_fx_rates(ctx: typer.Context) -> None:
    """List stored FX rates."""

    with _errors(ctx) as cli:
        data = cli.client.request("GET", "/v1/fx-rates")
        if cli.json_output:
            emit_json(data)
            return
        rows = [
            (
                str(row.get("id", "")),
                str(row.get("from_currency", "")),
                str(row.get("to_currency", "")),
                str(row.get("rate_date", "")),
                _format_rate_micros(int(row["rate_micros"])),
            )
            for row in data
        ]
        render_table("FX rates", ["ID", "From", "To", "Date", "Rate"], rows)


def add_fx_rate(
    ctx: typer.Context,
    from_currency: str = typer.Argument(..., help="ISO-4217 code to convert from."),
    to_currency: str = typer.Argument(..., help="ISO-4217 code to convert to."),
    rate: str = typer.Option(
        ..., "--rate", help="Decimal rate: 1 FROM = RATE TO (at most 6 decimal places)."
    ),
    rate_date: str | None = typer.Option(
        None, "--date", help="Effective date YYYY-MM-DD; defaults to today."
    ),
) -> None:
    """Store an FX rate for a currency pair and date."""

    with _errors(ctx) as cli:
        rate_micros = _parse_rate_micros(rate)
        effective = _parse_fx_date(rate_date)
        data = cli.client.request(
            "POST",
            "/v1/fx-rates",
            json={
                "from_currency": from_currency,
                "to_currency": to_currency,
                "rate_date": effective,
                "rate_micros": rate_micros,
            },
        )
        if cli.json_output:
            emit_json(data)
            return
        stored_from = str(data.get("from_currency", from_currency))
        stored_to = str(data.get("to_currency", to_currency))
        stored_micros = int(data.get("rate_micros", rate_micros))
        typer.echo(
            f"FX rate stored: {stored_from} -> {stored_to} {_format_rate_micros(stored_micros)}"
        )
        typer.echo(f"ID: {data.get('id', '')}")


def remove_fx_rate(
    ctx: typer.Context,
    fx_rate_id: str = typer.Argument(..., help="FX rate id from 'fin fx list'."),
) -> None:
    """Delete a stored FX rate."""

    with _errors(ctx) as cli:
        cli.client.request("DELETE", f"/v1/fx-rates/{fx_rate_id}")
        if cli.json_output:
            emit_json({"ok": True})
            return
        typer.echo(f"FX rate {fx_rate_id} removed.")


# --- imports ---------------------------------------------------------------


def _import_mapping(
    *,
    delimiter: str,
    date_column: str,
    amount_column: str,
    counterparty_column: str | None,
    description_column: str | None,
    currency_column: str | None,
    external_id_column: str | None,
    date_format: str,
) -> dict[str, Any]:
    """Every key is always present; unused columns are None."""

    return {
        "delimiter": delimiter,
        "date_column": date_column,
        "amount_column": amount_column,
        "counterparty_column": counterparty_column,
        "description_column": description_column,
        "currency_column": currency_column,
        "external_id_column": external_id_column,
        "date_format": date_format,
    }


def _preview_import(cli: CliContext, path: Path, account: str, mapping: dict[str, Any]) -> Any:
    if path.suffix.lower() == ".pdf":
        try:
            raw = path.read_bytes()
        except OSError as exc:
            raise CliError(f"cannot read {path}: {exc}", exit_code=EXIT_INVALID) from exc
        return cli.client.request(
            "POST",
            "/v1/imports/preview-pdf",
            json={
                "account_id": account,
                "filename": path.name,
                "content_base64": base64.b64encode(raw).decode("ascii"),
                "mapping": mapping,
            },
        )
    try:
        content = path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as exc:
        raise CliError(f"cannot read {path}: {exc}", exit_code=EXIT_INVALID) from exc
    return cli.client.request(
        "POST",
        "/v1/imports/preview",
        json={
            "account_id": account,
            "filename": path.name,
            "content": content,
            "mapping": mapping,
        },
    )


def import_command(
    ctx: typer.Context,
    file: Path | None = typer.Argument(None, help="CSV or PDF statement to import."),
    account: str | None = typer.Option(None, "--account", help="Account id for the rows."),
    preview: bool = typer.Option(False, "--preview", help="Preview rows (the default)."),
    commit: bool = typer.Option(False, "--commit", help="Commit the rows after previewing."),
    import_id: str | None = typer.Option(
        None, "--import-id", help="Commit an existing preview by id instead of a file."
    ),
    delimiter: str = typer.Option(",", "--delimiter", help="CSV column delimiter."),
    date_column: str = typer.Option("date", "--date-column", help="CSV date column name."),
    amount_column: str = typer.Option("amount", "--amount-column", help="CSV amount column."),
    counterparty_column: str | None = typer.Option(
        None, "--counterparty-column", help="CSV counterparty column."
    ),
    description_column: str | None = typer.Option(
        None, "--description-column", help="CSV description column."
    ),
    currency_column: str | None = typer.Option(
        None, "--currency-column", help="CSV currency column."
    ),
    external_id_column: str | None = typer.Option(
        None, "--external-id-column", help="CSV external id column."
    ),
    date_format: str = typer.Option("%Y-%m-%d", "--date-format", help="strptime date format."),
) -> None:
    """Preview or commit a CSV or PDF bank statement."""

    with _errors(ctx) as cli:
        mapping = _import_mapping(
            delimiter=delimiter,
            date_column=date_column,
            amount_column=amount_column,
            counterparty_column=counterparty_column,
            description_column=description_column,
            currency_column=currency_column,
            external_id_column=external_id_column,
            date_format=date_format,
        )
        preview_data: Any = None
        commit_data: Any = None
        if import_id is not None:
            commit_data = cli.client.request("POST", f"/v1/imports/{import_id}/commit")
        else:
            if file is None:
                raise CliError(
                    "a CSV or PDF file is required unless --import-id is used",
                    exit_code=EXIT_INVALID,
                )
            if account is None:
                raise CliError("--account is required to import a file", exit_code=EXIT_INVALID)
            preview_data = _preview_import(cli, file, account, mapping)
            if commit:
                preview_id = str(preview_data["import_id"])
                commit_data = cli.client.request("POST", f"/v1/imports/{preview_id}/commit")
        if cli.json_output:
            if commit_data is not None:
                emit_json({"preview": preview_data, "commit": commit_data})
            else:
                emit_json(preview_data)
            return
        if preview_data is not None:
            typer.echo(f"Import: {preview_data['import_id']}")
            typer.echo(
                f"Rows ok: {preview_data['rows_ok']}, "
                f"rows error: {preview_data['rows_error']}, "
                f"duplicates: {preview_data['duplicates']}"
            )
        if commit_data is not None:
            typer.echo(
                f"Committed: created {commit_data['created']}, "
                f"skipped {commit_data['skipped']}, errors {commit_data['errors']}"
            )


# --- sync, providers, ask and MCP ------------------------------------------


def sync(ctx: typer.Context) -> None:
    """Summarize the server bootstrap snapshot."""

    with _errors(ctx) as cli:
        data = cli.client.request("GET", "/v1/sync/bootstrap")
        if cli.json_output:
            emit_json(data)
            return
        entries: list[tuple[str, Any]] = [
            ("Accounts", len(data.get("accounts") or [])),
            ("Categories", len(data.get("categories") or [])),
            ("Transactions", len(data.get("transactions") or [])),
            ("Subscriptions", len(data.get("subscriptions") or [])),
            ("Budgets", len(data.get("budgets") or [])),
            ("Goals", len(data.get("goals") or [])),
            ("FX rates", len(data.get("fx_rates") or [])),
            ("Last sequence", data.get("last_seq", 0)),
        ]
        render_summary(
            [(label, str(value)) for label, value in entries],
            title="Bootstrap snapshot",
        )


def _format_moment(value: Any) -> str:
    """Render an API timestamp for a table; '-' when the field is null."""

    if not value:
        return "-"
    return str(value).replace("T", " ")[:16]


def _provider_id_by_name(cli: CliContext, name: str) -> str:
    """Resolve the global --provider name to the configured provider id."""

    providers = cli.client.request("GET", "/v1/ai/providers")
    for row in providers:
        if str(row.get("provider", "")) == name:
            return str(row.get("id", ""))
    raise CliError(
        f"no AI provider named {name!r} is configured; run 'fin providers list'",
        exit_code=EXIT_AI_UNAVAILABLE,
    )


def list_providers(ctx: typer.Context) -> None:
    """List the configured AI providers; keys are never part of the payload."""

    with _errors(ctx) as cli:
        data = cli.client.request("GET", "/v1/ai/providers")
        if cli.json_output:
            emit_json(data)
            return
        rows = [
            (
                str(row.get("id", "")),
                str(row.get("provider", "")),
                str(row.get("model", "")),
                "yes" if row.get("enabled") else "no",
                _format_moment(row.get("last_used_at")),
                str(row.get("last_error") or "-"),
            )
            for row in data
        ]
        render_table(
            "AI providers",
            ["ID", "Provider", "Model", "Enabled", "Last used", "Last error"],
            rows,
        )


def add_provider(
    ctx: typer.Context,
    provider: str = typer.Argument(
        ..., help="Provider name: mock, openai, anthropic, gemini, openrouter, ..."
    ),
    model: str = typer.Option(..., "--model", help="Model name for this provider."),
    api_key: str | None = typer.Option(
        None,
        "--api-key",
        help="API key; prompted hidden when omitted. Not used by the mock provider.",
    ),
    base_url: str | None = typer.Option(None, "--base-url", help="Override the provider base URL."),
) -> None:
    """Store an AI provider configuration. The key is never printed."""

    with _errors(ctx) as cli:
        body: dict[str, Any] = {"provider": provider, "model": model}
        if provider != "mock":
            body["api_key"] = (
                api_key if api_key is not None else typer.prompt("API key", hide_input=True)
            )
        if base_url is not None:
            body["base_url"] = base_url
        data = cli.client.request("POST", "/v1/ai/providers", json=body)
        if cli.json_output:
            emit_json(data)
            return
        typer.echo(
            f"Provider stored: {data.get('provider', provider)} ({data.get('model', model)})"
        )
        typer.echo(f"ID: {data.get('id', '')}")


def test_provider(
    ctx: typer.Context,
    provider_id: str = typer.Argument(..., help="Provider id from 'fin providers list'."),
) -> None:
    """Probe one configured provider and print the result."""

    with _errors(ctx) as cli:
        data = cli.client.request("POST", f"/v1/ai/providers/{provider_id}/test")
        if cli.json_output:
            emit_json(data)
            return
        state = "ok" if data.get("ok") else "failed"
        typer.echo(f"{data.get('provider', '')} test: {state}")
        typer.echo(str(data.get("message", "")))


def remove_provider(
    ctx: typer.Context,
    provider_id: str = typer.Argument(..., help="Provider id from 'fin providers list'."),
) -> None:
    """Delete a provider configuration; adding it again restores it."""

    with _errors(ctx) as cli:
        cli.client.request("DELETE", f"/v1/ai/providers/{provider_id}")
        if cli.json_output:
            emit_json({"ok": True})
            return
        typer.echo(f"Provider {provider_id} removed.")


def ask(
    ctx: typer.Context,
    question: str = typer.Argument(..., help="Question for the assistant."),
) -> None:
    """Ask a question grounded in your Fin data, with citations."""

    with _errors(ctx) as cli:
        if cli.no_ai:
            raise CliError(
                "AI is disabled by --no-ai; unset the flag to use the AI gateway",
                exit_code=EXIT_AI_UNAVAILABLE,
            )
        body: dict[str, Any] = {"question": question}
        if cli.provider is not None:
            body["provider_id"] = _provider_id_by_name(cli, cli.provider)
        if cli.model is not None:
            body["model"] = cli.model
        data = cli.client.request("POST", "/v1/ai/ask", json=body)
        if cli.json_output:
            emit_json(data)
            return
        typer.echo(str(data.get("answer", "")))
        if data.get("insufficient_data"):
            typer.echo("Insufficient data: the answer could not be grounded in your records.")
        citations = data.get("citations") or {}
        aggregate_ids = [str(item) for item in citations.get("aggregate_ids") or []]
        cited = data.get("cited_transactions") or []
        if cited:
            render_table(
                "Cited transactions",
                ["ID", "Date", "Amount"],
                [
                    (
                        str(item.get("id", "")),
                        str(item.get("date", "")),
                        format_money(int(item["amount_minor"]), str(item.get("currency", ""))),
                    )
                    for item in cited
                ],
            )
        if aggregate_ids:
            typer.echo("Aggregate ids: " + ", ".join(aggregate_ids))
        typer.echo(f"Provider: {data.get('provider', '')} ({data.get('model', '')})")
        usage = data.get("usage") or {}
        if usage:
            typer.echo(
                f"Usage: {usage.get('total_tokens', 0)} tokens, "
                f"estimated cost {usage.get('estimated_cost_micros', 0)} micros"
            )
        typer.echo(f"Context: {data.get('context_summary', '')}")


def ocr(
    ctx: typer.Context,
    image: Path = typer.Argument(..., help="Receipt image file (JPEG, PNG or WebP)."),
) -> None:
    """Extract merchant, date, amount and currency from a receipt image."""

    with _errors(ctx) as cli:
        if cli.no_ai:
            raise CliError(
                "AI is disabled by --no-ai; unset the flag to use the AI gateway",
                exit_code=EXIT_AI_UNAVAILABLE,
            )
        try:
            raw = image.read_bytes()
        except OSError as exc:
            raise CliError(f"cannot read {image}: {exc}", exit_code=EXIT_INVALID) from exc
        body: dict[str, Any] = {"image_base64": base64.b64encode(raw).decode("ascii")}
        if cli.provider is not None:
            body["provider_id"] = _provider_id_by_name(cli, cli.provider)
        if cli.model is not None:
            body["model"] = cli.model
        data = cli.client.request("POST", "/v1/ai/ocr", json=body)
        if cli.json_output:
            emit_json(data)
            return
        typer.echo(f"Merchant: {data.get('merchant', '')}")
        typer.echo(f"Date: {data.get('date', '')}")
        amount = format_money(int(data.get("amount_minor", 0)), str(data.get("currency", "")))
        typer.echo(f"Amount: {amount}")
        typer.echo(f"Provider: {data.get('provider', '')} ({data.get('model', '')})")
        usage = data.get("usage") or {}
        if usage:
            typer.echo(
                f"Usage: {usage.get('total_tokens', 0)} tokens, "
                f"estimated cost {usage.get('estimated_cost_micros', 0)} micros"
            )


def categorize(
    ctx: typer.Context,
    transaction_id: str = typer.Argument(..., help="Transaction id to categorize."),
    apply: bool = typer.Option(False, "--apply", help="Write the suggested category."),
) -> None:
    """Suggest a category for one transaction, optionally applying it."""

    with _errors(ctx) as cli:
        data = cli.client.request(
            "POST",
            "/v1/ai/categorize",
            json={"transaction_id": transaction_id, "apply": apply},
        )
        if cli.json_output:
            emit_json(data)
            return
        category = data.get("category_name") or "No suggestion"
        typer.echo(
            f"Category: {category} ({data.get('source', 'none')}, {data.get('confidence', 0)}%)"
        )
        typer.echo("Applied." if data.get("applied") else "Not applied; pass --apply to write it.")


def mcp(
    ctx: typer.Context,
    allow_write: bool = typer.Option(
        False, "--allow-write", help="Expose the guarded write tools."
    ),
    yes: bool = typer.Option(False, "--yes", help="Skip the interactive write confirmation."),
) -> None:
    """Serve the MCP stdio proxy for the logged-in account."""

    with _errors(ctx) as cli:
        from fin_cli.mcp_server import serve

        serve(cli, allow_write=allow_write, assume_yes=yes)


# --- registration ----------------------------------------------------------


def register(app: typer.Typer) -> None:
    """Register every command and sub-app on the given root app."""

    app.command()(login)
    app.command()(logout)

    accounts = typer.Typer(help="Accounts and live balances.")
    accounts.command("list")(list_accounts)
    app.add_typer(accounts, name="accounts")

    transactions = typer.Typer(help="Transaction history.")
    transactions.command("list")(list_transactions)
    app.add_typer(transactions, name="transactions")

    app.command()(subscriptions)

    budget = typer.Typer(help="Budgets and their status.")
    budget.command("status")(budget_status)
    app.add_typer(budget, name="budget")

    fx = typer.Typer(help="FX rates for currency conversion.")
    fx.command("list")(list_fx_rates)
    fx.command("add")(add_fx_rate)
    fx.command("remove")(remove_fx_rate)
    app.add_typer(fx, name="fx")

    app.command()(report)
    app.command()(forecast)
    app.command("import")(import_command)
    app.command()(sync)

    providers = typer.Typer(help="AI providers.")
    providers.command("list")(list_providers)
    providers.command("add")(add_provider)
    providers.command("test")(test_provider)
    providers.command("remove")(remove_provider)
    app.add_typer(providers, name="providers")

    app.command()(ask)
    app.command()(ocr)
    app.command()(categorize)
    app.command()(mcp)
