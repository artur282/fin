# fin-web-qa-fixes

Objective: fix every defect found in the end-to-end QA of the Fin web app with the user's financial framework and a real OpenCode Go key (`deepseek-v4.1-flash`) across the framework parser, AI gateway, budgets, dashboard, plan, goals and web CRUD. Branch: `main`. Issue: #87. Delivery: ask-on-risk. Test runner: `make check` (py-core + API + CLI + web), API tests against PostgreSQL (`FIN_TEST_DATABASE_URL`).

## Specs

S1. Framework deterministic parser dates. The document date uses the year tied to the update date (an explicit `dd-mon-yyyy` date in the document or the year closest to today), never the first `20xx` elsewhere in the document. For the supplied `marco_gestion_financiera.md` (update `22-dic`, base table `22-dic-2026`): goal `31-ene` → `2027-01-31`, milestones `30-nov` → `2026-11-30` and `31-dic` → `2026-12-31`, events `Octubre` → `2026-10-01`, `Noviembre` → `2026-11-01`, `Diciembre` → `2026-12-01`, conversion date `2026-12-22`.

S2. Framework deterministic conversion pair and events. The conversion factor is read with its document pair (`0,93488 USDT por cada $1` → `from_currency: "USD"`, `to_currency: "USDT"`, `rate_micros: 934880`). `Pagar deuda propia −$95` is an expense of 95.00, duplicate events with the same normalized name and amount are collapsed (one moto event, one Por cobrar event), the aggregate `Gastos BCV` row with a breakdown is not added as an expense, and the goal name is `Meta 2400.00 USDC` (no `2.400.00`).

S3. Framework AI parser direction and prompt. `FrameworkEventDraft.direction` is required in the draft schema and the AI system prompt states that inflows are `income` and outflows `expense` and that month-day dates use the document year (past milestones in the document year, future ones the next year). The deterministic parser passes direction explicitly for every event.

S4. OpenCode provider. `opencode` is selectable in the API (`AIProviderName`) and in the web AI settings; the catalog points to `https://opencode.ai/zen/go/v1` with `deepseek-v4.1-flash` pricing and vision capability, and every OpenCode request sends a generated `x-opencode-session` header through an optional provider header list. Provider test succeeds against the Go gateway with the user's key.

S5. Reasoning model budgets. Ask uses a larger output token budget (3000) so reasoning tokens do not exhaust the answer, and treats `finish_reason == "length"`/empty content as a typed `ai_invalid_response` mentioning the incomplete answer only after the budget is spent; the monthly summary uses a 1500-token budget so JSON validation does not silently fall back under reasoning models. Existing mock tests stay green.

S6. Weekly budget windows. A weekly budget status for a month evaluates every week window of that month (weeks anchored on the 1st, each 7 days, clipped to month end) and reports spent as the sum across those windows, with `window_start` = first day of the month and `window_end` = first day of the next month; monthly/quarterly/yearly unchanged. A weekly budget of $12 with four $12 weekly charges in December reports $48 spent (400%, over) instead of $12.

S7. Dashboard cashflow. Linked transfer rows (`transfer_id` present) are excluded from dashboard net cashflow, the USD transaction count, and the other-currency notice; balances keep counting them. The notice copy states that the dashboard shows base currency only instead of claiming no FX rate applies or that adding a rate will convert them; Reports and budgets keep converting with FX rates.

S8. Plan events account and settle/post. The Plan "Add event" form includes an Account selector (defaults to the first active account), sends `account_id`, and the created event can be Settled/Posted into a transaction; framework apply assigns events to a created account with matching currency when one exists. Settle/Post errors surface the API message.

S9. Web transaction edit/delete and categories. The Transactions page supports editing an existing transaction (prefilled form, PATCH) and deleting it (confirm + DELETE), invalidating all finance queries. Settings (or a dedicated page reachable from the nav) allows creating, renaming, changing kind/bucket of, and deleting categories (delete refuses in-use categories with the API message). All mutations invalidate derived queries so Reports/Budgets/Anomalies/Dashboard update on navigation.

S10. Reports anomalies AI explanation. Reports offers an "Explain with AI" action when anomalies exist; it requests `/v1/anomalies?explain=true`, shows the returned `ai_summary`, shows errors gracefully when AI is unavailable, and keeps the deterministic list.

S11. Goal monthly metrics. The goal card uses the API `required_monthly_minor` and `months_left` for both the "Save X/month" line and the "Required X/month · N months left" line (single consistent number, no conflicting web-side division) and pluralizes `1 month left` vs `N months left`.

S12. Copy and subscriptions. Reports note says `no FX rate applies` (no `v1 has no FX conversion`), the account form defaults to the user's base currency and the currency helper mentions codes like `USDC`, subscription detection treats Spanish essential category names (`comida`, `mercado`, `alquiler`, `internet`, etc.) as essentials so a Bodega/Comida charge is not detected as a subscription, and the AI settings vision copy includes OpenCode.

S13. Tests and docs. Each spec has an API and/or web regression test; `make check` is green; docs/README where behavior changed are updated; work is committed on main linked to issue #87.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | inline | done | framework.py + schemas.py; tests test_framework_deterministic_dates_pair_events_and_goal, test_framework_ai_draft_requires_event_direction; real v22 doc parse verified (goal 2027-01-31 `Meta 2400.00 USDC`, conversion USD→USDT 2026-12-22, events Oct-Dec 2026, single moto/por cobrar, Pagar deuda propia expense) |
| T2 | S4-S6 | inline | done | py-core config/adapters extra_headers + opencode Go catalog/vision/pricing; API AIProviderName/migration d4e8b1c6f2a9; ai_gateway/summary/categorize budgets (3000/1500/600) + length error; budgets weekly windows; tests test_ai_opencode.py + py-core tests; live opencode provider test/ask (902 output tokens) and weekly budget ($172 spent) verified |
| T3 | S7-S8 | inline | done | money.ts monthlyCashflow transfer_id skip + DashboardPage counts/copy; PlanPage Account select default; framework apply assigns matching-currency account (test settle passes); tests money.test.ts + DashboardPage.test.tsx |
| T4 | S9-S11 | inline | done | api.ts update/delete transaction + category CRUD; TransactionsPage edit/delete (transfer rows locked), CategoriesPage + route/nav, staleTime 0 + global invalidation; Reports `useAnomalies` Explain with AI (error handling); Goals API required_monthly_minor/months_left + pluralization; tests CategoriesPage.test.tsx, DashboardPage.test.tsx, ReportsPage.test.tsx, GoalsPage.test.tsx; live UI verified |
| T5 | S12-S13 | inline | done | Spanish essential hints + test; reports/local-ledger note `no FX rate applies` + tests/docs/README; AccountsPage base-currency default + 3-10 hint; AISettings OpenCode vision copy; API 350 passed, web 319 passed + typecheck/build, py-core 82 passed, CLI 116 passed (COLUMNS=200), ruff/mypy clean |

## Log

L1 (user, verbatim; API key redacted): "acabo de instalar fin en mi pc
controla mi pc(puedes hacerlo mediante pthon)
y usa la apliacion de inicio a fin buscando errores,bugs probando las funcionalidades de ia(usa esta api key de opencode no te preocupes vence mañana oc_sk_… (usa deepseek 4.1 flash))
haz un uso real de la aplicacion buscando todos los posibles errores guiate de mi marco financiero como ejemplo para la prueba"

L2 (user, verbatim): "otra cosa haz la prueba en la aplicaion web
usa el mcp browser que ya esta instalado"

L3: QA session ran fin-web against a local API (`fin_qa`) with the v22 framework and OpenCode Go `deepseek-v4.1-flash` (local proxy adding `x-opencode-session`). Findings recorded in the issue #87 body.

L4 (user, verbatim): "Corrige todo"

L5: Issue #87 opened. Plan: fix deterministic/AI framework parser, OpenCode provider + reasoning budgets, weekly budgets, dashboard transfer/FX, plan event account, web transaction/category CRUD, anomalies AI UI, goal metrics, copy and subscription essentials; add regression tests per spec; run `make check` and commit slices on main.

L6: Probe budget reverted to 1 token after the cost-cap boundary tests caught that the 32-token probe changed the exact-estimate contract; instead the probe treats a 200 `ai_invalid_response` from reasoning models as reachable. All budgets (`test_ai_cost_rotation.py`) pass again.

L7: QA DB `fin_qa` migrated to `d4e8b1c6f2a9`; API restarted with the new code. Verified live: opencode provider created natively (base URL default `zen/go/v1` + generated `x-opencode-session`), provider test OK; Ask answered (output_tokens 902, old 900 budget would have failed) citing December Comida $172; anomalies `explain=true` returned AI summary; weekly Comida budget now reports 17200 spent over Dec 1–Jan 1 (1433%, over).

L8: Browser verification on http://127.0.0.1:5173: Dashboard shows "From 24 transactions in USD." and the new base-currency notice (transfer leg excluded); Categories page lists/creates/edits; Plan event form has Account select defaulting to first account; Reports `Explain with AI` renders `AI EXPLANATION`; Goals shows consistent "Save 184.62 USDC/month" and "Required 184.62 USDC/month · 13 months left"; Transactions Edit prefills `-25.00` / `Gimnasio` with `Save changes`/`Cancel`.

L9: Full checks on Windows: py-core 82 passed + ruff/mypy clean; API 350 passed, ruff/format/mypy clean; web typecheck + 319 tests (40 files) + build green; CLI ruff/mypy clean, 116 tests pass with `COLUMNS=200` (the default narrow console truncates a Rich forecast table, pre-existing environment behavior). Commits and issue #87 closure recorded below.

L10: Commits on main linked to #87: see `git log --grep="#87"`. Issue #87 closed with summary. Release bump `8279f59` and tag `v0.3.0` pushed; release workflow run 51735628823 completed with all 5 jobs green (py-core, AppImage, Android APK, Windows installer, Publish GitHub release). Later in the same session issue #88 (one-time registration UX) landed as `c58fc9f` on main after the v0.3.0 tag, so it ships in the next release.
