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
| `--provider` | AI provider name for `fin ask`; resolved to the configured provider id. |
| `--model` | AI model override for `fin ask`. |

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
| `fin providers list` | Configured AI providers with ids, models, enabled state and last error. |
| `fin providers add PROVIDER --model MODEL [--api-key KEY] [--base-url URL]` | Store a provider configuration. The key is prompted hidden when omitted and is never printed; `mock` needs no key. |
| `fin providers test ID` | Probe one provider and print the result. |
| `fin providers remove ID` | Delete a provider configuration (no confirmation prompt; adding it again restores it). |
| `fin ask QUESTION` | Ask a question grounded in your data; shows citations, provider/model and the context summary. |
| `fin categorize TRANSACTION_ID [--apply]` | Suggest a category from history, description or AI; `--apply` writes it. |
| `fin mcp [--allow-write] [--yes]` | Start the MCP stdio server. |

### AI gateway

`fin ask` and `fin categorize` call the server-side AI gateway. The API builds a
bounded context from your real data; the model never writes SQL. Answers cite
transaction ids and aggregate ids, and an answer the context cannot support is
marked "Insufficient data". `--no-ai` and a missing provider both exit 3.

Provider keys are encrypted by the API with `FIN_MASTER_KEY`. The CLI sends a key
only when adding or rotating a provider (prompted hidden when `--api-key` is
omitted) and never prints it. `--json` returns the raw payload, which never
contains a key either.

```bash
fin providers add mock --model mock-1
fin --provider mock ask "how much did I spend?"
fin categorize <transaction-id>
fin categorize <transaction-id> --apply
```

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
