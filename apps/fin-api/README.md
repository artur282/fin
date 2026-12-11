# Fin API

FastAPI service for Fin: authentication, accounts, categories, transactions and
server-authoritative sync. Money is stored as integer minor units plus an ISO-4217
currency; every mutation is appended to a change log so devices can pull changes with
a monotonic cursor.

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
```

`FIN_JWT_SECRET` is mandatory and must not use the development default in production.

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
- `/v1/auth/*` — register, login, refresh, logout
- `/v1/me`, `/v1/devices`
- `/v1/accounts`, `/v1/categories`, `/v1/transactions`
- `/v1/sync/push`, `/v1/sync/pull`, `/v1/sync/bootstrap`

The OpenAPI schema is generated at `/openapi.json` when docs are enabled.

## Limitations

- Single-user self-hosted mode is the default; registration is a bootstrap path.
- Transfers between accounts, FX legs, imports, subscriptions, budgets and reports are
  later milestones (issues #19 and following).
- Rate limiting and the AI gateway are not in this slice.
