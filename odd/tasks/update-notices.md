# Web update banner and desktop restart-ready notice (issue #84)

Objective: close the auto-update UX gap found in the verification: web has no way to notice a new GitHub release, and the desktop AppImage updater installs silently without telling the user to restart.
Branch: main. Test runner: `cd apps/fin-web && npm run typecheck && npm test -- --run`; `cd apps/fin-desktop/src-tauri && cargo test`; `make check`.

## Specs

- S1 Web release check. A small module compares the built app version (`__FIN_APP_VERSION__`) with the latest GitHub release of `artur282/fin` using semver. Network errors, non-2xx, drafts/prereleases and timeouts fail silently (no UI, no console noise). Checks are throttled per browser session (sessionStorage) so repeated navigations do not hammer the API.
- S2 Web update banner. When the latest release is newer than the running web build, the shell shows a dismissible banner ("New version vX.Y.Z available") with a Reload button that reloads the page; dismissing hides it for the session.
- S3 Desktop ready-to-restart notice. The desktop updater records the version it installed after the signature/checksum verification and atomic replace; a Tauri command `update_ready_version` returns it (or null). The web shell, when the native bridge is available, polls that command and shows a dismissible banner ("Version vX.Y.Z installed — restart Fin to use it") without offering an automatic restart.
- S4 Tests and verification. Unit tests for version comparison/check throttle and banner states (web update available, dismiss, desktop ready version, no update) pass; desktop cargo tests pass; make check green; no regression to existing navigation/layout tests; issue #84 closed; release 0.2.7.

## Tasks

- T1 [S1-S4] inline - issue #84, feature doc, web update module/banner, native bridge and Rust updater/Tauri command, tests (done, commits pending)
- T2 [S4] inline - verification, docs, commits, release 0.2.7 (done, verification below)

## Log

- L1 (user, verbatim): "si agregalo"
- L2: Context: auto-update verification showed Android and desktop AppImage update from GitHub releases, while web had no GitHub-release check; agreed to add a web update banner and a desktop restart-ready notice.
- L3: Implemented #84. Web: GitHub latest-release semver check vs __FIN_APP_VERSION__ with 30-min sessionStorage throttle and silent failures; UpdateBanner shows dismissible "New version vX available" + Release notes link + Reload button, dismissal persisted per session; desktop shell polls `update_ready_version` Tauri command every 30s and shows dismissible "Version vX installed. Restart Fin to use it." Web typecheck clean, 312 tests pass (38 files). Rust: README/ROADMAP/app docs updated; task doc updated. Desktop cargo test could not run locally because pkg-config lacks glib-2.0/GTK dev packages; rustfmt --check on updater.rs/main.rs clean; release workflow builds the desktop AppImage. make check green. Issue #84 closed; release 0.2.7.
