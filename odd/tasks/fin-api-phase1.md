# fin-api-phase1

Objective: implement Phase 1 of `docs/plans/02-fin.md` and `docs/plans/04-roadmap.md` — a working Fin API (auth, accounts, categories, transactions, server-authoritative sync), a deployable Docker Compose stack, and the first web client. Branch: `main`. Runner: `make check` (ruff + mypy + pytest) and `npm test`/`npm run build` for the web app.

## Specs

S1. API foundation. `apps/fin-api` is a FastAPI service served under `/v1`, with `GET /health` and `GET /ready`. Errors always use the shared envelope from `py_core.errors`: `{"error":{"code":"...","message":"...","details":{},"request_id":"..."}}`. Auth, device and domain routes are thin; domain logic stays testable. JSON only, UTF-8. IDs are UUIDv7. Timestamps are UTC ISO-8601.

S2. Auth (plan §7.1, §8.1). `POST /v1/auth/register` (allowed in multi-user mode, and in single-user mode only while no user exists), `POST /v1/auth/login`, `POST /v1/auth/refresh`, `POST /v1/auth/logout`, `GET /v1/me`, `GET /v1/devices`, `DELETE /v1/devices/{id}`. Passwords use Argon2id. Access token is a 15-minute JWT; refresh token is opaque, stored as SHA-256, valid 30 days, rotated on every refresh, with reuse detection that revokes the device. Device revocation invalidates its tokens.

S3. Domain (plan §3.2–3.4, §5.1, §7.2). Accounts, categories (hierarchical, income/expense/transfer) and transactions CRUD with: integer minor units plus ISO-4217 currency, never floats; `version` optimistic concurrency; soft delete with `deleted_at`; transaction `amount_minor != 0`; transaction currency must equal its account currency; category and account must belong to the same user; `GET /v1/transactions` supports date range, account, category, text and currency filters with cursor pagination (default 50, max 200); `POST /v1/transactions/bulk-categorize`.

S4. Sync (plan §6). `POST /v1/sync/push` accepts up to 100 mutations `{mutation_id, client_id, entity, entity_id, op, base_version, payload}`; `create` requires `base_version=0` and yields server `version=1`; `update`/`delete` require `base_version == current version`, otherwise the response contains a conflict with `server_version` and `server_payload`; replaying a `mutation_id` returns the previous result without applying it twice; every applied mutation appends one row to `changes`. `GET /v1/sync/pull?since=&limit=` returns ordered changes with `next_seq` and `has_more`. `GET /v1/sync/bootstrap` returns a snapshot plus the current `last_seq`. REST writes from other devices also append changes. A two-client offline-edit proof test must pass: same final state, no duplicate, one visible conflict, monotonic `seq`.

S5. Deploy (plan §15.1). `deploy/fin/` contains a Docker Compose stack with PostgreSQL 16, the API, the web app and Caddy with TLS configuration, plus a nightly `pg_dump` backup service with retention and an `.env.example` documenting every required variable. The API entrypoint runs migrations before serving. `docker compose config` must be valid and the API image must build.

S6. Web (plan §12). `apps/fin-web` is a React 19 + TypeScript + Vite PWA with routes `/login`, `/`, `/accounts`, `/transactions`, `/settings`. It uses TanStack Query, stores the access token in memory and the refresh token per the plan, shows a dashboard with net cashflow and a 6-month chart computed from real data, supports account CRUD and transaction list/create/filter, and never displays invented metrics. It must typecheck and build.

S7. Quality. Ruff, mypy strict and pytest pass for the API; the web app typechecks and builds. CI gains an API job with a PostgreSQL 16 service and a web job. No secret, API key or personal data is committed. Every new behavior has a test, and the docs (`README.md`, `ROADMAP.md`, `apps/fin-api/README.md`, `deploy/fin/README.md`) reflect the real state.

## Assumptions

- A1: One transaction currency equals its account currency in v1; FX transfers are v1.1 per the plan.
- A2: Single-user mode is the default (`FIN_SINGLE_USER=1`). Registration is a bootstrap path: only while the database has no users.
- A3: `Idempotency-Key` on REST creates maps to the sync `mutation_id`; other REST writes have no idempotency key.
- A4: Rate limiting and AI gateway are out of this slice (issues #17 and later); deploy keeps the AI environment absent.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | foundation files + test_health/test_errors |
| T2 | S2 | delegated | done | routes/auth.py + test_auth.py, 18 tests, commit cc455b5 |
| T3 | S3 | delegated | done | 22 tests, commit 06e1e7e (includes the validation-envelope fix in errors.py) |
| T4 | S4 | delegated | done | 9 tests incl. two-client proof and cross-user isolation, commit e36e93c |
| T5 | S5 | delegated | done | deploy/fin/** + Dockerfile, commit 710a121; compose config + image build + in-image migrate verified |
| T6 | S6 | delegated | done | 30 web tests, typecheck and build, commit 5aca1d8; browser E2E verified |
| T7 | S7 | inline | done | CI 2366ee3, docs 491bcd0/20d616f, verification fixes e8984ae |

## Log

L1 (user, verbatim): "procede con el desarrollo segun los planes recuerda usar la mayor cantidad de subagentes para agilizar el desarrollo"

L2: Scope decision — Phase 0 already shipped. This slice covers M1, M2 and M4 (issues #11, #12, #14) plus the first part of M3 (issue #13). Subscriptions, budgets, goals, imports, reports and forecast remain for a follow-up slice under issue #19.

L3: T2 review added the httpOnly `fin_refresh` cookie flow required by plan §8.1 (register/login/refresh set it, logout clears it, refresh accepts an empty body plus the cookie). 18 auth tests green.

L4: T4 found a cross-user data leak in the create path: a colliding `entity_id` owned by another user returned that row as `server_payload`. Fixed in `apply_mutation` (conflict without payload for foreign ids) and pinned by a regression test. 9 sync tests green.

L5: T3 landed the domain CRUD. The worker found a latent 500 in the shared validation handler: FastAPI 0.167 includes a raw ValueError in exc.errors(), which JSONResponse cannot serialize. Fixed with jsonable_encoder in errors.py and pinned by the zero-amount test; 22 domain tests green.

L6: T5 landed the deployment stack. The CLI now resolves Alembic from the installed package (no venv file hack), and the rebuilt API image ran `fin-api migrate` successfully against a real PostgreSQL (database is up to date). compose config, backup script syntax and Caddy validation passed.

L7: T6 landed the web client. Verified end to end in the in-app browser against the real API: login, dashboard (€14,865.06 net from 36 transactions, 6-month chart), account creation (12550 minor units stored), transaction creation (-4275 minor units), session restore after reload via the httpOnly cookie, settings devices, and logout redirecting /transactions to /login. 30 unit tests, typecheck and production build green.

L8: Runtime note. The subagent tool rejects the default general agent; delegation worked with the ODD workers gentle-ai-worker and gentle-ai-verify.

L9: Verification counts at this point: 52 API tests (3 base + 18 auth + 22 domain + 9 sync), 30 web tests, ruff/format/mypy strict green, both Docker images build.

L10: Independent verification (gentle-ai-verify) returned S1 and S2 met, and three blockers. B1: a category kind update bypassed the parent/child kind invariant and cycles were accepted. B2: a duplicate transaction external_id produced a 500 on REST and aborted a sync batch. B3: the deployed API kept development settings, so the refresh cookie was not Secure. Fixed in entities.prepare_category (kind invariant plus ancestor-cycle walk), mutations._flush (IntegrityError -> typed conflict with reason duplicate_external_id) and docker-compose (FIN_ENVIRONMENT=production). Validation errors no longer echo the submitted input or ctx, so a rejected password never reaches a response or log. The verifier's 7 regression tests are committed in tests/test_verify_regressions.py; the full API suite is now 59 tests green.

L11: Advisories accepted without change: /ready returns a plain degraded body on 503 (probe endpoint, not an API error); pull accepts limit up to 500 (superset of the plan's 200, used by tests); PushRequest.device_id is accepted but the authenticated device wins. The API image build and an in-image migration against real PostgreSQL were verified manually after the CLI and Dockerfile changes.
