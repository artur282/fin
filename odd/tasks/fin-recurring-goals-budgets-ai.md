# fin-recurring-goals-budgets-ai

Objective: carry recurring expenses/subscriptions and recurring income through API, desktop local mirror, web UI and AI drafts, and make budget planning (suggestions) and goals work locally and with AI. Branch: `main`. Issues: #100 (banner), #101 (this feature). Delivery: ask-on-risk. Test runners: `make check` in CI; desktop `mbx test --offline --lib` and `--bin fin-desktop`; web `npm run typecheck && npm run test && npm run build`.

## Specs

S1. Banner localization (#100). `UpdateBanner` builds the web update sentence and the desktop-restart sentence with `t()` templates; ES shows "Nueva versión vX disponible." and "Versión X instalada. Reiniciá Fin para usarla." Tests cover both.

S2. Subscription direction across stacks (#101). Subscriptions carry `direction` (`expense` default, `income`): API model + Alembic migration + `SubscriptionCreate`/`Update`/`Out` + `subscription_payload`, detection keeps creating `expense`; desktop local mirror schema v7 adds the column (default `expense`, CHECK) with migration preserving rows; apply/write/backup/validation carry it; web types/offline projections/writer include it; backups roundtrip it.

S3. Manual subscription CRUD. API `POST /v1/subscriptions` creates through `apply_mutation` (201, `SubscriptionOut`); web Subscriptions page adds a create/edit form (direction expense/income, merchant/name, positive amount, currency, cadence, next renewal, status confirmed default) working in local and server profiles; list shows direction labels; detection action stays server-only with a localized local notice; ES copy and tests.

S4. Local budget suggestions. The offline layer serves `GET /v1/budgets/suggestions?months=N` from the local ledger with the API rule (base-currency expenses in the last N months, rounded monthly average to the next 100 minor units, existing monthly budget match, sorted by average then category name); Budgets page shows suggestions in local mode and "Use suggestion" works; tests compare rule cases.

S5. AI compatibility. Ask context includes goals on the server (local already does) and subscription direction; proposed actions add `create_subscription`, `create_goal` and `create_budget` in both the server gateway and the local Ask: validated drafts (real currency, positive amount, cadence/period, dates, real account/category ids), system prompts updated, `AIProposedAction` extended (`period` for budgets, `recurrence` carries cadence), Ask draft cards render and confirm each kind through the existing REST/local endpoints. Tests cover local drafts, server finalize and AskPage confirm flows.

S6. Docs, verification and release. Update README, ROADMAP and docs/local-first.md; run desktop and web suites; push, CI green, bump to 0.9.0 and release; smoke test the installed Windows app with real AI.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | UpdateBanner sentences use t() templates; ES patterns added; tests updated |
| T2 | S2 (API + desktop) | delegated | done | API: Subscription.direction + migration a3f7c1e9d2b6, POST /v1/subscriptions, payload/tests; desktop: mirror schema v7, apply/backup/tests (`mbx test --offline --lib` 157 passed, `--bin` 77 passed / 2 ignored) |
| T3 | S3, S4, S5 (web) | inline | done | SubscriptionsPage create/edit/direction/local notice, offline `/v1/budgets/suggestions`, AskPage drafts + confirm, local-ai finalize + prompt + schema, budget suggestions enabled in local mode |
| T4 | S5 (API + web) | delegated + inline | done | server ai_gateway goals context, subscription direction, `create_subscription`/`create_goal`/`create_budget` schema + finalize + tests; web tests (offline, local-ai, AskPage, SubscriptionsPage, i18n) green; web suite 50 files / 403 tests |
| T5 | S6 | inline | done | CI 8/8 green on 8c5ac7b; v0.9.0 released (tag b22b9c9, Release run 52413837249 green) with all assets; installed app auto-updated 0.8.2 → 0.9.0 and live smoke confirmed manual recurring income creation, local budget suggestions ($15/mes Servicios, $4/mes Supermercado), IA real creating budget/goal/recurring-income drafts and confirming them; two leftover card strings fixed in 66039f4 and released as v0.9.1 (tag bd79dd7) |

## Log

L1 (user, verbatim): "Ok corrige lo del banner además de eso haz lo siguientes mejoras y verificaciones de funcionalidades 
Gastos recurrentes y suscripciónes
ingresos recurrentes
Metas y planificación de presupuestos
Todo lo anterior compatible con la IA"

L2: Issues #100 and #101 opened. Scope: subscription direction + manual CRUD, local budget suggestions, AI context/drafts for subscriptions, goals and budgets, banner fix.

L3 (verification): CI run 52412323450 green 8/8 (API tests with Postgres, desktop, web 50 files / 403 tests, Android, security audit). Local: desktop lib 157 + bin 77 (2 ignored), web typecheck/build/tests green, API ruff/mypy clean.

L4 (release + smoke): v0.9.0 tag b22b9c9, Release 52413837249 green (apk, AppImage, Fin_0.9.0_x64-setup.exe, py_core 0.9.0, SHA256SUMS + sig). Installed Windows app auto-updated 0.8.2 -> 0.9.0; live smoke via CDP: banner fully Spanish ("Nueva versión v0.9.0 disponible."), manual recurring income Sueldo $500 created and shown as INGRESO RECURRENTE, local budget suggestions visible, AI (OpenCode deepseek-v4.1-flash) produced and confirmed create_budget ($100 Supermercado), create_goal (Meta 1200 USD) and create_subscription (Sueldo $600) drafts with Spanish toasts. Leftover subscription card strings fixed in 66039f4; v0.9.1 tag bd79dd7 (issues #102 typo in commit message, tracked in #105).
