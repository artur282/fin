# Hardening and backup follow-ups (issue #52)

Branch: main. Delivery: feature commits on main. Test runner: make check, cargo test/clippy, make android-check.

## Specs

- S1. CSV import catches csv.Error and oversized fields as typed invalid_input (no 500); tests. PDF import wraps pdfplumber errors as typed invalid_input, caps pages/cells, and reports header-only tables clearly; tests.
- S2. Fix import replay skipped count, add safety for concurrent commit/count and request body/schema length caps for import payloads; tests.
- S3. Add int64 bounds to money inputs and AccountCreate.archived support (preserving archived timestamp where provided) so restored archived accounts upload archived across API/desktop/Android/web; tests.
- S4. Reports/budgets: UTC date helper for "today" boundaries, remove budgets N+1 category loads without changing results, keep existing report/forecast behavior; tests.
- S5. Backup/client follow-ups: centralize 10 MiB caps per platform, desktop export in one read transaction plus >500-row multi-page export test, desktop profile check before parse, Android topological category order on restore, export download acknowledgement + deferred URL revocation in web Settings/Connect flows; tests.
- S6. All gates green and docs updated.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 API | delegated | done | CSV/PDF errors+caps, replay/lock/size caps, int64 bounds, AccountCreate.archived/archived_at, UTC dates, budgets N+1; API 307 green |
| T2a | S5 Android backup follow-ups | delegated | done | parent-first categories, strict UTF-8, cap constant; android-check green |
| T2b-desktop | S5 desktop backup follow-ups | delegated | done | read-tx export, 501-row test, profile-before-parse, version/name parity; cargo 125+72/+1 ignored clippy green |
| T2b-web | S5 web backup follow-ups | delegated | done | shared 10 MiB constants, deferred revoke, download notices; web 295 tests+build green; A6 clients done Android/desktop |
| T3 | verification/docs | inline | done | README/ROADMAP/docs updated; full make check (80/307/116/295), android-check, cargo 126+72 (+1 ignored), clippy green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): concrete defects listed in hardening map: csv_import.py:134-142, pdf_import.py:33-36, routes/imports.py:242-291, schemas.py:97-104, backup.rs:212-251, LocalBackupRepository.kt:145-168, SettingsPage.tsx/native.ts revoke timing, duplicated 10 MiB constants.

L3 (Android follow-ups, 2026-12-14): restore queues categories parent-before-child; strict UTF-8 backup decode typed invalid; single LocalBackupFormat cap constant; tests and android-check green. Reported Android requires version while desktop optional/forces 1 (no contract change yet).

L4 (desktop Rust follow-ups, 2026-12-14): export reads in one read transaction snapshot; 501-row multi-page export/restore test; restore checks local profile before parse; row version required/normalized and blank names rejected matching Android; cargo 125 lib + 72 bin (+1 ignored) and clippy green.

L5 (API, 2026-12-14): csv strict parsing + field limits -> typed invalid_input; pdfplumber errors wrapped, 50-page/1000-row/10000-cell caps, header-only error; import commit FOR UPDATE and replay rows_ok=created+skipped; schema 10 MiB content limits; int64 bounds on money inputs; AccountCreate archived/archived_at; UTC utc_today() helper; budgets category cache. API 307 tests green.
L6 (clients, 2026-12-14): web shared MAX_FILE_BYTES/constants, deferred URL.revokeObjectURL via downloadJsonFile, honest download notices; Android and desktop account create payloads now send archived true for archived restored accounts (active omit/false); android-check, cargo 126+72 clippy green.

L7 (final verification, 2026-12-14): full gates green: make check 80/307/116/295, android-check, cargo 126+72 (+1 ignored) + clippy; alembic single head f4a7c2e9b1d6.
