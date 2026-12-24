# Release signing

Fin releases carry two signatures:

- **Desktop**: the release workflow signs `SHA256SUMS` with an Ed25519 key and
  publishes `SHA256SUMS.sig` (hex). The merged checksum file covers the Linux
  AppImage, the Windows NSIS installer (`Fin_<version>_x64-setup.exe`), the
  Android APK and the py-core artifacts. The updater embeds the public key
  (`apps/fin-desktop/src-tauri/src/updater.rs`) and refuses any release whose
  signature does not verify the exact checksum bytes. The Windows installer is
  not Authenticode-signed.
- **Android**: the release workflow builds `:app:assembleRelease` signed with a
  stable PKCS12 keystore and verifies it with `apksigner` before publishing. An
  over-install only works while every APK uses that key.

## Where the private material lives

Never commit private keys. They live outside the repository:

| File | Purpose |
|---|---|
| `~/.local/share/fin-keys/fin-release.jks` | Android release keystore (PKCS12) |
| `~/.local/share/fin-keys/fin-release.properties` | store/key password and alias |
| `~/.local/share/fin-keys/desktop-signing.pem` | Ed25519 updater signing key |
| `~/.local/share/fin-keys/desktop-signing.pub.pem` | public key (also committed under `apps/fin-desktop/src-tauri/keys/`) |

Back up the whole directory somewhere safe and offline. Losing the Android
keystore breaks in-place updates; losing the updater key forces a new public key
in a shipped build.

## GitHub Actions secrets

The release workflow reads:

- `ANDROID_KEYSTORE_BASE64` — base64 of `fin-release.jks`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS` (`fin-release`)
- `ANDROID_KEY_PASSWORD` (same as the store password for PKCS12)
- `DESKTOP_SIGNING_KEY_BASE64` — base64 of `desktop-signing.pem`

## Local builds

Android release signing is automatic when `fin-release.properties` exists, or
explicit through `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` (or
`ANDROID_SIGNING_PROPERTIES` pointing at another properties file). Without a
keystore the release variant stays unsigned; it is never silently debug-signed.

Desktop signing happens only in the release workflow; to reproduce locally:

```bash
openssl pkeyutl -sign -inkey ~/.local/share/fin-keys/desktop-signing.pem \
  -rawin -in SHA256SUMS -out SHA256SUMS.sig.bin
xxd -p -c 256 SHA256SUMS.sig.bin > SHA256SUMS.sig
openssl pkeyutl -verify -pubin -inkey apps/fin-desktop/src-tauri/keys/updater-signing.pub.pem \
  -rawin -in SHA256SUMS -sigfile SHA256SUMS.sig.bin
```

## Version bumps for a release

Update all shipped versions together:

1. `packages/py-core/pyproject.toml`
2. `apps/fin-desktop/src-tauri/Cargo.toml` (the updater compares it with the tag)
3. `apps/fin-desktop/src-tauri/tauri.conf.json`
4. `apps/fin-web/package.json` and `apps/fin-desktop/package.json` (plus their lockfiles' root version)
5. `apps/fin-android/app/build.gradle.kts` (`versionCode` and `versionName`)

Then commit `chore(release): bump ... to X.Y.Z`, tag `vX.Y.Z` on a green commit
and push the tag. Never reuse a tag.
