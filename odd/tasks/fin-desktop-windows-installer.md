# fin-desktop-windows-installer

Objective: build and publish a non-portable Windows installer (Tauri NSIS setup exe) for the desktop shell and make the GitHub-release auto-updater work for that installed Windows build too, alongside the existing Linux AppImage path. Branch: `main`. Issue: #85. Delivery: ask-on-risk. Test runner: `cargo test` in `apps/fin-desktop/src-tauri`, `make check` for repo gates.

## Specs

S1. Windows installer (non-portable). The Tauri bundle config builds a standard Windows NSIS installer (`Fin_<version>_x64-setup.exe`) with a current-user install mode and no downgrade offers; it is not a portable executable. The local Windows build (`npx tauri build --bundles nsis`) produces the installer.

S2. Release publication. The `v*` release workflow builds the Windows installer on `windows-latest`, generates its SHA-256 checksum, uploads it as an artifact, and the publish job merges that checksum into the Ed25519-signed `SHA256SUMS` and uploads the setup exe to the GitHub release.

S3. Windows auto-update. On a Windows installed build, the updater checks the latest GitHub release of `artur282/fin` (same `FIN_DESKTOP_UPDATE_REPO` / `FIN_DESKTOP_UPDATE_URL` overrides and `FIN_DESKTOP_AUTO_UPDATE=0` opt-out), compares the semver tag with the running version, requires a release asset named `*-setup.exe`, downloads and verifies `SHA256SUMS` with the embedded Ed25519 key and the installer with SHA-256, then launches the installer with the Tauri update flags (`/P /UPDATE /R`) and exits the current process. Failures log to stderr and leave the installed app untouched; dev/uninstalled runs skip. The existing Linux AppImage path stays unchanged.

S4. Tests and docs. Rust unit tests cover Windows installer asset matching (rejects the portable `.exe` and non-exe assets), the installer argument list, and keep the existing Linux tests green. Desktop README and root docs describe the Windows installer and updater behavior and the unsigned Authenticode/SmartScreen caveat.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S3 | inline | done | tauri.conf (NSIS currentUser, no downgrades) + updater.rs (Windows installer asset, /P /UPDATE /R, local-build skip) + 4 new unit tests |
| T2 | S2 | inline | done | release.yml `desktop-windows` job (OpenSSL detection, nsis, SHA256SUMS), merged signed checksums, `dist/windows/*.exe` release asset |
| T3 | S4 | inline | done | apps/fin-desktop/README, README, ROADMAP, docs/release-signing, docs/reviewer-guide, ADR 0010/local-first OpenSSL notes |
| T4 | S1, S2, S3, S4 | inline | done | `npm run build:win` produced `Fin_0.2.7_x64-setup.exe` (4,725,030 bytes, sha256 ab136978...a755f8); silent `/S` installed `%LOCALAPPDATA%\Fin\fin-desktop.exe` + `uninstall.exe` + HKCU Uninstall\Fin + Start Menu `Fin.lnk`, `/S` uninstall removed all; `cargo test` 138 lib + 76 bin pass (2 network ignored); `cargo clippy --all-targets -D warnings` clean; workflow YAML parses |

## Log

L1 (user, verbatim): "Termina el proyecto 
Crea el instalador de la aplicación para Windows (instalador no portable) y verifica que la actualización automática en base a los releases de repo este implementado"

L2: Issue #85 opened. The existing updater only handles Linux AppImage (`APPIMAGE` guard); Windows needs its own installer asset selection and launch flow following Tauri's NSIS `/P /UPDATE /R` convention.

L3: Windows build needs MSVC-compatible OpenSSL headers/libs because `rusqlite bundled-sqlcipher` compiles SQLCipher against OpenSSL (missing `OPENSSL_DIR` error otherwise). Installed scoop `openssl` locally and pass `OPENSSL_LIB_DIR`/`OPENSSL_INCLUDE_DIR`; the release workflow locates the runner's preinstalled OpenSSL under `C:\Program Files\OpenSSL` (checks `lib` and `lib\VC\x64\MD`). Vendored OpenSSL (`bundled-sqlcipher-vendored-openssl`) was rejected because the local Git Perl 5.44 lacks `Locale::Maketext::Simple`. Also fixed Windows-only mock server flakes: accepted sockets inherit nonblocking mode on Windows, so the three test mock servers now set accepted streams back to blocking before reading.

L4: Local verification on Windows (2026-12-24): NSIS build produced `Fin_0.2.7_x64-setup.exe`; silent install created `%LOCALAPPDATA%\Fin\fin-desktop.exe`, `uninstall.exe`, `HKCU\...\Uninstall\Fin` and `Fin.lnk`; silent uninstall removed directory, registry key and shortcut. `cargo test` green (138 lib, 76 bin, 2 ignored network tests); clippy clean; release.yml valid YAML.

L5: Pushed feature commits `9602a00`, `2aaa0cf`, release bump `64e59c3` and test portability fix `e1115da`; CI green on `e1115da`; tag `v0.2.8` pushed (release run 51675568941 all jobs green, including `desktop-windows`). Release assets include `Fin_0.2.8_x64-setup.exe` plus signed `SHA256SUMS`/`SHA256SUMS.sig`; both ignored network tests pass against the published release (AppImage and Windows installer signature + checksum). Real Windows auto-update E2E: installed local `Fin_0.2.7_x64-setup.exe`, launched `%LOCALAPPDATA%\Fin\fin-desktop.exe`; updater downloaded/verified/launched `fin-desktop-0.2.8-<pid>-setup.exe`, registry DisplayVersion went 0.2.7 -> 0.2.8 in 6s, app relaunched; killed, uninstalled cleanly and removed test app data/keyring entry. Issue #85 closed.

L6 (issue #86, v0.2.8 failure): The v0.2.8 release exe dynamically linked OpenSSL (`libcrypto-3-x64.dll`) and failed on machines without OpenSSL. Fix: Windows target now uses `rusqlite` feature `bundled-sqlcipher-vendored-openssl` (static vendored OpenSSL; Unix unchanged with `bundled-sqlcipher`); release workflow uses the runner's Strawberry Perl (`OPENSSL_SRC_PERL`, checks `Locale::Maketext::Simple`) and no longer sets `OPENSSL_LIB_DIR`/`OPENSSL_INCLUDE_DIR`; docs updated. Local Windows build used scoop Perl 5.42 (`OPENSSL_SRC_PERL`) and produced `Fin_0.2.9_x64-setup.exe` (5,654,077 bytes). Verified `dumpbin /dependents` shows no crypto/ssl DLLs; silent install of 0.2.9 and launch of `fin-desktop.exe` with PATH limited to System32 opened window "Fin" (process alive); `cargo test` 138 lib + 76 bin pass with vendored OpenSSL.

L7: Commits `8e2d990` (static OpenSSL) and `a5beb3b` (bump 0.2.9) pushed; CI green; tag `v0.2.9` release run 51682248750 all jobs green (`desktop-windows` took 12m33s with Strawberry Perl). Published assets include `Fin_0.2.9_x64-setup.exe` (5,735,934 bytes, sha256 badce657...7543b2) plus signed SHA256SUMS; both ignored published-release tests pass. Downloaded the published installer, installed silently (DisplayVersion 0.2.9), `dumpbin /dependents` shows no crypto/ssl DLL imports, and launching `fin-desktop.exe` with PATH limited to System32 opened window "Fin"; killed, uninstalled and cleaned test data/keyring. Issue #86 closed.
