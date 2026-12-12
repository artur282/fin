#!/usr/bin/env bash
# Build the Tauri desktop shell against the Flatpak GNOME SDK WebKitGTK.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${DESKTOP_SDK:-}"
if [ -z "$SDK" ]; then
  SDK=$(ls -d "$HOME"/.local/share/flatpak/runtime/org.gnome.Sdk/x86_64/*/*/files 2>/dev/null | tail -1 || true)
fi
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  echo "Set DESKTOP_SDK to the Flatpak GNOME SDK files directory." >&2
  exit 1
fi
mkdir -p /tmp/opencode/gnome-sdk
ln -sfn "$SDK" /tmp/opencode/gnome-sdk/usr
export PKG_CONFIG_PATH="$SDK/lib/x86_64-linux-gnu/pkgconfig:$SDK/lib/pkgconfig"
export PKG_CONFIG_SYSROOT_DIR=/tmp/opencode/gnome-sdk
export RUST_FONTCONFIG_DLOPEN=1
# Do not export LD_LIBRARY_PATH: the SDK glibc poisons host tools.
cd "$ROOT/apps/fin-desktop"
npm run build:no-bundle
