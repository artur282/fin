# fin-android-update

Objective: add GitHub-release update checking to the Android client, keeping desktop and VPS updaters as the other two surfaces required by the user.

## Specs

S1. Check. On demand from Settings and once on app start, query the latest public GitHub release of artur282/fin (override via a constant or BuildConfig if needed), skip drafts/prereleases, parse tag vX.Y.Z and compare it with BuildConfig.VERSION_NAME.

S2. Artifact. Find the .apk asset and SHA256SUMS in the release, download the APK to the app cache, verify its SHA-256 against the checksum file, and expose the verified file through a FileProvider.

S3. Install prompt. Start the system package installer with ACTION_VIEW and application/vnd.android.package-archive, FLAG_GRANT_READ_URI_PERMISSION and REQUEST_INSTALL_PACKAGES. The user must allow unknown sources; never install silently. Show current version, available version, download progress and errors in Settings.

S4. Tests. Unit tests for semver comparison, asset selection and SHA-256 parsing; assembleDebug and testDebugUnitTest green; no new Gradle deps if the existing Ktor/serialization/androidx.core cover it.

S5. Release asset. The parent adds an Android job to the release workflow that uploads the APK (and checksumers) to the GitHub release. A stable signing key is required for real over-install updates; document that limitation.

## Assumptions

A1: Personal distribution outside Play Store; Android will show the unknown-sources flow.
A2: The APK asset is named *.apk and SHA256SUMS is present.
A3: No silent/background installation; the user confirms the system installer.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | in progress | Android updater worker |
| T2 | S5 | inline | pending | release workflow APK asset, docs |

## Log

L1 (user, verbatim): "la Actualización automática  debe ser tanto en desktp en la vps como en android"

L2: Desktop GitHub-release updater is already implemented (bc578d7). VPS update script and systemd docs were added. This slice adds Android checking/downloading/install prompt; release APK asset follows.
