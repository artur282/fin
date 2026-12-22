# Local VPS/Compose smoke test

This page records the local validation of the #14 deployment stack. It is a
single-host Compose smoke test, not a real VPS or Cloudflare deployment.

## What was tested

- `docker compose config` on `deploy/fin/docker-compose.yml` with a local env file.
- Build and start of PostgreSQL 16, API, web, Caddy and the backup service.
- Caddy internal TLS for `localhost` (the local CA is not publicly trusted).
- Health/readiness, API migrations, registration, login, account/transaction CRUD,
  monthly report, JSON export, the web UI through Caddy, the Secure refresh cookie,
  and a manual backup/restore drill.

## Reproduce

```bash
cd deploy/fin
cp .env.example .env
# DOMAIN=localhost
# POSTGRES_PASSWORD=<local password>
# FIN_JWT_SECRET=$(openssl rand -hex 32)
# FIN_CORS_ORIGINS=["https://localhost"]
docker compose up -d --build
curl -k https://localhost/health
curl -k https://localhost/ready
```

The API service reads `.env` optionally; the db/Caddy/backup services use the
same file for Compose interpolation. In the test, the env file and an API-only
override lived in `/tmp/opencode` to keep secrets out of the repository.

Caddy issues an internal certificate for `localhost`. Use `curl -k` or trust the
local CA; this is not the public TLS path a real domain takes.

## Observed results

| Check | Observed |
|---|---|
| Services | db and api healthy; web, caddy on 80/443 and backup running |
| API through Caddy | `GET /health` 200 `{"status":"ok","version":"0.1.0"}`; `/ready` 200 |
| Web | `GET /` 200; login, dashboard and transactions work in Chromium |
| Migrations | API log: `database is up to date` |
| Auth | register `vps@example.com` 201; login 200; refresh cookie `HttpOnly; Path=/v1/auth; SameSite=lax; Secure` |
| Domain | account `VPS checking` (opening 10000 minor); transaction `VPS Cafe` -1234 EUR on 2026-12-12 |
| Report/export | December 0 income / 1234 expenses / -1234 net; export schema_version 1 with 1 account and 1 transaction |
| Backup | manual `pg_dump -Fc` after data: 36,510 bytes |
| Restore | `pg_restore` into scratch `fin_restore`: 1 account, 1 transaction, user `vps@example.com` |

The backup service also created an automatic dump at startup (796 bytes, before
the test data). Its daily loop uses `BACKUP_INTERVAL_SECONDS=86400`; the manual
dump proves the format and restore path without waiting a day.

## Cleanup

```bash
docker compose down -v --remove-orphans
```

This removes the test volumes and network. The disposable `fin-test-db` used by
the API test suite is a different container and is not part of the stack.

## API environment reference

The API reads `FIN_*` variables from the environment (or a local `.env`). The
Compose `.env.example` is a starting point; add `FIN_MASTER_KEY` and any
variables below you need to `deploy/fin/.env` manually. Never commit real
secrets or production env files; supply secrets from your host or secret store.
Safe defaults are shown for development.

| Variable | Default | Purpose |
|---|---|---|
| `FIN_ENVIRONMENT` | `development` | `production` enforces a strong `FIN_JWT_SECRET`, Secure refresh cookies and SMTP when email verification is required. |
| `FIN_DATABASE_URL` | `postgresql+asyncpg://fin:fin@127.0.0.1:55432/fin` | PostgreSQL connection DSN. |
| `FIN_JWT_SECRET` | `dev-insecure-change-me` | Access-token signing secret; must be set and at least 32 characters in production. |
| `FIN_JWT_ALGORITHM` | `HS256` | JWT signing algorithm. |
| `FIN_ACCESS_TOKEN_MINUTES` | `15` | Access-token lifetime in minutes. |
| `FIN_REFRESH_TOKEN_DAYS` | `30` | Refresh-token lifetime in days. |
| `FIN_SINGLE_USER` | `true` | Closes registration after the first user. |
| `FIN_BASE_CURRENCY` | `EUR` | Default report/reporting base currency (ISO-4217). |
| `FIN_CORS_ORIGINS` | `["http://localhost:5173","http://127.0.0.1:5173"]` | JSON list of allowed web origins. |
| `FIN_LOG_LEVEL` | `INFO` | Log level. |
| `FIN_DOCS_ENABLED` | `true` | Exposes OpenAPI docs. |
| `FIN_HOST`, `FIN_PORT` | `127.0.0.1`, `8000` | Bind address/port for `fin-api serve`. |
| `FIN_MASTER_KEY` | unset | Base64 32-byte AES-256-GCM key used to encrypt per-user AI provider secrets; needed for real AI providers and OCR. |
| `FIN_MASTER_KEY_NEW` | unset | Only for `fin-api rotate-master-key`; the new key. Remove it after rotation; never commit either key. |
| `FIN_AI_MAX_COST_MICROS_PER_REQUEST` | `0` (disabled) | Maximum estimated integer micros for one AI request; over-cap calls fail with `cost_cap_exceeded` before provider access. |
| `FIN_AI_DAILY_COST_CAP_MICROS` | `0` (disabled) | Per-user daily cap in integer micros from the `ai_usage` ledger, reset at UTC midnight. |
| `FIN_AI_PRICING` | `{}` | JSON pricing overrides `provider -> model -> {input_micros_per_million, output_micros_per_million}` in integer micros. `packages/py-core` also reads `PY_CORE_AI_PRICING`; API overrides win. |
| `FIN_MAILER_BACKEND` | `console` | `console` (development sink; suppresses message bodies in production) or `smtp`. Production with verification enabled requires `smtp`. |
| `FIN_MAIL_FROM` | `Fin <no-reply@localhost>` | Envelope From address for auth mail; must not be empty. |
| `FIN_SMTP_HOST` | unset | SMTP host; required when `FIN_MAILER_BACKEND=smtp`. |
| `FIN_SMTP_PORT` | `587` | SMTP port. |
| `FIN_SMTP_USERNAME` | unset | Optional SMTP username. |
| `FIN_SMTP_PASSWORD` | unset | Optional SMTP password; supply from the environment or secret store only. |
| `FIN_SMTP_STARTTLS` | `true` | Upgrade SMTP connections with STARTTLS. |
| `FIN_SMTP_TIMEOUT_SECONDS` | `10.0` | SMTP timeout in seconds. |
| `FIN_WEB_BASE_URL` | `http://localhost:5173` | Base URL used in password-reset and email-verification links; must start with `http://` or `https://`. |
| `FIN_EMAIL_VERIFICATION_REQUIRED` | `false` | Opt-in verification gate. Existing users are backfilled verified; when true, register returns no tokens and login/refresh require verification. Production requires `smtp`. |
| `FIN_EMAIL_VERIFICATION_TOKEN_MINUTES` | `1440` | Email verification token TTL in minutes. |
| `FIN_PASSWORD_RESET_TOKEN_MINUTES` | `30` | Password reset token TTL in minutes. |
| `FIN_RATE_LIMIT_ENABLED` | unset (enabled outside test) | Set `false` to disable the auth rate limiter; tests disable it unless explicitly enabled. |
| `FIN_RATE_LIMIT_WINDOW_SECONDS` | `60` | Sliding window in seconds. |
| `FIN_RATE_LIMIT_AUTH_REQUESTS` | `20` | Default requests per window per auth bucket. |
| `FIN_RATE_LIMIT_REFRESH_REQUESTS` | `120` | Requests per window for the `refresh` bucket (overridable in `FIN_RATE_LIMIT_BUCKETS`). |
| `FIN_RATE_LIMIT_BUCKETS` | `{}` | JSON map of per-bucket overrides; auth buckets are `register`, `login`, `refresh`, `password_forgot`, `password_reset`, `email_verify` and `email_resend`. |

Rate limiting is an in-memory, single-process sliding window keyed on the ASGI
peer address; `X-Forwarded-For` is not trusted and each worker or API replica
keeps its own counters. Distributed deployments need a shared proxy limiter or
store. Over-limit requests return the typed `rate_limited` error (HTTP 429).

Password-reset and email-verification tokens are single-use, stored as SHA-256
hashes, returned in generic responses and expire per the TTLs above. A password
reset revokes devices and refresh tokens and clears the refresh cookie.

To rotate AI provider secrets:

```bash
cd apps/fin-api
export FIN_MASTER_KEY="<current base64 key>"
export FIN_MASTER_KEY_NEW="<new base64 key>"
uv run fin-api rotate-master-key
# replace FIN_MASTER_KEY with the new key, restart the API, unset FIN_MASTER_KEY_NEW
```

The command prints only counts and rolls back on failure; see
[`docs/ai.md`](ai.md) for details.

## Desktop local database key

The desktop app encrypts its local SQLite ledger with SQLCipher (ADR 0010). This is a
client-side key, not an API variable:

- Normal custody is the OS keyring entry `fin-desktop` / `database-key`, falling back
  to the per-database `<db>.key` file (32 random bytes as 64 hex characters, `0600` on
  Unix).
- `FIN_DESKTOP_DB_KEY` (64 hex characters) is an explicit override for tests and
  operations; it wins over the keyring and key file and does not write either.
- If you copy a live encrypted `fin.db` by hand, copy its `<db>.key` file with it (or
  reuse the matching keyring entry or `FIN_DESKTOP_DB_KEY`). Backups exported by the app
  are JSON documents encrypted separately with an optional passphrase and do not include
  or need the database key.
- Losing every key source makes the encrypted desktop ledger unrecoverable; a
  keyring/key-file mismatch returns the typed `KeySourceConflict` and is never resolved by
  deleting data.

## Not tested

- A permanent VPS, public DNS, public TLS or a Cloudflare Tunnel. A borrowed
  VPS was smoke-tested as an isolated project (see below); the Cloudflare account
  available to this session has 0 zones and 0 tunnels and `cloudflared` is not
  installed, so no tunnel/DNS mutation was made.
- The automatic backup after data was written; the manual dump covers the same
  `pg_dump -Fc` path.
- Restore on a different host; `pg_restore` ran against a scratch database in the
  same PostgreSQL container.

## Borrowed VPS smoke

The stack also ran on a borrowed Debian 12 host (Docker 29.0.2, Compose 2.40.3,
7.8 GiB RAM, 122 GB free) as an isolated project in `~/fin-test` at tag v0.1.0.
The existing host stack (Caddy on 80/443, Odoo, frontend, DB) was not touched:
Caddy was bound only to `127.0.0.1:18443`/`18080` via a compose override and the
project name was `fin-test`.

Verified: migrations, /health and /ready, register/login, account + transaction,
monthly report, export, Secure refresh cookie, web HTML and /docs, a 36,630 B
pg_dump restored into a scratch DB (1 account, 1 transaction, user
`vps@example.com`), and `vps-update.sh --check/--dry-run` detecting a local
v0.1.1 tag. Cleanup used `docker compose -p fin-test ... down -v --rmi local
--remove-orphans`; no fin-test containers, volumes, networks, images or ports
remained and `~/fin-test` was deleted. Public DNS, public TLS and Cloudflare
Tunnel were not tested.

For a real deploy, see `deploy/fin/README.md`: set a real `DOMAIN` with an A/AAAA
record, a strong `FIN_JWT_SECRET` and `FIN_MASTER_KEY`, open 80/443 (or use a
Cloudflare Tunnel to Caddy with no inbound ports), and run the restore drill on a
separate database.
