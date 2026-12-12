# fin-desktop-api

Objective: first step of #27 — let the Tauri desktop shell load the self-hosted web app origin so the existing same-origin API and refresh cookie work, instead of the bundled tauri:// asset origin.

## Specs

S1. FIN_DESKTOP_WEB_URL. When set to an http/https URL, the main window navigates to that URL after creation. When unset/empty, the bundled fin-web dist remains the fallback (current behavior).
S2. Validation. Invalid URLs are logged to stderr and ignored; no panic. Only http and https schemes are accepted. No credentials or tokens are logged.
S3. Same-origin requirement. The URL must be the deployed web origin (Caddy or Vite) so /v1 requests, the httpOnly refresh cookie and the web router work without CORS changes. This is documented as the supported desktop mode.
S4. Quality. cargo fmt, clippy -D warnings, cargo test (updater tests) and cargo build pass with the Flatpak GNOME SDK pkg-config sysroot. No new dependencies. The bundled fallback still builds.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | delegated | in progress | src-tauri main.rs navigation + build |
| T2 | S4 | parent | pending | verify, docs, commit, CI, #27 |

## Log

L1 (user, verbatim): "QUITA EL Deploy permanente DEL PLAN y continua con el desarrollo de lo que falta"

L2: Permanent VPS deployment removed from README/ROADMAP/02-fin/04-roadmap; Compose remains optional self-hosting. Commit 0494ee8.

L3: Desktop API wiring starts with FIN_DESKTOP_WEB_URL: load the self-hosted web origin for same-origin API/cookies. Offline SQLite outbox and conflict UI remain in #27.
