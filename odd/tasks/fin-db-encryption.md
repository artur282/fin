# Local database encryption at rest (issue #53)

Branch: main. Delivery: feature commits on main. Test runner: cargo test/clippy, make android-check.

## Specs

- S1. Desktop SQLite encryption: open `fin.db` with SQLCipher (`rusqlite` `bundled-sqlcipher`, verified compiling on this host); resolve the 32-byte key from an explicit env override, the OS keyring (`fin-desktop` service), or a per-database `0600` key file fallback; never open or create the ledger as plaintext. Migrate an existing plaintext DB in place with SQLCipher `ATTACH ... KEY` + `sqlcipher_export`, deleting stale WAL/SHM only after a verified encrypted copy exists; wrong/missing key returns a typed error and preserves files. Backups, sync, migrations, WAL/foreign keys and all existing behavior unchanged.
- S2. Android Room encryption: add `net.zetetic:sqlcipher-android:4.21.0`, generate a random 32-byte passphrase stored only wrapped by the Android Keystore (EncryptedSharedPreferences), load the SQLCipher native library, build Room with `SupportOpenHelperFactory(passphrase)`, and migrate an existing plaintext `fin.db` in place using the documented raw SQLCipher `ATTACH`/`sqlcipher_export` workflow before opening the encrypted Room database. No plaintext fallback; typed failure and documented recovery; WAL/room migrations/backups unchanged.
- S3. Tests: desktop covers new encrypted DB header, reopen, wrong key, plaintext migration data/schema preservation, key fallback permissions and typed errors; Android covers key generation/persistence/header detection, compiles an instrumented plaintext-migration test (device execution documented as pending) and keeps the full JVM suite green. `make android-check`, `cargo test` and `cargo clippy --all-targets -- -D warnings` green.
- S4. Docs: README/ROADMAP/docs/local-first.md and an ADR (0010 or amendment 0007/0008) describe key custody, migration, first-run behavior, the key-file fallback tradeoff, and key-loss recovery; remove the "DB not encrypted" limitation only after S1/S2 land.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 desktop | delegated | done | SQLCipher rusqlite bundled-sqlcipher, key custody env/keyring/0600 file, plaintext migration, typed wrong-key; cargo 139 lib + 72 bin (+1 ignored), clippy green |
| T2 | S2 Android | delegated | done (device test pending) | sqlcipher-android 4.21.0, Keystore-wrapped passphrase, Room SupportOpenHelperFactory, plaintext export migration; android-check + androidTest compile green; instrumented test not executed |
| T3 | S3/S4 verification+docs | inline | done | full gates green; README/ROADMAP/docs/local-first/deploy + ADR 0010/amendments updated |

## Log

L1 (user, verbatim): "si continua" (continuing after the recommendation to implement issue #53 SQLCipher).

L2 (feasibility probe, 2026-12-15): rusqlite 0.44 `bundled-sqlcipher` compiled with system OpenSSL in /tmp/opencode/sqlcipher-probe; encrypted DB header random and data read back with the key. Maven Central has net.zetetic:sqlcipher-android 4.21.0; Context7 confirms Room 2 `SupportOpenHelperFactory`, `System.loadLibrary("sqlcipher")`, and plaintext migration via ATTACH + rawExecSQL("SELECT sqlcipher_export('encrypted')").

L3 (scope decisions): desktop key order env override -> OS keyring -> per-DB 0600 key file, documented as a weaker fallback; Android key is random bytes wrapped by Keystore via EncryptedSharedPreferences. Existing plaintext DB migration must verify the encrypted copy before swapping; wrong key never deletes data.

L4 (desktop, 2026-12-15): LocalStore::open keeps its signature; key order FIN_DESKTOP_DB_KEY -> keyring fin-desktop/database-key -> <db>.key 0600; keyring/file reconciliation typed; plaintext->encrypted migration via ATTACH/sqlcipher_export with keyed integrity check and atomic replace; wrong/missing key typed and files preserved; backups/sync/migrations through encrypted connection. Tests: 13 encryption tests, full cargo 139 lib + 72 bin (+1 ignored), clippy green.
L5 (Android, 2026-12-15): net.zetetic:sqlcipher-android 4.21.0, DatabaseKeyStore wrapping random 32-byte hex passphrase in EncryptedSharedPreferences, DatabaseEncryption loads native lib, detects plaintext header, migrates via raw ATTACH/sqlcipher_export/DETACH preserving user_version, verifies cipher_integrity_check, removes sidecars and atomically replaces; FinDatabase uses SupportOpenHelperFactory. JVM key/header tests + instrumented migration test compiled; make android-check and compileDebugAndroidTestKotlin green. Device execution pending.

L6 (final verification/docs, 2026-12-15): full gates green: make check (80 py-core, 307 API, 116 CLI, 295 web), make android-check, compileDebugAndroidTestKotlin, desktop cargo 139 lib + 72 bin (+1 ignored) and clippy -D warnings; alembic single head f4a7c2e9b1d6. Docs: README, ROADMAP, docs/local-first.md, docs/deploy-local.md, ADR 0010 + amendments 0005/0007/0008/0009, docs/ai.md, docs/plans/README.md, docs/reviewer-guide.md. Android instrumented migration test compiled but device execution remains pending; server PostgreSQL volumes/dumps remain unencrypted.
