# fin-desktop-update

Objective: add automatic updates to the Tauri desktop from this repository's GitHub releases, and wire the release workflow to publish a Linux AppImage plus SHA256SUMS. API wiring/offline outbox remain pending for #15.

## Specs

S1. Check. On startup, in a background thread, fetch the latest GitHub release for artur282/fin (or FIN_DESKTOP_UPDATE_URL / FIN_DESKTOP_UPDATE_REPO), parse tag_name and assets, and compare the semver tag (vX.Y.Z) with the current CARGO_PKG_VERSION. Only a newer version is considered.
S2. Download and verify. Find the .AppImage asset and the SHA256SUMS asset. Download SHA256SUMS, read the hash for the AppImage name, download the AppImage, verify SHA-256, and replace the current APPIMAGE atomically (temp file in the same directory, chmod +x, rename). If APPIMAGE is absent (dev/binary run), log and skip; never partially replace.
S3. Safety. FIN_DESKTOP_AUTO_UPDATE=0 disables the check. Errors are logged to stderr and never block the UI. No token, secret or personal data is sent; only the public GitHub API. The check runs at most once per launch.
S4. Release. On v* tags the release workflow builds a Linux AppImage with the Flatpak SDK/apt WebKitGTK, generates SHA256SUMS, and uploads both with the py-core artifacts. The desktop version in Cargo.toml/tauri.conf must match the tag.
S5. Quality. Rust unit tests cover semver comparison, release JSON parsing, SHA256SUMS parsing and missing assets. cargo test/cargo build pass; the desktop build still passes. Docs describe the opt-out, the AppImage-only limit and the unsigned-checksum caveat.

## Assumptions

- A1: Linux AppImage is the only auto-update target in this slice; Windows/macOS packaging is later.
- A2: Updating is checksum-verified but not cryptographically signed; this matches the self-hosted scope and is documented.
- A3: The updater never downloads from a non-GitHub URL unless FIN_DESKTOP_UPDATE_URL is explicitly set.
- A4: API wiring and the SQLite outbox/conflict UI remain for the next #15 slice.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | delegated | in progress | Rust updater module + unit tests |
| T2 | S4-S5 | inline | pending | release workflow, docs, build/CI |

## Log

L1 (user, verbatim): "continua con lo pendiente y agrega la actualizacion automatica en base a los realeases del repo"

L2: The updater uses the public GitHub latest-release API and SHA256SUMS, not Tauri signing keys. Opt-out via FIN_DESKTOP_AUTO_UPDATE=0. Release packaging targets AppImage only.
