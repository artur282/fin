"""Imports: CSV parsing rules, preview, commit, history and sync visibility."""

from __future__ import annotations

import asyncio
import hashlib
from typing import Any
from uuid import uuid4

import httpx
import pytest
from py_core.errors import AppError, ErrorCode

from fin_api.schemas import MAX_IMPORT_CONTENT_CHARS, ImportMapping
from fin_api.services.csv_import import parse_amount, parse_csv
from tests.helpers import auth_headers, create_account, create_transaction

THREE_ROWS = (
    "Date,Amount,Payee,Description\n"
    "2026-12-01,-12.50,Mercadona,Weekly groceries\n"
    '2026-12-02,"1.234,56",ACME,Salary\n'
    '2026-12-03,"(9,99)",Cafe,Coffee\n'
)


def _mapping(**overrides: Any) -> dict[str, Any]:
    mapping: dict[str, Any] = {
        "delimiter": ",",
        "date_column": "Date",
        "amount_column": "Amount",
        "description_column": "Description",
        "counterparty_column": "Payee",
        "date_format": "%Y-%m-%d",
    }
    mapping.update(overrides)
    return mapping


def _minimal_mapping(**overrides: Any) -> dict[str, Any]:
    mapping: dict[str, Any] = {"date_column": "Date", "amount_column": "Amount"}
    mapping.update(overrides)
    return mapping


def _preview_body(
    account_id: str, content: str, mapping: dict[str, Any] | None = None
) -> dict[str, Any]:
    return {
        "account_id": account_id,
        "filename": "statement.csv",
        "content": content,
        "mapping": mapping or _mapping(),
    }


async def _preview(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    account_id: str,
    content: str,
    mapping: dict[str, Any] | None = None,
) -> dict[str, Any]:
    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account_id, content, mapping),
        headers=headers,
    )
    assert response.status_code == 201, response.text
    return response.json()


async def _commit(
    client: httpx.AsyncClient, headers: dict[str, str], import_id: str
) -> dict[str, Any]:
    response = await client.post(f"/v1/imports/{import_id}/commit", headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def test_import_routes_require_authentication(client: httpx.AsyncClient) -> None:
    body = _preview_body("00000000-0000-0000-0000-000000000001", THREE_ROWS)
    import_id = "00000000-0000-0000-0000-000000000002"

    assert (await client.post("/v1/imports/preview", json=body)).status_code == 401
    assert (await client.get("/v1/imports")).status_code == 401
    assert (await client.get(f"/v1/imports/{import_id}")).status_code == 401
    assert (await client.post(f"/v1/imports/{import_id}/commit")).status_code == 401


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("12.50", 1250),
        ("-12.50", -1250),
        ("+3,20", 320),
        ("1.234,56", 123456),
        ("1,234.56", 123456),
        ("1 234,56", 123456),
        ("1\u00a0234,56", 123456),
        ("1,234", 123400),
        ("1,2", 120),
        (".50", 50),
        (",50", 50),
        ("(9,99)", -999),
        ("(1.234,56)", -123456),
        ("12", 1200),
    ],
)
def test_parse_amount_accepts_bank_formats(raw: str, expected: int) -> None:
    assert parse_amount(raw) == expected


@pytest.mark.parametrize(
    "raw", ["", "   ", "abc", "0", "0.00", "(0,00)", "$12.50", "12.345", "(12,50", ")", "1e5"]
)
def test_parse_amount_rejects_invalid_values(raw: str) -> None:
    with pytest.raises(ValueError):
        parse_amount(raw)


def test_parse_csv_strips_bom_honors_delimiter_and_enforces_size_limit() -> None:
    mapping = ImportMapping(date_column="Date", amount_column="Amount")

    rows = parse_csv("\ufeffDate,Amount\n2026-12-01,-1.00\n", mapping, "EUR")
    assert len(rows) == 1
    assert rows[0].date is not None
    assert rows[0].date.isoformat() == "2026-12-01"
    assert rows[0].amount_minor == -100
    assert rows[0].error is None

    semicolons = ImportMapping(date_column="Date", amount_column="Amount", delimiter=";")
    rows = parse_csv("Date;Amount\n2026-12-01;1.234,56\n", semicolons, "EUR")
    assert len(rows) == 1
    assert rows[0].amount_minor == 123456
    assert rows[0].error is None

    with pytest.raises(AppError) as excinfo:
        parse_csv("x" * (10 * 1024 * 1024 + 1), mapping, "EUR")
    assert excinfo.value.code is ErrorCode.INVALID_INPUT
    assert excinfo.value.message == "import is too large"


async def test_preview_and_commit_creates_transactions(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    preview = await _preview(client, headers, account["id"], THREE_ROWS)
    assert preview["rows_ok"] == 3
    assert preview["rows_error"] == 0
    assert preview["duplicates"] == 0
    parsed = [
        (row["date"], row["amount_minor"], row["currency"], row["counterparty"])
        for row in preview["rows"]
    ]
    assert parsed == [
        ("2026-12-01", -1250, "EUR", "Mercadona"),
        ("2026-12-02", 123456, "EUR", "ACME"),
        ("2026-12-03", -999, "EUR", "Cafe"),
    ]
    assert [row["error"] for row in preview["rows"]] == [None, None, None]
    assert [row["duplicate"] for row in preview["rows"]] == [False, False, False]
    expected_external_id = hashlib.sha256(
        b"2026-12-01|-1250|Weekly groceries|Mercadona"
    ).hexdigest()[:32]
    assert preview["rows"][0]["external_id"] == expected_external_id

    committed = await _commit(client, headers, preview["import_id"])
    assert committed == {
        "import_id": preview["import_id"],
        "created": 3,
        "skipped": 0,
        "errors": 0,
        "status": "committed",
    }

    response = await client.get("/v1/transactions", headers=headers)
    items = response.json()["items"]
    assert len(items) == 3
    assert {item["external_id"] for item in items} == {
        row["external_id"] for row in preview["rows"]
    }
    assert all(item["source"] == "import" for item in items)
    assert all(item["account_id"] == account["id"] for item in items)

    response = await client.get("/v1/sync/pull", headers=headers)
    transaction_changes = [
        change for change in response.json()["changes"] if change["entity"] == "transaction"
    ]
    assert len(transaction_changes) == 3
    assert {change["entity_id"] for change in transaction_changes} == {item["id"] for item in items}
    assert all(change["payload"]["source"] == "import" for change in transaction_changes)

    recommitted = await _commit(client, headers, preview["import_id"])
    assert recommitted == {
        "import_id": preview["import_id"],
        "created": 0,
        "skipped": 3,
        "errors": 0,
        "status": "committed",
    }
    response = await client.get("/v1/transactions", headers=headers)
    assert len(response.json()["items"]) == 3


async def test_import_history_lists_newest_first_without_content(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    first = await _preview(
        client, headers, account["id"], "Date,Amount\n2026-12-01,-1.00\n", _minimal_mapping()
    )
    second = await _preview(
        client, headers, account["id"], "Date,Amount\n2026-12-02,-2.00\n", _minimal_mapping()
    )

    response = await client.get("/v1/imports", headers=headers)
    assert response.status_code == 200, response.text
    history = response.json()
    assert [item["id"] for item in history] == [second["import_id"], first["import_id"]]
    assert all("content" not in item and "mapping" not in item for item in history)

    response = await client.get(f"/v1/imports/{first['import_id']}", headers=headers)
    assert response.status_code == 200, response.text
    detail = response.json()
    assert detail["filename"] == "statement.csv"
    assert detail["status"] == "previewed"
    assert detail["rows_ok"] == 1
    assert detail["rows_error"] == 0
    assert detail["committed_at"] is None
    assert "content" not in detail
    assert detail["source_format"] == "csv"
    assert detail["file_hash"] == hashlib.sha256(b"Date,Amount\n2026-12-01,-1.00\n").hexdigest()

    response = await client.get(f"/v1/imports/{uuid4()}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


async def test_duplicate_external_id_in_file_is_skipped(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = (
        "Date,Amount,Payee,Description,Ref\n"
        "2026-12-01,-5.00,Cafe,Coffee,R1\n"
        "2026-12-01,-5.00,Cafe,Coffee,R1\n"
        "2026-12-02,-6.00,Cafe,Tea,R2\n"
    )
    preview = await _preview(
        client, headers, account["id"], content, _mapping(external_id_column="Ref")
    )
    assert preview["rows_ok"] == 3
    assert preview["duplicates"] == 1
    assert [row["duplicate"] for row in preview["rows"]] == [False, True, False]

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (2, 1, 0)

    replayed = await _commit(client, headers, preview["import_id"])
    assert replayed == {
        "import_id": preview["import_id"],
        "created": 0,
        "skipped": 3,
        "errors": 0,
        "status": "committed",
    }

    response = await client.get("/v1/transactions", headers=headers)
    external_ids = sorted(item["external_id"] for item in response.json()["items"])
    assert external_ids == ["R1", "R2"]


async def test_existing_transaction_external_id_is_flagged_and_skipped(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(client, headers, account["id"], external_id="bank-ref-1")
    content = (
        "Date,Amount,Payee,Description,Ref\n"
        "2026-12-01,-7.50,Gym,Membership,bank-ref-1\n"
        "2026-12-02,-2.00,Cafe,Coffee,bank-ref-2\n"
    )
    preview = await _preview(
        client, headers, account["id"], content, _mapping(external_id_column="Ref")
    )
    assert preview["duplicates"] == 1
    assert [row["duplicate"] for row in preview["rows"]] == [True, False]
    assert preview["rows_ok"] == 2

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (1, 1, 0)

    response = await client.get("/v1/transactions", headers=headers)
    assert len(response.json()["items"]) == 2


async def test_soft_deleted_transaction_does_not_block_import(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    previous = await create_transaction(client, headers, account["id"], external_id="bank-ref-9")
    assert (
        await client.delete(f"/v1/transactions/{previous['id']}", headers=headers)
    ).status_code == 204

    content = "Date,Amount,Payee,Description,Ref\n2026-12-01,-4.00,Cafe,Coffee,bank-ref-9\n"
    preview = await _preview(
        client, headers, account["id"], content, _mapping(external_id_column="Ref")
    )
    assert preview["duplicates"] == 0
    assert preview["rows"][0]["duplicate"] is False

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (1, 0, 0)


async def test_row_errors_do_not_block_valid_rows(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = (
        "Date,Amount,Payee,Description\n"
        "not-a-date,-10.00,Cafe,Coffee\n"
        "2026-12-02,abc,Cafe,Coffee\n"
        "2026-12-03,-3.50,Cafe,Snack\n"
    )
    preview = await _preview(client, headers, account["id"], content)
    assert preview["rows_ok"] == 1
    assert preview["rows_error"] == 2
    bad_date, bad_amount, good = preview["rows"]
    assert bad_date["row_index"] == 1
    assert bad_date["date"] is None
    assert "does not match format" in bad_date["error"]
    assert bad_amount["row_index"] == 2
    assert bad_amount["date"] == "2026-12-02"
    assert bad_amount["amount_minor"] is None
    assert "invalid amount" in bad_amount["error"]
    assert good["row_index"] == 3
    assert good["error"] is None
    assert good["amount_minor"] == -350

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (1, 0, 2)

    response = await client.get("/v1/transactions", headers=headers)
    assert [item["amount_minor"] for item in response.json()["items"]] == [-350]


async def test_missing_mapped_column_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account["id"], "Date,Amount\n2026-12-01,-1.00\n"),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "CSV is missing required columns"
    assert error["details"]["missing"] == ["Description", "Payee"]


async def test_imports_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    owner = await auth_headers(client, email="owner@example.com")
    account = await create_account(client, owner)
    preview = await _preview(
        client, owner, account["id"], "Date,Amount\n2026-12-01,-1.00\n", _minimal_mapping()
    )
    stranger = await auth_headers(client, email="stranger@example.com")

    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account["id"], "Date,Amount\n2026-12-01,-1.00\n", _minimal_mapping()),
        headers=stranger,
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.get(f"/v1/imports/{preview['import_id']}", headers=stranger)
    assert response.status_code == 404
    response = await client.post(f"/v1/imports/{preview['import_id']}/commit", headers=stranger)
    assert response.status_code == 404
    assert (await client.get("/v1/imports", headers=stranger)).json() == []


async def test_row_count_limit_is_5000(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    rows = "".join(f"2026-12-01,-{index + 1}.00\n" for index in range(5001))

    accepted = await _preview(
        client,
        headers,
        account["id"],
        "Date,Amount\n" + rows[: -len("2026-12-01,-5001.00\n")],
        _minimal_mapping(),
    )
    assert accepted["rows_ok"] == 5000
    assert accepted["rows_error"] == 0

    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account["id"], "Date,Amount\n" + rows, _minimal_mapping()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["message"] == "import is too large"
    assert error["details"]["rows"] == 5001
    assert len((await client.get("/v1/imports", headers=headers)).json()) == 1


async def test_overlong_fields_are_row_errors(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    long_payee = "P" * 161
    content = (
        "Date,Amount,Payee,Reference\n"
        f"2026-12-01,-1.00,{long_payee},ok\n"
        f"2026-12-02,-2.00,Cafe,{'R' * 161}\n"
        "2026-12-03,-3.00,Shop,short\n"
    )

    preview = await _preview(
        client,
        headers,
        account["id"],
        content,
        _minimal_mapping(counterparty_column="Payee", external_id_column="Reference"),
    )
    assert preview["rows_ok"] == 1
    assert preview["rows_error"] == 2
    assert "counterparty" in preview["rows"][0]["error"]
    assert "external_id" in preview["rows"][1]["error"]
    assert preview["rows"][2]["error"] is None


async def test_malformed_csv_quoting_is_typed_invalid_input(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    malformed_cases = (
        'Date,Amount\n"2026-12-01,-1.00\n',
        'Date,Amount\n2026-12-01,"-1.00"x\n',
    )

    for content in malformed_cases:
        response = await client.post(
            "/v1/imports/preview",
            json=_preview_body(account["id"], content, _minimal_mapping()),
            headers=headers,
        )
        assert response.status_code == 400, response.text
        error = response.json()["error"]
        assert error["code"] == "invalid_input"
        assert error["message"] == "CSV is malformed"
        assert error["details"]["reason"] == "malformed_csv"

    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_oversized_csv_field_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = "Date,Amount\n2026-12-01," + ("1" * 200_000) + "\n"

    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account["id"], content, _minimal_mapping()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "CSV field is too large"
    assert error["details"]["reason"] == "field_too_large"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_csv_content_over_schema_cap_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = "x" * (MAX_IMPORT_CONTENT_CHARS + 1)

    response = await client.post(
        "/v1/imports/preview",
        json=_preview_body(account["id"], content, _minimal_mapping()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "request validation failed"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_concurrent_commits_create_rows_once_and_replay(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = "Date,Amount\n2026-12-01,-1.00\n2026-12-02,-2.00\n"
    preview = await _preview(client, headers, account["id"], content, _minimal_mapping())

    responses = await asyncio.gather(
        client.post(f"/v1/imports/{preview['import_id']}/commit", headers=headers),
        client.post(f"/v1/imports/{preview['import_id']}/commit", headers=headers),
    )
    assert [response.status_code for response in responses] == [200, 200]
    bodies = [response.json() for response in responses]
    assert sorted((body["created"], body["skipped"], body["errors"]) for body in bodies) == [
        (0, 2, 0),
        (2, 0, 0),
    ]

    response = await client.get("/v1/transactions", headers=headers)
    assert len(response.json()["items"]) == 2


async def test_out_of_range_amount_is_a_row_error(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = "Date,Amount\n2026-12-01,99999999999999999999\n2026-12-02,-2.00\n"

    preview = await _preview(client, headers, account["id"], content, _minimal_mapping())
    assert preview["rows_ok"] == 1
    assert preview["rows_error"] == 1
    assert "out of range" in preview["rows"][0]["error"]

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (1, 0, 1)


async def test_currency_mismatch_is_a_row_error(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, currency="EUR")
    content = (
        "Date,Amount,Currency\n2026-12-01,-1.00,usd\n2026-12-02,-2.00,EUR\n2026-12-03,-3.00,\n"
    )
    preview = await _preview(
        client, headers, account["id"], content, _minimal_mapping(currency_column="Currency")
    )
    assert preview["rows_ok"] == 2
    assert preview["rows_error"] == 1
    foreign, domestic, blank = preview["rows"]
    assert foreign["currency"] == "USD"
    assert foreign["error"] is not None
    assert "currency" in foreign["error"]
    assert domestic["currency"] == "EUR"
    assert domestic["error"] is None
    assert blank["currency"] == "EUR"
    assert blank["error"] is None

    committed = await _commit(client, headers, preview["import_id"])
    assert (committed["created"], committed["skipped"], committed["errors"]) == (2, 0, 1)
