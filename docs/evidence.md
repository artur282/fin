# Measured evidence

This page records what was measured, when and how. No number here is a target,
an estimate or marketing copy. Code snapshot: commit `6636779` (later commits add
docs and CI fixes only).

## Tests and CI

| Metric | Value | Source |
|---|---|---|
| py-core tests | 60 passed | `make check` on 2026-12-11 |
| API tests | 191 passed | `make check` on 2026-12-11 |
| CLI tests | 78 passed | `make check` on 2026-12-11 |
| Web tests | 80 passed (16 files) | `make check` on 2026-12-11 |
| Android JVM tests | 34 passed (SyncEngine 8, LocalStore 10, SyncWorker 3, FinApiClient 2, Money 7, BaseUrl 4) | `make android-check` on 2026-12-12 |
| CI | success, 6/6 jobs | [run 48927130196](https://github.com/artur282/fin/actions/runs/48927130196) |
| Ruff / format / mypy | clean | `make check`, strict mypy |
| OpenAPI paths | 42 | `python -c "from fin_api.main import app; print(len(app.openapi()['paths']))"` |
| Migration head | `a8e2901cb0b8` | `uv run alembic heads` |

## Android

| Metric | Value | How measured |
|---|---|---|
| Build | 32 s fresh rerun; 1m33s first full build | `./gradlew --no-daemon :app:testDebugUnitTest --rerun-tasks :app:assembleDebug` |
| APK | 16,331,675 bytes | `app/build/outputs/apk/debug/app-debug.apk` |
| SHA-256 | `f22a73c4ba0a715f75d2422daffe4274ec99bd6cdb7e7923616645a215952fc1` | `sha256sum`; debug APKs are not byte-reproducible, so this is the latest observed build |
| JVM tests | 34 passed (SyncEngine 8, LocalStore 10, SyncWorker 3, FinApiClient 2, Money 7, BaseUrl 4) | `./gradlew :app:testDebugUnitTest` |
| SDK | compileSdk 37 / target 37 / min 26 | `aapt dump badging` |
| Libraries | Room 2.8.5, KSP 2.3.15, WorkManager 2.11.2 | `gradle/libs.versions.toml` |
| Runtime | verified on emulator | `lite_phone_37` (API 37, x86_64, KVM) via `adb reverse`: login, Home, account detail, Moves, move detail + Edit/Delete, offline create, Sync Now push/pull, Reports, Settings, WorkManager scheduled; no physical device |

The Android client is now offline-capable for Moves: Room mirrors the six sync
entities, the outbox coalesces offline create/edit/delete, WorkManager syncs with
a network constraint and the UI exposes pending and conflict states. Home and
Reports remain online-only; a physical device and a Room migration test are
pending. Runtime is verified on the `lite_phone_37` emulator (login, Home, account
detail, Moves, move detail + Edit/Delete, offline create/sync, Reports, Settings
and WorkManager); the conflict UI is covered by the 8 SyncEngine tests, not
exercised on the emulator.

## Demo

| Metric | Value | How measured |
|---|---|---|
| Cold start | 5 s | `make demo-reset` printed 'Fin demo is ready in 5s' (database creation, migrations, seed, API and web healthy; dependencies already installed) |
| Demo video | 58.92 s, 5.7 MB | `ffprobe docs/demo.webm` (5,884,762 bytes) |
| Accounts | 2 | `select count(*) from accounts` on `fin_demo` |
| Categories | 6 | `select count(*) from categories` |
| Transactions | 36 | `select count(*) from transactions` |
| Change-log rows | 48 | `select count(*) from changes` |
| Budgets | 2 | `select count(*) from budgets` |
| Goals | 1 | `select count(*) from goals` |
| Subscriptions | 1 | `select count(*) from subscriptions` |
| AI providers | 1 (`mock`) | `select count(*) from ai_providers` |

The demo seed is deterministic for the calendar month it runs in and is safe
to run twice (the second run reports that the user already exists).

## Screenshots

All screenshots come from the seeded `fin_demo` database with real API data. The
desktop captures use a 1280x900 Playwright viewport; `transactions.png` is the
viewport and the rest are full-page. The mobile captures use a 390x844 viewport.
Archivo is self-hosted from `public/fonts/`; the app makes no third-party font
requests (verified in Playwright).

| File | Dimensions | Size |
|---|---|---|
| `dashboard.png` | 1280x1221 | 127 KiB |
| `transactions.png` | 1280x900 | 89 KiB |
| `subscriptions.png` | 1280x900 | 50 KiB |
| `budgets.png` | 1280x900 | 71 KiB |
| `goals.png` | 1280x900 | 59 KiB |
| `reports.png` | 1280x1062 | 94 KiB |
| `forecast.png` | 1280x1511 | 123 KiB |
| `imports.png` | 1280x1278 | 100 KiB |
| `ask.png` | 1280x961 | 69 KiB |
| `ai-settings.png` | 1280x1011 | 78 KiB |
| `mobile-dashboard.png` | 390x844 | 38 KiB |
| `mobile-drawer.png` | 390x844 | 18 KiB |

The screenshots show the numbers that the API returned at capture time: the
dashboard net cashflow is **€14,865.06** from **36 transactions**; the December
report is **€3,700.00** income, **€1,222.49** expenses and **€2,477.51** net.
They are not edited.

## Reproduction

```bash
make install
make web-install
make check
make demo-reset
```

The API docs at <http://127.0.0.1:8000/docs> expose every endpoint used by the
demo. The web tests use mocked API data; the screenshots use the real API.
