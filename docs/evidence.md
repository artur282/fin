# Measured evidence

This page records what was measured, when and how. No number here is a target,
an estimate or marketing copy. Code snapshot: this commit (the Android v2 migration,
its instrumented tests and local backup/restore are part of it).

## Tests and CI

| Metric | Value | Source |
|---|---|---|
| py-core tests | 64 passed | `make check` on 2026-12-14 |
| API tests | 193 passed | `make check` on 2026-12-14 |
| CLI tests | 80 passed | `make check` on 2026-12-14 |
| Web tests | 198 passed (25 files) | `npm run test` on 2026-12-14 |
| Android JVM tests | 131 passed | `make android-check` on 2026-12-14 |
| Android instrumented tests | 2 passed (Room v1→v2 migration + sync-error persistence) | `./gradlew :app:connectedDebugAndroidTest` on lite_phone_37 |
| CI | pending for this commit | local gates green; the push triggers the six-job workflow |
| Ruff / format / mypy | clean | `make check`, strict mypy |
| OpenAPI paths | 42 | `python -c "from fin_api.main import app; print(len(app.openapi()['paths']))"` |
| Migration head | `a8e2901cb0b8` | `uv run alembic heads` |

## Android

| Metric | Value | How measured |
|---|---|---|
| Build | 1m8s, migration slice | `./gradlew :app:assembleDebug :app:testDebugUnitTest` |
| APK | 16,753,696 bytes | `app/build/outputs/apk/debug/app-debug.apk` |
| SHA-256 | `3d1049cb0afa1be0ada71d3788e06eebffbca7ee1ca1a8302b1b3bffc0d3b38f` | `sha256sum`; debug APKs are not byte-reproducible, so this is the latest observed build |
| JVM tests | 131 passed, including local profile, seed, local ledger, connect/upload, conflict-safe upload and local backup/restore | `./gradlew :app:testDebugUnitTest` |
| Instrumented tests | 2 passed | `./gradlew :app:connectedDebugAndroidTest` on lite_phone_37 |
| Updater | 17 new JVM tests | GitHub latest release, semver, APK/SHA256SUMS selection and SHA-256 verification |
| Update channel | GitHub latest release (`artur282/fin`) | APK + SHA256SUMS; release APK signed with the stable keystore; installer prompt; unknown-sources; no on-device E2E |
| Signed release APK | installs and launches | `v0.1.2` APK (versionCode 3) on the lite_phone_37 emulator; login screen renders, no crash |
| SDK | compileSdk 37 / target 37 / min 26 | `aapt dump badging` |
| Libraries | Room 2.8.5, KSP 2.3.15, WorkManager 2.11.2 | `gradle/libs.versions.toml` |
| Room | v2; schemas 1.json 22,196 B / 2.json 22,347 B; `lastError` persisted | `app/schemas/`; `MIGRATION_1_2` |
| Runtime | verified on emulator | `lite_phone_37` (API 37, x86_64, KVM) via `adb reverse`: login, Home, account detail, Moves, move detail + Edit/Delete, offline create, Sync Now push/pull, Reports, Settings, WorkManager scheduled; no physical device |

The Android client now works with no server: first run creates a token-free local
profile, seeds a `Cash` account and seven categories, and reads Home/Reports from
Room with the server's report rules. A local profile can export a versioned JSON
backup and restore it atomically; the restore clears the outbox, cursor and
conflicts and re-enqueues one create per row. A local profile can connect to an
empty server; the outbox is pushed before the bootstrap and a push conflict stops
before the mirror changes. Server mode keeps Room, the outbox, WorkManager sync
and the pending/conflict states. A physical device is the only remaining
verification.
The GitHub-release updater checks the latest APK, verifies checksum and opens the
installer; over-install requires the same signing key and unknown-sources permission,
and that flow was not exercised on a device. The Room v1→v2 migration persists the last sync error and is covered by 2
instrumented tests. Runtime is verified on the `lite_phone_37` emulator (login,
Home, account detail, Moves, move detail + Edit/Delete, offline create/sync,
Reports, Settings and WorkManager); the conflict UI is covered by the 8
SyncEngine tests, not exercised on the emulator.

## Desktop

| Metric | Value | How measured |
|---|---|---|
| Tauri | 2.13 CLI, Tauri 2 + tauri-build 2 | `apps/fin-desktop/package.json`, `src-tauri/Cargo.toml` |
| Rust build | `cargo build` 1m24s | SDK WebKitGTK 2.54.3 sysroot |
| No-bundle build | 2m15s | `npx tauri build --no-bundle` |
| Binary | 11.8 MB | `src-tauri/target/release/fin-desktop` |
| Runtime | not verified | host lacks `/usr/libexec/webkit2gtk-4.1/WebKitNetworkProcess`; `WEBKIT_EXEC_PATH` recipe documented |
| Updater | 11 unit tests | `cargo test` for semver, SHA256SUMS, the Ed25519 signature and release JSON |
| Web origin | 6 tests | `FIN_DESKTOP_WEB_URL`; invalid URLs/credentials ignored, logs redacted |
| Local store | 18 tests | SQLite six-entity mirror, outbox coalescing and pull apply; `cargo test --lib` |
| Sync engine | 30 tests | bootstrap, push/conflict drain, pull pagination, loop guards, failure atomicity; fake `SyncApi` |
| HTTP client | included above | `/v1/sync/*` against a std TcpListener mock; 401 and malformed bodies |
| Commands | 63 tests | status/get/paged list/conflicts/resolve/sync/profile/init/login/server-empty/upload/use-server + optimistic create/update/delete and coalescing; `cargo test` bin |
| Local backup | 13 lib + 4 bin tests | versioned JSON export, validation, atomic restore, outbox/cursor reset; `cargo test` |
| Rust tests | 152 total | 89 lib + 63 bin; 1 ignored network test |
| Local-first data layer | local profile, seeded ledger, local balances/report/budget status, paged mirror reads, local backup/restore, connect/upload and session fallback | web + Rust tests; `npm run test` and `cargo test` |
| Update channel | GitHub latest release, default `artur282/fin` | AppImage only; SHA256SUMS + Ed25519 signature verified; `FIN_DESKTOP_AUTO_UPDATE=0` opt-out; network E2E test against the published release |

This is a shell: it loads the existing `apps/fin-web` build (or a self-hosted
origin through `FIN_DESKTOP_WEB_URL`) in a native window and checks GitHub
releases on startup when running as an AppImage. Updates are signature- and
checksum-verified; the network E2E test downloads the published release and
verifies both. The native SQLite mirror, outbox, sync engine, conflict store,
command layer, optimistic offline writes, sync bar, conflict UI and the offline-first
web data layer are implemented; the remaining limitation is the host's missing
WebKit helper path. The release
workflow builds, signs and verifies the AppImage on `v*` tags; the CI desktop job
installs WebKitGTK dev packages and runs `npm run build:no-bundle`.

## Release v0.1.3

Tag `v0.1.3` (commit `f550c12`) on 2026-12-14; the release workflow succeeded
after one rerun of the Android job (transient Kotlin Compose plugin resolution),
which led to six Gradle attempts with exponential backoff.

| Asset | Size |
|---|---|
| `Fin_0.1.3_amd64.AppImage` | 82,266,616 B |
| `fin-android.apk` | 11,818,470 B |
| `py_core-0.1.3-py3-none-any.whl` | 26,637 B |
| `py_core-0.1.3.tar.gz` | 23,205 B |
| `SHA256SUMS` / `SHA256SUMS.sig` | 357 / 129 B |

The v0.1.2→v0.1.3 APK installs in place over the previous release on the
emulator (same stable key, versionCode 4).

Verified by the user's local machine after download: the Ed25519 signature over
the merged `SHA256SUMS` passes with the committed public key, `sha256sum -c`
accepts every asset, `apksigner` reports the stable certificate (SHA-256
`d78ecfd5f1c4d7437f1c240b314eaf47aa518dbca4d8dc3fc44a259620bb513c`), and the
ignored network test `the_published_release_passes_signature_and_checksum_verification`
downloads the release and verifies signature and checksum through the updater
code (6.6 s against v0.1.3).

The v0.1.1 tag was deleted before publication completed verification: the
AppImage carried the old `tauri.conf.json` version and the signature covered the
desktop checksum file instead of the published merge; v0.1.2 fixes both.

## Release v0.1.4

Tag `v0.1.4` (commit `41409c3`) on 2026-12-15; the release workflow run
`49516753277` completed all four jobs (py-core, desktop, Android, publish) on the
first attempt.

| Asset | Size |
|---|---|
| `Fin_0.1.4_amd64.AppImage` | 83,683,832 B |
| `fin-android.apk` | 19,776,859 B (versionCode 5) |
| `py_core-0.1.4-py3-none-any.whl` | 30,621 B |
| `py_core-0.1.4.tar.gz` | 29,249 B |
| `SHA256SUMS` / `SHA256SUMS.sig` | 357 / 129 B |

Verified after download: the Ed25519 signature over the merged `SHA256SUMS`
passes with the committed public key, `sha256sum -c` accepts every asset,
`apksigner` reports the stable certificate (SHA-256
`d78ecfd5f1c4d7437f1c240b314eaf47aa518dbca4d8dc3fc44a259620bb513c`, identical
to v0.1.3), and the ignored network test
`the_published_release_passes_signature_and_checksum_verification` verifies
signature and checksum through the updater code (21.7 s against v0.1.4).

## Local Compose deployment

The #14 stack was smoke-tested locally with Caddy internal TLS for `localhost`;
this is not a real VPS or Cloudflare test. Full runbook: [docs/deploy-local.md](deploy-local.md).

| Check | Result |
|---|---|
| Services | db/api healthy; web, caddy 80/443 and backup running |
| Migrations | API log `database is up to date` |
| API through Caddy | `/health` 200, `/ready` 200 |
| Auth | register 201, login 200; refresh cookie `HttpOnly; Path=/v1/auth; SameSite=lax; Secure` |
| Data | 1 account and 1 transaction through Caddy; export schema_version 1 |
| Web | login, dashboard and transactions through Caddy in Chromium |
| Backup/restore | manual dump 36,510 B; restore into scratch DB: 1 account, 1 transaction, user `vps@example.com` |
| Cloudflare | 0 zones, 0 tunnels, no `cloudflared`; no mutation |

The stack was stopped with `docker compose down -v`; only the separate test DB
container remains.

## Borrowed VPS smoke

The same stack was also run on a borrowed Debian 12 host (Docker 29.0.2, Compose
2.40.3, 7.8 GiB RAM, 122 GB free) as an isolated project in `~/fin-test` at tag
v0.1.0. Caddy was bound only to `127.0.0.1:18443`/`18080` through a compose
override, with the existing host stack untouched.

| Check | Result |
|---|---|
| Services | db/api healthy; web, caddy and backup running |
| Migrations | `database is up to date` |
| API | `/health` 200, `/ready` 200 through Caddy with SNI localhost |
| Auth | register 201, login 200; refresh cookie Secure |
| Data | account 10000 minor, transaction -1234 EUR; report -1234 net; export schema 1 with 1 account/1 transaction |
| Web | `<title>Fin`; `/docs` 200 |
| Backup/restore | manual dump 36,630 B; restore into scratch DB: 1 account, 1 transaction, user `vps@example.com` |
| Update script | `vps-update.sh --check` detected a local v0.1.1 tag; `--dry-run` printed checkout/compose/health actions |
| Cleanup | `down -v --rmi local --remove-orphans`; no fin-test containers, volumes, networks, images or ports; existing sgu stack untouched |

Not a permanent deployment: public DNS, public TLS and Cloudflare Tunnel remain
untested, and the automatic post-data backup interval was not waited for (the
manual dump covers the same `pg_dump -Fc` path).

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
