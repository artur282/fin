# Fin Android

First Android client for Fin: a Kotlin + Jetpack Compose scaffold with the Señal
design system. It signs in against the FastAPI service, keeps tokens encrypted on
the device and reads account balances and the monthly report.

This is the first Android slice, **not** milestone #16 complete. There is no
offline store and no sync yet; see [Limits](#limits).

## Requirements

- JDK 17 or newer (built and verified with Java 21).
- Android SDK at `ANDROID_HOME` or in `local.properties`:
  - platform `android-37.0` (compileSdk 37, Android 17)
  - build-tools `36.0.0`
- Gradle is provided by the wrapper (9.7.1); no system Gradle is needed.
- Versions: AGP 9.4.0, Kotlin 2.4.20, Compose BOM 2026.09.00, Ktor 3.6.2.
  AGP 9 compiles Kotlin itself, so no `kotlin-android` plugin is applied; the
  KGP version is pinned on the root buildscript classpath.

## Build and test

```bash
cd apps/fin-android
./gradlew :app:assembleDebug        # APK
./gradlew :app:testDebugUnitTest    # JVM unit tests
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Run

```bash
# Emulator already running and visible to adb:
./gradlew :app:installDebug
adb shell am start -n com.artur282.fin/.MainActivity
```

Or install the APK directly:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### API base URL

The default is `http://10.0.2.2:8000`, which is the host machine's loopback as
seen from the Android emulator. The login screen lets you override it; the value
is stored with the session and reused for every request. To change the compiled
default for a physical device on the LAN:

```bash
./gradlew :app:assembleDebug -Pfin.apiBaseUrl=http://192.168.1.10:8000
```

Cleartext HTTP is allowed in `res/xml/network_security_config.xml` because the
development API is plain HTTP. A production build must use HTTPS and restore the
platform default policy.

## What works

- **Login** — `POST /v1/auth/login` with email and password. Server errors are read
  from the API envelope (`error.code`, `error.message`, `error.request_id`) and
  shown on screen; validation errors never leave the device.
- **Token storage** — access and refresh tokens live only in
  `EncryptedSharedPreferences` (AES-256-SIV keys, AES-256-GCM values, key from the
  Android Keystore). Tokens are never logged, never rendered and never put in UI
  state.
- **Dashboard (Home)** — `GET /v1/accounts/balances` and
  `GET /v1/reports/monthly` with `Authorization: Bearer`. Shows the total per
  currency, income/expenses/net for the current month and the account list.
- **401 refresh** — on `401` with `code == "unauthorized"` the client calls
  `POST /v1/auth/refresh` once with the stored refresh token (serialised by a
  mutex; the server rotates the token) and replays the request. If the refresh
  fails the tokens are cleared and the login screen reports an expired session.
- **Reports** — the monthly report: income, expenses, net, top categories,
  subscriptions and the API note.
- **Moves** — honest read-only placeholder; the transaction list is not part of
  this scaffold.
- **Settings** — email, API URL and sign-out. Sign-out revokes the device through
  `POST /v1/auth/logout` when reachable and always clears the local tokens.

## Limits

- **No Room, no WorkManager, no offline outbox.** Every screen reads from the API;
  when the API is unreachable the app says so instead of showing stale numbers.
  Offline reads and a mutation queue belong to the Android sync milestone.
- No transaction list, filtering, editing or categorisation yet.
- No biometric re-authentication and no app-level PIN.
- `androidx.security:security-crypto` is deprecated upstream. The store is
  isolated behind `data/auth/TokenStore.kt`; migrating it to a Keystore-backed
  DataStore is a contained follow-up.
- No device or refresh-token management UI, no registration, no password reset.

## Señal

Source of truth: `design/senal/tokens.json`. Applied in `ui/theme`.

| Token | Value | Use |
| --- | --- | --- |
| paper | `#FFFFFF` | surfaces |
| ink | `#111111` | text, borders, danger button |
| signal | `#E23B2E` | single accent, expenses and negatives |
| positive | `#0A6B3D` | income and positive net |
| warning | `#B36B00` | reserved for warnings |
| lightGray | `#F4F4F4` | quiet surfaces, dividers |

- Zero corner radius, 2 dp ink borders, no shadows or tonal elevation.
- Labels uppercase at 10 sp/700/0.14em; page titles uppercase at 30 sp/900.
- Typeface: **Archivo** (SIL OFL), six static weights bundled in `res/font`.
  License: `assets/licenses/archivo-OFL.txt`.
- Bottom navigation is an ink bar with paper labels and a signal-red marker.

## Layout

```
app/src/main/java/com/artur282/fin/
  FinApp.kt                  application + hand-rolled container
  MainActivity.kt            edge-to-edge host
  data/SessionRepository.kt  session state and sign-out
  data/auth/TokenStore.kt    encrypted token storage
  data/api/                  Ktor client, DTOs, error envelope
  domain/                    Money and BaseUrl (pure Kotlin, unit tested)
  ui/                        theme, Señal primitives, one package per tab
app/src/test/java/com/artur282/fin/
  MoneyTest.kt  BaseUrlTest.kt
```
