# Fin API

FastAPI service for Fin: authentication, accounts, categories, transactions,
server-authoritative sync, subscriptions, budgets, goals, FX rates, monthly reports,
cashflow forecast and CSV imports. Money is stored as integer minor units plus an
ISO-4217 currency; every mutation is appended to a change log so devices can pull
changes with a monotonic cursor.

## Status

Phase 1 in progress. See the root [`ROADMAP.md`](../../ROADMAP.md) for the honest state.

## Local development

```bash
# from the repository root
make db-up          # disposable PostgreSQL 16 on 127.0.0.1:55432
make api-install
make api-check
```

Run the service:

```bash
cd apps/fin-api
uv run fin-api migrate
uv run fin-api seed           # optional demo data (demo@example.com / demo-password-123)
uv run fin-api serve          # http://127.0.0.1:8000/docs
```

## Environment

```text
FIN_DATABASE_URL=postgresql+asyncpg://fin:fin@127.0.0.1:55432/fin
FIN_JWT_SECRET=<at least 32 random characters>
FIN_SINGLE_USER=1
FIN_BASE_CURRENCY=EUR
FIN_CORS_ORIGINS=["http://localhost:5173"]
FIN_MASTER_KEY=<base64 32 bytes>        # encrypts ai_providers.secret
FIN_AI_MAX_COST_MICROS_PER_REQUEST=0    # 0 disables the per-request cap
FIN_AI_DAILY_COST_CAP_MICROS=0          # 0 disables the per-user UTC daily cap
FIN_AI_PRICING={"openai":{"gpt-4.1-mini":{"input_micros_per_million":400000,"output_micros_per_million":1600000}}}
FIN_RATE_LIMIT_ENABLED=true                 # disabled by default when FIN_ENVIRONMENT=test
FIN_RATE_LIMIT_WINDOW_SECONDS=60
FIN_RATE_LIMIT_AUTH_REQUESTS=20
FIN_RATE_LIMIT_BUCKETS={"login":10}         # optional per-route overrides
FIN_MAILER_BACKEND=console                  # console (dev sink) or smtp
FIN_MAIL_FROM="Fin <no-reply@example.com>"
FIN_SMTP_HOST=smtp.example.com
FIN_SMTP_PORT=587
FIN_SMTP_USERNAME=
FIN_SMTP_PASSWORD=
FIN_SMTP_STARTTLS=true
FIN_WEB_BASE_URL=http://localhost:5173
FIN_EMAIL_VERIFICATION_REQUIRED=false
FIN_EMAIL_VERIFICATION_TOKEN_MINUTES=1440
FIN_PASSWORD_RESET_TOKEN_MINUTES=30
```

`FIN_JWT_SECRET` is mandatory and must not use the development default in production.
AI cost caps and pricing are in integer micros; see [`docs/ai.md`](../../docs/ai.md).
To rotate the master key, export the current key as `FIN_MASTER_KEY` and the new
key as `FIN_MASTER_KEY_NEW` (or pass other variable names via `--old-env` and
`--new-env`), then run:

```bash
uv run fin-api rotate-master-key
```

The command re-encrypts every stored provider secret in one transaction, verifies
the round-trip before commit, and prints counts only. Keys are never accepted as
command-line arguments or logged.

## Tests

The tests need the disposable PostgreSQL instance, because production uses PostgreSQL
types (JSONB, partial unique indexes) that SQLite does not reproduce faithfully.

```bash
make db-up
cd apps/fin-api && uv run pytest -q
```

`FIN_TEST_DATABASE_URL` overrides the default test database URL.

## API

- `GET /health`, `GET /ready`
- `/v1/auth/*` — register, login, refresh, logout, password forgot/reset, email verify/resend
- `/v1/me`, `/v1/devices`
- `/v1/accounts`, `/v1/accounts/balances`, `/v1/categories`, `/v1/transactions`
- `/v1/subscriptions` (list, detect, patch, delete), `/v1/budgets` (+ `/status`), `/v1/goals`
- `/v1/fx-rates` (list, create, get, patch, delete)
- `/v1/reports/monthly`, `/v1/forecast`
- `/v1/imports/preview`, `/v1/imports/preview-pdf`, `/v1/imports/{id}/commit`, `/v1/imports`
- `/v1/export`, `DELETE /v1/me` (password-confirmed data ownership)
- `/v1/sync/push`, `/v1/sync/pull`, `/v1/sync/bootstrap`

The OpenAPI schema is generated at `/openapi.json` when docs are enabled.

## Limitations

- Single-user self-hosted mode is the default; registration is a bootstrap path.
- Reports, forecasts and budgets convert foreign-currency rows into the requested or budget
  currency using the user's integer FX rates; rows without a resolvable rate stay excluded.
- PDF import handles text-based tables only; scanned PDFs return a clear error because v1 has
  no OCR. Transfers between accounts and FX legs are later milestones.
- AI cost caps reject requests before any provider call using deterministic worst-case
  estimates and record an appended `ai_usage` ledger (user, provider, kind, tokens,
  estimated cost micros, UTC timestamp). The ledger is an estimate, not provider billing.
- Rate limiting is in-memory per API process; multi-worker or multi-replica deployments
  need a shared store or proxy-level limits. The console mailer is a development sink;
  production email verification requires SMTP and never logs tokens or message bodies.
- The MCP server and a real VPS deployment are still pending.
