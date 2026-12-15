# Auth hardening (issue #51)

Branch: main. Delivery: feature commits on main. Test runner: make check.

## Specs

- S1. In-memory rate limiter keyed by route+bucket (client IP or identity), configurable limits and enable flag; disabled by default in test environment; typed 429 (RATE_LIMITED) with no new dependency; applied to login, register, refresh, forgot, reset, verify, resend.
- S2. Pluggable mailer (console/dev sink default, SMTP via stdlib in thread, injectable fake for tests); config via env; never log tokens or secrets in production.
- S3. Email verification and password reset tokens: auth_tokens table + user.email_verified_at migration revising a8e2901cb0b8 (existing users backfilled verified); endpoints /v1/auth/password/forgot, /v1/auth/password/reset, /v1/auth/email/verify, /v1/auth/email/resend with expiry, single use, generic responses, reset revokes devices/refresh tokens and clears cookie; opt-in email_verification_required default false preserves existing register/login contract; DELETE /v1/me clears refresh cookie.
- S4. Web forgot/reset/verify pages and login link, API client/types/tests; Settings resend/verification state if applicable; tests cover everything without network; make check green; docs/deploy env updated.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 API | delegated | done (migration f4a7c2e9b1d6) | rate limiter, mailer, auth_tokens/reset/verify; 282 API tests green |
| T2 | S4 web | delegated | done | forgot/reset/verify pages, resend, login link, api/tests; web 295 tests + build green |
| T3 | verification/docs | inline | done | README/ROADMAP/docs/deploy-local.md env docs updated; full make check (80/307/116/295) green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): no mailer or rate limit exists; errors.py already maps 429; register immediately returns AuthResponse in single_user default; conftest truncates explicit table list and does not run Alembic.

L3 (API, 2026-12-14): ratelimit.py in-memory sliding window (test-disabled, configurable, typed 429) on auth routes; mailer.py Mailer/ConsoleMailer/SmtpMailer injectable; AuthToken table + User.email_verified_at migration f4a7c2e9b1d6 on e7b4c2d9a1f3 with existing users backfilled verified; forgot/reset/verify/resend endpoints single-use SHA-256 tokens, reset revokes devices/refresh and clears cookie, DELETE /me clears cookie; email_verification_required opt-in preserving default contract. 282 API tests green. Web pages and docs pending.

L4 (web, 2026-12-14): public /forgot-password, /reset-password, /verify-email routes with Señal AuthLayout, validation, generic notices, typed errors, resend; Login link; Register no-token check-email notice; Settings resend action; api/types/tests. Web 295 tests + typecheck + build green.

L5 (final verification, 2026-12-14): full gates green (80/307/116/295; Android and desktop gates green).
