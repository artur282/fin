# fin-desktop-shell

Objective: first Tauri 2 desktop slice. Wrap the existing Fin web build in a native window (Señal UI already included) and prove the WebKitGTK build with the Flatpak GNOME SDK sysroot. Offline SQLite outbox and conflict UI remain for the rest of #15.

## Specs

S1. apps/fin-desktop contains a Tauri 2 project (src-tauri + package.json) that loads the existing apps/fin-web build. No UI duplication and no fin-web/API edits.
S2. The native window uses productName Fin, identifier com.artur282.fin, title Fin, 1280x800 with sensible min size; Señal comes from the web build.
S3. Build with the Flatpak GNOME SDK WebKitGTK sysroot. No system package installation; disable Tauri features that need unavailable appindicator/rsvg libraries if necessary.
S4. Verify cargo build and the Tauri CLI build (no bundle) with the SDK env; report exact commands/results. Frontend build/typecheck stays in fin-web.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | in progress | apps/fin-desktop worker |
| T2 | S4 | inline | pending | parent build/docs/CI/#15 |

## Log

L1 (user): use the Cloudflare MCP for the VPS; WebKitGTK is solved in OxideZap.

L2: Cloudflare has 0 zones/0 tunnels and no VPS host/SSH/domain; VPS deploy is blocked on those. Desktop proceeds with the Flatpak GNOME SDK WebKitGTK 2.54.3 sysroot.
