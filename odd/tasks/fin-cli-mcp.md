# fin-cli-mcp

Objective: implement milestone M8 from `docs/plans/02-fin.md` §10-11 and `docs/plans/00-shared-platform.md` §5-6 — a `fin` CLI that authenticates against the API and a stdio MCP proxy with read tools and guarded write tools. Branch: `main`. Runner: `uv run pytest -q`, `uv run ruff check .`, `uv run ruff format --check .`, `uv run mypy src` in `apps/fin-cli`.

## Specs

S1. Foundation. `apps/fin-cli` is a Typer app (`fin`) with global `--json`, `--api-url`, `--no-ai`, `--provider` and `--model`. `ApiClient` wraps httpx, attaches the access token, refreshes once on 401 and rotates the stored refresh token. Tokens live in the OS keyring (`fin-cli` service) with a `FIN_CLI_*` environment fallback for CI; they are never printed. Exit codes: 0 success, 2 invalid input/declined confirmation, 3 AI unavailable, 4 sync conflict, 5 auth/network/server. `--json` prints the raw API JSON without tokens.

S2. Commands. `login` (prompts for email/password, stores the session), `logout` (revokes the device and clears the local session), `accounts list` (with live balances from `GET /v1/accounts/balances`), `transactions list` (filters, limit, cursor), `subscriptions` (status, `--renewing 30d`), `budget status` (month, period), `report` (month, currency), `forecast` (months, currency), `import` (CSV or PDF, preview/commit, mapping flags, `--import-id`), `sync` (bootstrap summary), `providers` (list empty; add returns 3 until #17), `ask` (returns 3 until #17) and `mcp`. Human output uses Rich tables; JSON is stable for scripts. Errors print a short message and the matching exit code.

S3. MCP. `fin mcp [--allow-write] [--yes]` serves newline-delimited JSON-RPC over stdio via `py_core.mcp.stdio`. Tools: read `list_accounts`, `query_transactions`, `list_subscriptions`, `budget_status`, `forecast_cashflow`; write `categorize_transaction`, `add_transaction`. Every tool has a JSON Schema object, a description and at least one example. Write tools are refused by the registry unless the server starts with `--allow-write`; the CLI asks for an interactive confirmation first (`--yes` skips it for automation). Handlers call the same `ApiClient`, so domain rules stay in the API.

S4. Quality and docs. Tests cover auth/token rotation, the API client, every command's happy path and error exit codes, the MCP schemas, the read/write gate and tool calls against a mock transport. `make check` includes `cli-check`; CI gains a CLI job. `docs/cli.md` and `docs/mcp.md` describe commands, exit codes and tool schemas; root README, ROADMAP and the plan status reflect the real state. No secret or token is ever committed or printed.

## Assumptions

- A1: The CLI is a stateless API client; it has no local database or outbox. `fin sync` reports the bootstrap snapshot instead of syncing a local store.
- A2: `ask` and `providers add` depend on the AI gateway (#17); they return exit code 3 with a clear message until it exists.
- A3: Tokens use the OS keyring; `FIN_CLI_REFRESH_TOKEN` and `FIN_CLI_API_URL` are the CI fallback.
- A4: MCP write confirmation happens at server startup, never inside a JSON-RPC request, so the protocol stays valid.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | package, config/auth/client/context, 13 tests, balances endpoint |
| T2 | S2 | delegated | done | 33 tests; commands.py, render.py, test_commands.py |
| T3 | S3 | delegated | done | 19 tests, commit bcaedbb |
| T4 | S4 | inline | done | Makefile/CI/docs/README; full check green; CI 48794625022 success; commits 6e66ec3/ef87936/2176601 |

## Log

L1 (user, verbatim): "Continúa"

L2: Decision — implement #18 (CLI + MCP) after closing the import plan with PDF. Foundation added `GET /v1/accounts/balances` (AccountBalanceOut) and `examples` in py-core's MCP `specs()` (mirrored to RentaSegura). Two workers run in parallel on disjoint files.

L3: T3 complete and spot-checked by the parent (19 tests green). `build_registry` exposes the five read and two guarded write tools with JSON Schemas and examples; `serve` confirms the write gate on stderr so stdout stays pure JSON-RPC; API and network failures become ToolErrors. Commit pending with the CLI commands.

L4: CLI end-to-end against the real API and fin_dev: login stored the keyring session, accounts showed live balances, transactions paginated with a cursor, subscriptions listed, report/forecast rendered, sync counted 43 transactions / 65 changes. JSON output contained no tokens. Exit codes: ask/providers add -> 3, month 9999-12 -> 2 with the error envelope. CSV and PDF imports previewed and committed one row each. MCP E2E: 7 tools with examples, list_accounts read, add_transaction refused without --allow-write and created with --allow-write --yes; the transaction appeared in the CLI list.

L5: Full check green: 60 py-core + 160 API + 65 CLI + 65 web tests, ruff/format/mypy strict, CLI wheel builds. Logout revoked the device and cleared the keyring session.

L6: Pushed 2f4d604..2176601 and CI run 48794625022 passed every job, including the new Fin CLI lint/type/test/build job. The AGENTS update removed the RentaSegura mirroring rule and that repository no longer exists; the shared core now lives only in Fin, so no mirror action is needed.
