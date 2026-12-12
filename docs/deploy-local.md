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
