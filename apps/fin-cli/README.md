# Fin CLI

Authenticated command-line client and MCP stdio proxy for Fin. It talks to the
same API as the web app; it does not duplicate domain logic.

## Install

```bash
cd apps/fin-cli
uv sync --extra dev
uv run fin --help
```

## Login

```bash
uv run fin login --api-url http://127.0.0.1:8000
```

The refresh token is stored in the OS keyring under the `fin-cli` service. The
access token is cached with its expiry and rotated automatically. For CI, set
`FIN_CLI_REFRESH_TOKEN` and optionally `FIN_CLI_API_URL`; tokens are never
printed.

## Commands

```bash
fin accounts list
fin transactions list --limit 20
fin subscriptions --renewing 30d
fin budget status --month 2026-12
fin report --month 2026-12 --currency EUR
fin forecast --months 6 --currency USD
fin fx list
fin fx add USD EUR --rate 1.085 --date 2026-12-14
fin fx remove <id>
fin import statement.csv --account <id> --preview
fin import statement.csv --account <id> --commit
fin import --import-id <id> --commit
fin sync
fin mcp --allow-write
fin providers list
fin providers add openai --model gpt-4.1-mini
fin providers test <id>
fin providers remove <id>
fin ask "how much did I spend?"
fin categorize <transaction-id> --apply
```

Every command accepts `--json`. The global flags are `--api-url`, `--no-ai`,
`--provider` and `--model`.

AI is optional. `fin ask` and `fin categorize` need a configured provider;
`--no-ai`, a missing provider or an exceeded API cost cap exits 3. `fin ask` prints
the token usage and estimated cost in micros returned by the API. Provider keys are
prompted hidden when `--api-key` is omitted and are never printed, including with
`--json`.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | success |
| 2 | invalid input or a declined confirmation |
| 3 | AI unavailable |
| 4 | sync conflict |
| 5 | authentication, network or server error |

## MCP

`fin mcp` serves the read tools over stdio. Write tools are registered but
refused unless the server starts with `--allow-write`; the CLI asks for an
interactive confirmation first (use `--yes` in automation).

See [`docs/mcp.md`](../../docs/mcp.md) for the tool schemas.
