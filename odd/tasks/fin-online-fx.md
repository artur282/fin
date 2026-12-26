# fin-online-fx

Objective: add online exchange-rate lookup (currencies/FX) to the FX rates UI and keep the rate `source` in the desktop local mirror. Branch: `main`. Issue: #94. Delivery: ask-on-risk. Test runner: web `npm run typecheck && npm run test && npm run build`; desktop `cargo test` (or `cargo check --tests` when GTK/GLib is unavailable).

## Specs

S1. Online rates client. A new web module fetches the latest rates from `https://open.er-api.com/v6/latest/{base}` (no API key, CORS-enabled) using `fetch`. It validates `result === "success"`, a string `base_code` matching the requested base, a `time_last_update_utc` date that maps to a `YYYY-MM-DD` rate date (today UTC when missing/unparseable), and a numeric `rates` map. Rates are converted to integer micros (1 from = `rate_micros / 1_000_000` to) with rounding to the nearest micro; zero/negative/non-finite values are skipped. The source label is `open.er-api.com`. Errors are typed user-facing messages for an invalid currency code, unsupported base, missing pair rate, network failure and malformed response; the API key is never needed or logged.

S2. Per-pair fetch. The FX rates card has a "Fetch online rate" button that uses the entered From/To currencies, fetches that base's latest rates, fills Rate, Rate date and Source with the online quote, and shows a notice; nothing is saved until the user submits "Add FX rate". Missing/invalid From/To shows an inline error and makes no request.

S3. Bulk online update. The FX rates card has an "Update online rates" action that uses the profile base currency (local profile base currency or server user base currency, passed from Settings) and the unique currency codes from active/archived accounts plus existing FX rates (excluding the base). It fetches the base's latest rates once, then for each supported target currency either creates a new rate `base -> target` for the online date with source `open.er-api.com`, or updates the existing rate for the same pair and date (`rate_micros`, `source`) instead of duplicating it. Unsupported/missing currencies are reported as skipped without failing the whole update. All FX/report/forecast/budget query keys are invalidated and the notice reports created/updated/skipped counts; failures show an error banner.

S4. Local mirror FX source parity. Desktop mirror schema migration v5 adds `source TEXT NOT NULL DEFAULT 'manual'` to `fx_rates`; existing rows become `manual`. Apply/upsert (pull/local writes), write validation, backup export/restore (optional `source`, default `manual`, <=40 chars), and offline projections include `source`. `POST /v1/fx-rates` and `PATCH /v1/fx-rates/{id}` in local mode accept `source`; local reads return it. `SCHEMA_VERSION` is 5 and the migration upgrade test covers v4 -> v5 preserving rates.

S5. Tests and docs. Web tests cover the online client (success, date parsing, micros rounding, errors) and FxRatesCard per-pair fetch, bulk update create/update/skip, and error display; offline tests cover `source` create/patch/projection. Rust tests cover migration v5, local write/apply source roundtrip and backup source validation. Update `docs/local-first.md`, `README.md` and ADR 0009 notes where relevant. Commit slices on `main` linked to #94; close the issue when done.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S4 | inline | done | `a37aa43 fix(desktop): persist FX rate source in the local mirror (#94)` — schema v5, writes/apply/backup/offline source parity; cargo lib 141 tests and offline 33 green at that slice |
| T2 | S1, S2, S3 | inline | done | `c83fe9e feat(web): add online exchange rate lookup to FX rates (#94)` — onlineFx client + FxRatesCard fetch/bulk + tests |
| T3 | S5 | inline | done | docs/README/ADR 0009 updated; i18n strings added; final web typecheck/tests 48 files/384 tests/build green; cargo lib 151 + bin 77 passed (2 ignored network) |

## Log

L1 (user, verbatim): "mejora fin con informacion en linea ejemplo
divisas,tipos de cambio,etc
-el boton de sincronizar aparece apesar de que le di en usar este dispositivo
- en opciones no permite ingresar la api key
-la parte del chat de ia es la parte central de la aplicacion(que esa sea la vista predeterminada)
-aparece este error apesar de que le di en usar este dispositivo AI assistance needs a server. Connect Fin to a server to use it.

recuerda que la aplicacion se puede usar de manera local o conectado a un servidor pero si se usa de manera local no me debe pedir nunca que aceda a un servidor"

L2: Issue #94 opened for the online FX/currency aspect. Chosen provider: `open.er-api.com` free endpoint (no API key, CORS `*`, 160+ currencies incl. VES/USD/EUR). Existing local mirror lacked `fx_rates.source`, so migration v5 is included before the UI work.

L3: T1 landed (`a37aa43`): desktop mirror schema v5 adds `fx_rates.source` default `manual`; local writes/apply/backups/offline projections preserve it.

L4: T2 landed (`c83fe9e`): `apps/fin-web/src/lib/onlineFx.ts` (open.er-api.com, payload validation, micros rounding, UTC date) and FxRatesCard **Fetch online rate** (fills form only) / **Update online rates** (creates/updates same pair+date with source, skips unchanged/unsupported, invalidates reports/forecast/budgets), Settings passes base currency for server and local profiles. 5 card tests + onlineFx tests green.

L5: T3 completed: translated all new online FX strings (dictionary + dynamic patterns), updated `docs/local-first.md`, `README.md`, `docs/decisions/0009-multi-currency-fx.md`. Full verification on 2026-12-26: web typecheck ok, Vitest 48 files / 384 tests green, Vite build green; desktop `cargo test --offline --lib` 151 passed and `--bin fin-desktop` 77 passed / 2 ignored network tests. Risk: item 3 (persisted format/sync contract: local mirror schema v5 `fx_rates.source`, backup schema additive field); no migration of server data; covered by migration/backup/offline tests.

L6 (release evidence): Issue #94 closed; docs/roadmap commits `ce4e4c2`, `5eb7941`; release bump `97b932f` (0.8.0, Android versionCode 22); tag `v0.8.0` pushed on `eb651cf`. Release workflow run `52003175631` succeeded: Android APK, py-core wheel/sdist, Linux AppImage, Windows NSIS installer, merged `SHA256SUMS` + `.sig` and GitHub release published. Main CI run `52003173197` failed only the web onboarding timing test (fixed after the tag in `d3e2df4`); all other 7 jobs green. Follow-up CI run `52004926053` on `51bf0ee` passed all 8 jobs (including Fin web and Fin desktop Tauri build).
