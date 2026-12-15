# Fin MCP server

`fin mcp` exposes Fin over the Model Context Protocol using newline-delimited
JSON-RPC on stdio. It reuses the CLI session, so start by running `fin login`.

```bash
fin mcp                 # read tools only
fin mcp --allow-write   # asks for confirmation, then enables write tools
fin mcp --allow-write --yes   # automation, no prompt
```

stdout is reserved for JSON-RPC; diagnostics go to stderr.

## Tools

| Tool | Type | Input | Output |
|---|---|---|---|
| `list_accounts` | read | `{}` | `{"accounts": [{account_id, name, currency, balance_minor}]}` |
| `query_transactions` | read | `{account_id?, from?, to?, q?, limit?, cursor?}` | the transaction page |
| `list_subscriptions` | read | `{status?, renewing_days?}` | `{"subscriptions": [...]}` |
| `budget_status` | read | `{month?, period?}` | `{"budgets": [...]}` |
| `forecast_cashflow` | read | `{months?, currency?}` | the forecast response |
| `categorize_transaction` | write | `{transaction_id, category_id}` | `{"transaction": {...}}` |
| `add_transaction` | write | `{account_id, date, amount_minor, currency, counterparty?, description?, category_id?}` | `{"transaction": {...}}` |

Every tool publishes a JSON Schema object, a description and at least one valid
example in `tools/list`. `forecast_cashflow` accepts an ISO-4217 `currency`
and, when matching FX rates exist, converts foreign rows and returns
`converted_transactions`, `excluded_transactions` and `applied_rates`.
There is no FX-rate CRUD or OCR tool in the MCP surface; use the CLI or API
for those.

## Write safety

The registry refuses every write tool unless the server starts with
`--allow-write`. With it, the CLI asks:

```text
MCP write tools can change your data. Continue? [y/N]
```

Declining exits with code 2 and never starts the server. `--yes` skips the
prompt for automation; use it only with a trusted client. No tool exports the
full database: `query_transactions` is paginated.

## Protocol examples

Initialize:

```json
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"demo","version":"1"}}}
```

List tools:

```json
{"jsonrpc":"2.0","id":2,"method":"tools/list"}
```

Call a read tool:

```json
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"budget_status","arguments":{"month":"2026-12"}}}
```

Call a write tool (requires `--allow-write`):

```json
{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"add_transaction","arguments":{"account_id":"...","date":"2026-12-11","amount_minor":-1250,"currency":"EUR","counterparty":"Cafe"}}}
```

## Authentication

The stdio proxy inherits the CLI session (keyring or `FIN_CLI_REFRESH_TOKEN`).
There is no hosted transport and no long-lived token in tool arguments. The
server never prints tokens, and API errors are returned as MCP tool errors with
`isError: true`.
