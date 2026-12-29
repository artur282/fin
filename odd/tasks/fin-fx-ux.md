# fin-fx-ux

Objective: make the Settings FX rates card (Tipos de cambio) simple to understand and practical: show the default currency and the other currencies in use, one primary online update for those currencies, a plain manual form anchored to the default currency with a live `1 FROM = RATE TO` preview, a readable grouped rate list without raw micros, and a localized delete confirmation. Branch: `main`. Issue: #104. Delivery: ask-on-risk. Test runner: web `npm run typecheck && npm run test && npm run build` in `apps/fin-web`; Android `./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest`; full `make check` at closure (or the available Windows equivalents).

## Specs

S1. Plain-language card. The web/desktop `FxRatesCard` keeps the title "FX rates" and explains in one sentence that reports and budgets convert other currencies to the default currency with these rates. It shows `Default currency: BASE` and `Other currencies in use: ...` derived from `onlineTargetCurrencies` (account currencies + existing rate currencies, excluding base). When no valid default currency is provided, it shows "Set a default currency first to use FX rates." and hides the online update action.

S2. One primary online update. When a default currency is set and other currencies are in use, a primary "Update online rates" button fetches `open.er-api.com` once for the base, creates or updates `BASE -> target` rates for the provider's UTC date with source `open.er-api.com`, skips unavailable/unchanged currencies and never fetches in the background. The notice names the saved currencies and any unavailable ones; errors show the error banner. If nothing changed it says the online rates are already up to date. Reports/forecast/budgets/fx query keys are invalidated.

S3. Simple manual add. The manual form shows From currency (prefilled with the default currency), Rate (hint `1 FROM = ? TO`) and To currency (all 3-10 char codes editable, with datalist suggestions), a live preview `1 FROM = RATE TO` when the input parses, and a "Date and source" disclosure with Date (default today) and optional Source (default `manual`, <= 40 chars). Submit validates and creates the rate via `createFxRate` with integer micros, then resets the form. "Fetch online rate" validates From/To, fills Rate, Rate date and Source from the online quote for that pair and shows a notice without saving.

S4. Readable rate list. Rates are grouped per `from -> to` pair, latest date first, groups sorted by pair; each row shows `1 FROM = RATE TO` with formatted date (`formatDate`) and source, never raw micros. Older rates of a pair collapse under an "N earlier rate(s)" disclosure. Delete keeps the accessible name `Delete FX rate FROM/TO DATE`, confirms with a localized message naming the rate and date (`t()`), and deletes.

S5. Localization. Every new or changed UI string has an ES dictionary entry or pattern; obsolete FX card patterns/entries (Effective ... micros, 1 from currency equals..., online rates for ... created/updated/skipped, no other currencies to update from...) are removed with their tests. i18n tests cover the new composed strings.

S6. Tests, docs and Android parity. Web tests cover the card (currencies in use, online update create/update/skip/notice, per-pair fetch fills form, manual add + preview + validation, grouped list + older rates, localized delete, missing base) and SettingsPage FX server/local flows. `docs/local-first.md`, `README.md` and ADR 0009 notes describe the simplified card. Android parity keeps the same vocabulary and base-first defaults in the FX card/dialog and updates its tests. Commits on `main` linked to #104; close the issue when done.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S5 | inline | done | `5260a96 feat(web): simplify the FX rates card around the default currency (#104)` — FxRatesCard rewrite, groupRatesByPair in lib/fx, ES dictionary/patterns, FxRatesCard + SettingsPage + fx + i18n tests; web typecheck/test 50 files 411 tests/build green |
| T2 | S6 | inline | done | `d68d381 feat(android): align the FX rates card with the simpler base-first flow (#104)` — Android card copy, `1 FROM = RATE TO` rows, base-first dialog + preview, ES dictionary/patterns (incl. delete dialog); docs updated (`README.md`, `docs/local-first.md`, ADR 0009, `ROADMAP.md`); Android `assembleDebug` + `testDebugUnitTest` green; web full typecheck/50 files 411 tests/build green |

## Log

L1 (user, verbatim): "la parte de Tipos de cambio
haz la que sea mas sencilla de usar y dale un uso mas practico como esta actualmente el usuario no entiende como se usa"

L2: Issue #104 opened. Design decisions: keep arbitrary from/to pair capability (no cross-pair triangulation in Fin) while prefilling the default currency on the left; group the list per pair with older rates collapsed; keep the online endpoint and ADR 0009 rules unchanged.

L3: T1 landed (`5260a96`): web FxRatesCard shows the default currency and other currencies in use, one primary Update online rates action with saved/unavailable notice, manual form (From prefilled with the default currency, Rate hint `1 FROM = ? TO`, To, live preview, Date/Source under Date and source) plus per-pair Fetch online rate, grouped readable rate list without micros, localized delete confirmation; ES dictionary/patterns updated (obsolete FX micros/created-updated-skipped patterns removed); web typecheck, 50 files / 411 tests and Vite build green.

L4: T2 landed (`d68d381`): Android FxRatesViewModel exposes the base currency in state and prefills it as From on create; FxRatesCard shows the base-currency description, rows as `1 USD = 0.8 EUR` + date, dialog fields From/Rate/To/Date with live `1 FROM = RATE TO` preview (`Up to 6 decimal places.` otherwise); ES dictionary and patterns cover the base-currency description, hint and delete dialog; FxRatesViewModelTest/LocalizedTextTest and full `:app:assembleDebug :app:testDebugUnitTest` green.

L5: Docs recorded (README, docs/local-first.md, ADR 0009 note, ROADMAP). Risk: none (UI/copy only on web/desktop and Android; no API, sync, backup, CLI or persisted-format contract changed); web tests cover validation, online update and delete behavior; Android VM/unit tests cover state and localization.

L6 (closure): Issue #104 closed 2026-12-29. All commits pushed on `main`: `5260a96`, `d68d381`, docs in `bd79dd7` (release bump done by the concurrent #105 session picked up the docs edits) and `1c3a568` (feature doc). Release tag `v0.9.1` (on `bd79dd7`) includes the FX card changes; release workflow run in progress at closure. Combined web re-run at HEAD: typecheck ok, 50 files / 411 tests green (one transient failure on the first run right after the concurrent #102 commit; two full reruns green), Vite build ok. Android: `:app:assembleDebug` + full `:app:testDebugUnitTest` green.
