# Fin CLI

`fin` is the authenticated command-line client for Fin. It calls the same HTTP
API as the web app, so validation, permissions and the change log stay
server-side.

## Install and run

```bash
cd apps/fin-cli
uv sync --extra dev
uv run fin --help
```

Or install the console script: `uv tool install --editable .`.

## Login and sessions

```bash
fin login --api-url https://fin.example.com
```

The command prompts for the email and password (never echoed). The refresh token
is stored in the OS keyring under the `fin-cli` service; the access token is
cached with its expiry and rotated automatically. The API rotates the refresh
token on every refresh, and the CLI replaces the stored value.

For CI, set `FIN_CLI_API_URL` and `FIN_CLI_REFRESH_TOKEN` instead of using the
keyring. Tokens are never printed, including with `--json`.

`fin logout` revokes the current device and clears the local session.

## Global options

| Option | Meaning |
|---|---|
| `--json` | Print the raw API JSON (stable for scripts). Never includes tokens. |
| `--api-url` | API base URL; overrides the saved URL and `FIN_CLI_API_URL`. |
| `--no-ai` | Never call an AI provider. The deterministic commands are unaffected. |
| `--provider` | AI provider name, reserved for the AI gateway (#17). |
| `--model` | AI model name, reserved for the AI gateway (#17). |

## Commands

| Command | What it does |
|---|---|
| `fin accounts list [--include-archived]` | Accounts with live balances from `GET /v1/accounts/balances`. |
| `fin transactions list [--account] [--from] [--to] [--q] [--limit] [--cursor]` | Cursor-paginated transactions. |
| `fin subscriptions [--status] [--renewing 30d]` | Detected and confirmed subscriptions. |
| `fin budget status [--month YYYY-MM] [--period]` | Budget vs actual, alerts and remaining amounts. |
| `fin report [--month YYYY-MM] [--currency]` | Monthly income, expenses, net, top categories/counterparties. |
| `fin forecast [--months 3..12] [--currency]` | Cashflow projection with the observed range. |
| `fin import FILE --account ID [--preview] [--commit]` | CSV or PDF preview/commit with mapping flags. |
| `fin import --import-id ID --commit` | Commit an existing preview. |
| `fin sync` | Bootstrap snapshot counts and `last_seq` (the CLI is stateless). |
| `fin providers list` | Configured AI providers (none until #17). |
| `fin ask QUESTION` | Exit 3 until the AI gateway exists. |
| `fin mcp [--allow-write] [--yes]` | Start the MCP stdio server. |

### Import mapping

```bash
fin import statement.csv --account <id> --preview \
  --delimiter "," --date-column Date --amount-column Amount \
  --counterparty-column Payee --date-format "%Y-%m-%d"
```

PDFs use the same command: the suffix selects `POST /v1/imports/preview-pdf` and
the file is sent as base64. Scanned PDFs return a clear error because v1 has no
OCR.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | success |
| 2 | invalid input, validation error or a declined confirmation |
| 3 | AI unavailable |
| 4 | sync conflict |
| 5 | authentication, network or server error |

In human mode errors go to stderr. With `--json`, errors are printed as
`{"error": {"code": "...", "message": "..."}}` on stdout and the process exits
with the same code.

## Examples

```bash
fin --json accounts list | jq '.[].balance_minor'
fin report --month 2026-11
fin forecast --months 6
fin subscriptions --renewing 14d
fin import statement.pdf --account "$ACCOUNT" --commit
```

`fin` never stores financial data locally; every read and write goes through the
API and the user's server remains the source of truth.
