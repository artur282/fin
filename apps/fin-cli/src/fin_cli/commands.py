"""The Fin command surface: auth, accounts, transactions and reports."""

from __future__ import annotations

import base64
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
        _report_error(
            cli,
            exc.message,
            exit_code=exc.exit_code,
            code=exc.code,
            status=exc.status,
            request_id=exc.request_id,
            details=exc.details,
        )
        raise typer.Exit(exc.exit_code) from exc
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
            ("Last sequence", data.get("last_seq", 0)),
        ]
        render_summary(
            [(label, str(value)) for label, value in entries],
            title="Bootstrap snapshot",
        )


def list_providers(ctx: typer.Context) -> None:
    """List configured AI providers (none until the gateway ships)."""

    with _errors(ctx) as cli:
        if cli.json_output:
            emit_json({"providers": []})
            return
        typer.echo("No providers configured; the AI gateway is not implemented yet.")


def add_provider(
    ctx: typer.Context,
    name: str = typer.Argument(..., help="Provider name, for example openai."),
) -> None:
    """Configure an AI provider; unavailable until issue #17 ships."""

    with _errors(ctx):
        raise CliError(
            f"cannot add provider {name!r}: the AI gateway is not available yet (issue #17)",
            exit_code=EXIT_AI_UNAVAILABLE,
        )


def ask(
    ctx: typer.Context,
    question: str = typer.Argument(..., help="Question for the assistant."),
) -> None:
    """Ask a natural-language finance question; unavailable until issue #17 ships."""

    with _errors(ctx):
        raise CliError(
            "the AI gateway is not available yet (issue #17)",
            exit_code=EXIT_AI_UNAVAILABLE,
        )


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

    app.command()(report)
    app.command()(forecast)
    app.command("import")(import_command)
    app.command()(sync)

    providers = typer.Typer(help="AI providers.")
    providers.command("list")(list_providers)
    providers.command("add")(add_provider)
    app.add_typer(providers, name="providers")

    app.command()(ask)
    app.command()(mcp)
