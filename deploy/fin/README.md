# Fin deployment (single VPS)

Production-shaped Docker Compose stack for one host: PostgreSQL 16, the Fin API,
the web PWA, Caddy for TLS and a periodic `pg_dump` backup loop.

## What runs

| Service | Image | Responsibility |
|---|---|---|
| `db` | `postgres:16-alpine` | Canonical data in the `pgdata` volume. Not published. |
| `api` | built from `apps/fin-api/Dockerfile` | FastAPI under `/v1`; runs `fin-api migrate` before serving. Not published. |
| `web` | built from `apps/fin-web/Dockerfile` | Static web PWA on port 80. Not published. |
| `caddy` | `caddy:2` | TLS for `DOMAIN`; routes API paths to `api:8000` and everything else to `web:80`. Publishes 80/443. |
| `backup` | `postgres:16-alpine` | Runs `backup/backup.sh`: `pg_dump` on an interval with retention, into the `backups` volume. |

Only Caddy publishes ports. PostgreSQL, the API and the web app are reachable
only inside the compose network.

## Prerequisites

- Docker Engine with Docker Compose v2.24 or newer (the stack uses
  `env_file.required`).
- A host with at least 2 GB of RAM and free disk for images, database and dumps.
- A public DNS name (`DOMAIN`) whose A/AAAA record points at this host.
- Ports 80 and 443 reachable from the internet; Caddy obtains the TLS
  certificate for `DOMAIN`.
- `openssl` available on the host to generate secrets.

## Production mode

The Compose file sets `FIN_ENVIRONMENT=production` on the API service. That makes the
refresh cookie `Secure` and requires a `FIN_JWT_SECRET` of at least 32 characters that is
not the development default.

## First deploy

Run these steps from the `deploy/fin` directory of a clean checkout.

1. Create the environment file:

   ```bash
   cp .env.example .env
   chmod 600 .env
   ```

2. Generate the two secrets and put them in `.env`:

   ```bash
   openssl rand -hex 32   # -> POSTGRES_PASSWORD
   openssl rand -hex 32   # -> FIN_JWT_SECRET
   ```

   `FIN_DATABASE_URL` reuses `POSTGRES_USER`, `POSTGRES_PASSWORD` and
   `POSTGRES_DB`, so the database password is written once. Set `DOMAIN` to the
   public hostname; `FIN_CORS_ORIGINS` is built from the same value.

3. Validate the resolved configuration:

   ```bash
   docker compose config --quiet
   ```

   From the repository root, the non-destructive validation used in CI is:

   ```bash
   docker compose --env-file deploy/fin/.env.example -f deploy/fin/docker-compose.yml config
   ```

4. Build and start the stack:

   ```bash
   docker compose up -d --build
   ```

5. Check the state and follow the API logs until it is healthy:

   ```bash
   docker compose ps
   docker compose logs -f api
   ```

6. Verify TLS and the API through Caddy:

   ```bash
   curl -fsS "https://<DOMAIN>/health"
   ```

   `https://<DOMAIN>/docs` serves the OpenAPI docs, `/ready` checks the database.

7. Create the first user. In single-user mode registration is a bootstrap path:
   it is allowed only while the database has no user.

   ```bash
   curl -fsS -X POST "https://<DOMAIN>/v1/auth/register" \
     -H "Content-Type: application/json" \
     -d '{"email":"you@example.com","password":"a-long-password","base_currency":"EUR"}'
   ```

   Registering a second user returns `403 registration is closed` until
   `FIN_SINGLE_USER=0` is set explicitly. `GET /v1/auth/registration-status`
   reports `registration_open`; the web uses it to hide the registration link
   on `/login` and show an "already set up" screen on `/register` once the
   owner account exists.

## Upgrade

Migrations run in the API entrypoint, so an upgrade is a rebuild and a
recreate:

```bash
git pull
cd deploy/fin
docker compose build
docker compose up -d
```

`up -d` recreates the API because its image changed. The entrypoint runs
`fin-api migrate` and only then starts `fin-api serve`; if a migration fails
the container exits without serving traffic and Docker restarts it, so read
`docker compose logs api`.

Downtime is a brief API restart. Caddy keeps running; API requests return 502
until the new container is healthy.

### Rollback

Compose tags the built images locally as `fin-api` and `fin-web`; there is no
image history to roll back to. To roll back, check out the previous commit or
tag and rebuild:

```bash
git checkout <previous-tag>
cd deploy/fin
docker compose build
docker compose up -d
```

Migrations are forward-only. If the release you are leaving applied a
destructive migration, restore the matching backup first (see the restore
drill). Rolling back the code without the data is not a valid rollback.

## Data and volumes

The compose project name is pinned to `fin`, so volumes are:

| Volume | Mount | Contents |
|---|---|---|
| `fin_pgdata` | `/var/lib/postgresql/data` | PostgreSQL cluster |
| `fin_backups` | `/backups` | `pg_dump` archives |
| `fin_caddy_data` | `/data` | TLS certificates and keys |
| `fin_caddy_config` | `/config` | Caddy runtime state |

`Caddyfile` and `backup/backup.sh` are bind-mounted read-only.

List them with `docker volume ls | grep fin_`; inspect one with
`docker volume inspect fin_pgdata`.

## Backups

The `backup` service dumps the database immediately on start and then every
`BACKUP_INTERVAL_SECONDS` (default `86400`, one day). Each run writes
`/backups/<database>-<UTC timestamp>.dump` in `pg_dump` custom format and
deletes dumps older than `BACKUP_RETENTION_DAYS` days (default 7). Every run is
logged.

```bash
docker compose logs backup          # run log
docker compose exec backup ls -lh /backups
docker compose restart backup       # trigger an immediate dump
```

The dumps live on the same host as the database. Copy them off-host on your own
schedule:

```bash
docker compose cp backup:/backups ./backups-copy
rsync -a ./backups-copy/ user@backup-host:/srv/fin-backups/
```

### Restore drill

Run this monthly and before every upgrade. It restores into a scratch database
inside the existing `db` service, so the real database is untouched.

```bash
cd deploy/fin

# 1. Pick a dump and copy it out of the volume.
docker compose exec backup ls -lh /backups
docker compose cp backup:/backups/<file>.dump ./restore-drill.dump

# 2. Create a scratch database.
docker compose exec -T db sh -c 'createdb -U "$POSTGRES_USER" fin_restore_drill'

# 3. Restore into it (pg_restore reads the custom-format dump from stdin).
docker compose exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d fin_restore_drill --no-owner --clean --if-exists' \
  < ./restore-drill.dump

# 4. Compare row counts with production.
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d fin_restore_drill -c "select count(*) from transactions;"'
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d fin -c "select count(*) from transactions;"'

# 5. Clean up.
docker compose exec -T db sh -c 'dropdb -U "$POSTGRES_USER" fin_restore_drill'
rm ./restore-drill.dump
```

### Recovering the real database

If the data must be restored, stop the writers, recreate the database and
restore the chosen dump. This overwrites the current database:

```bash
docker compose stop api web
docker compose cp backup:/backups/<file>.dump ./restore.dump
docker compose exec -T db sh -c 'dropdb -U "$POSTGRES_USER" fin && createdb -U "$POSTGRES_USER" fin'
docker compose exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d fin --no-owner' < ./restore.dump
docker compose up -d
```

## TLS

Caddy obtains and renews the certificate for `DOMAIN` automatically and stores
it in `fin_caddy_data`, so certificates survive container recreation. Automatic
HTTPS requires the DNS record and open ports 80/443; if the certificate cannot
be issued, `docker compose logs caddy` shows why and the host serves no valid
TLS. The Caddy admin API is disabled (`admin off` in the Caddyfile), so there is
no management endpoint to expose.

HSTS, `X-Content-Type-Options: nosniff` and `Referrer-Policy:
strict-origin-when-cross-origin` are set in the Caddyfile for every response.

## Security notes

- Secrets live only in `.env` (mode 600) and in container environments; no
  secret is baked into an image.
- Only 80/443 are published. PostgreSQL, the API and the web app have no host
  ports.
- Changing `POSTGRES_PASSWORD` in `.env` after the first start does not rotate
  the role password: PostgreSQL applies `POSTGRES_*` only when it initializes an
  empty `pgdata` volume. Rotate with `ALTER ROLE` and update `.env` together.

## Honest limitations

- **Single host, no HA.** One VPS, one PostgreSQL container, no failover or read
  replicas. Host loss means downtime until the stack and a backup are restored
  elsewhere.
- **Recovery point equals the last dump.** RPO is up to
  `BACKUP_INTERVAL_SECONDS`; there is no WAL archiving and no point-in-time
  recovery.
- **Backups are not encrypted by this stack.** Protect the host and the
  `fin_backups` volume, and copy dumps off-host yourself.
- **TLS needs a public domain and open ports 80/443.** A private hostname
  requires a different certificate strategy.
- **Migrations run at API start.** A failed migration keeps the API down until
  it is fixed; rollback across a destructive migration needs a restore.
- **Single-user by default.** This stack exposes no multi-user administration,
  rate limiting or AI gateway; those are later milestones.
- **Both images build from the repository root.** The API and web Dockerfiles
  share one context; keep the VPS checkout lean because the build uploads the
  working tree (minus `.dockerignore` entries).
