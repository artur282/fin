# fin-phase1-reports

Objective: complete the Phase 1 API surface from `docs/plans/02-fin.md` §3.5-3.9 and §7 — subscriptions, budgets, goals, monthly reports, cashflow forecast and CSV imports — on top of the shipped domain/sync core. Branch: `main`. Runner: `make check` (ruff + mypy + pytest in `apps/fin-api`).

## Specs

S1. Subscriptions. `GET /v1/subscriptions?status=&renewing_days=` lists every non-deleted subscription ordered by `next_renewal` asc (default includes detected/confirmed/ignored/cancelled so the UI can undo a decision); `POST /v1/subscriptions/detect` scans the user's expense transactions and returns `{detected, updated, skipped}`; `PATCH /v1/subscriptions/{id}` updates fields; `DELETE /v1/subscriptions/{id}` soft-deletes. Detection groups expense transactions (`amount_minor < 0`) by whitespace-collapsed case-insensitive `counterparty` and currency over the last 36 months, needs at least 3 rows and at least 3 kept rows, keeps rows whose absolute amount is within 20% of the group median, classifies the median day interval (6-8 weekly, 27-32 monthly, 85-95 quarterly, 360-370 yearly), and sets `merchant`, positive `amount_minor` (median), `currency`, `cadence`, `next_renewal` (last date + interval), `confidence` (matched/total*100) and status `detected`. A subscription already `confirmed`, `ignored` or `cancelled` is never overwritten (count it as skipped). Every write goes through `apply_mutation` so it appends a Change row; detection has no mutation_id.

S2. Budgets. `GET /v1/budgets?period=` lists budgets; `POST`, `PATCH /v1/budgets/{id}`, `DELETE` use `apply_mutation`; `GET /v1/budgets/status?month=YYYY-MM&period=` returns `BudgetStatus` computed by `fin_api.services.budgets.budget_status`. A budget with `category_id` counts its whole category subtree; without it counts every expense in its currency and window. `percent = spent*100//amount`; alert is `over` when spent > amount, `warning` when percent >= 80, else `ok`. Defaults: period `month`, month = current month.

S3. Goals. `GET /v1/goals` and `GET /v1/goals/{id}` return `GoalOut` with `progress_minor` = linked account balance (opening + live transactions, via `fin_api.services.balances.account_balance`) or 0 without an account; `POST`, `PATCH`, `DELETE` use `apply_mutation`.

S4. Monthly report. `GET /v1/reports/monthly?month=YYYY-MM&currency=` returns income (positive sum), expenses (absolute negative sum), net, top 5 expense categories by amount (with names), top 5 expense counterparties, active subscription count and normalized monthly total (weekly*52//12, monthly, quarterly//3, yearly//12), budget variance from `budget_status`, and the count of transactions in another currency. No FX conversion: only the requested currency (default user `base_currency`) is summed and `note` says so. `excluded_transactions` must be honest.

S5. Forecast. `GET /v1/forecast?months=3..12&currency=` projects the next N months from the current month. Method `average_of_last_3_months`: average income and expense of the last 3 complete months that have transactions (divide by the number of months considered); `lower_minor`/`upper_minor` are the min/max of those monthly net values; `renewals` lists known subscription renewals per month (detected/confirmed, stepped by cadence, informational only). With no history: method `insufficient_history`, zeros, empty renewals. Never invent data.

S6. Imports. `POST /v1/imports/preview` accepts JSON `{account_id, filename, content, mapping}` where mapping names CSV columns and `date_format`; it stores the import row and returns parsed rows with per-row errors and duplicate flags. `POST /v1/imports/{id}/commit` creates one transaction per valid non-duplicate row via `apply_mutation` (`source="import"`, stable `external_id`: mapped column or sha256 of date|amount|description|counterparty, first 32 hex), skips duplicates, and returns `{created, skipped, errors, status}`. `GET /v1/imports` and `GET /v1/imports/{id}` list history (no file content). Limits: content <= 10 MiB, <= 5000 data rows, account must belong to the user, amount uses a dot decimal with optional thousands separators (also accept a single comma as decimal), currency must match the account. Re-committing the same import creates nothing new.

S7. Quality. Every behavior has a test; ruff, ruff format, mypy strict and pytest pass; sync bootstrap includes subscriptions, budgets and goals; docs (`README.md`, `ROADMAP.md`, `docs/plans/README.md`) reflect the new routes. No secret or personal data.

## Assumptions

- A1: Reports and forecast are single-currency; FX is out of scope (plan §3.6 keeps explicit rates for later).
- A2: Subscription detection is deterministic and server-side; no ML.
- A3: Imports accept a JSON string, not multipart, so the web client can read the file locally.
- A4: Budgets and goals are synced entities; imports are not.
- A5: The 36-month detection window is required so three yearly occurrences fit; a shorter window made the yearly cadence unreachable.
- A6: `GET /budgets` and `GET /budgets/status` return every stored period unless the caller passes `period`; `BudgetCreate.period` defaults to `month`.
- A7: Detection requires at least 3 kept rows after the 20% median band, which is conservative for 3-row groups with a price spike.
- A8: Month labels are restricted to 1900-01..2100-12 so calendar arithmetic cannot overflow; import amounts are restricted to int64 minor units.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | delegated | done | 11 tests, commit d680c7f |
| T2 | S2, S3 | delegated | done | 14 tests, commit ad23d6d |
| T3 | S4, S5 | delegated | done | 17 tests, commit 7a5ad76 |
| T4 | S6 | delegated | done | 38 tests, commit 2a93851 (parent added field-length row errors) |
| T5 | S7 | inline | done | 152 API tests + 57 web tests green; ADRs 0003/0004; README/ROADMAP updated |
| T6 | S7 | delegated | done | web screens for subscriptions/budgets/goals/reports/forecast/imports, commit 06e94a9 + d014e65 |

## Log

L1 (user, verbatim): "Continúa toma la decisión que consideres pertinente"

L2: Decision — publish the verified Phase 1 slice to origin/main, close #11/#12, keep #13/#14 open, and continue with issue #19 (subscriptions, budgets, goals, reports, forecast, imports). Foundation (models, schemas, entity specs, migration 1c38c88cf848, shared services) written inline; four workers run in parallel on disjoint files.

L3: Foundation is green: 59 existing API tests pass after adding the new models, schemas, entity specs, route stubs, bootstrap fields and migration.

L4: Foundation committed as a checkpoint. Seed now also creates two budgets, one goal and a confirmed Netflix subscription (36 transactions, 48 changes, 2 budgets, 1 goal, 1 subscription verified on a scratch database). Four delegated workers are running on isolated test databases: fin_test_subs (T1), fin_test_budgets (T2), fin_test_reports (T3), fin_test_imports (T4).
L5: T2 complete and spot-checked by the parent (14 tests green against fin_test_budgets). Budgets expose list/create/patch/delete plus GET /budgets/status with subtree, currency and window accounting; goals expose CRUD with live account progress and 0 for unlinked, foreign or deleted accounts. Committed separately.
L6: T1 complete and spot-checked by the parent (11 tests green against fin_test_subs). Detection groups by normalized merchant and currency, filters to the 20% median band, classifies cadence, respects protected statuses and writes only through apply_mutation so each run appends Change rows.
L7: T3 complete and spot-checked by the parent (17 tests green against fin_test_reports). Monthly report sums one currency, top categories/counterparties, subscription normalization, budget variance, excluded count and the FX note; forecast averages the last three complete months with a min/max band and cadence-stepped renewals.
L8: T4 complete and spot-checked by the parent (38 tests green against fin_test_imports). Preview/commit is idempotent by external id, isolates each insert in a savepoint, and the parent added row-level length validation for counterparty and external_id so preview and commit agree. All four API units are now integrated.
L9: End-to-end verification against the real API and fin_dev: login, detect found 4 subscriptions (Landlord, Mercadona, Netflix, Metro; 1 group skipped), budget status counted 21450 of 40000 groceries (53%, ok), goal progress 1,500,000 from the savings account, monthly report 370000 income / 126524 expenses / 243476 net, forecast 3 based months over 6 months, CSV preview 2 rows, commit created 2 and re-commit created 0. ADRs 0003 and 0004 committed.
L10: T6 complete and verified in the browser against the real API and PostgreSQL. Subscriptions page listed the 4 detected subscriptions, detect reported updated 4/skipped 3, and Confirm changed Landlord to Confirmed. Budget create for Housing (950 of 1200, 79%, on track) and delete worked. Reports switched to November 2026 (3700 income / 1222.49 expenses / 2477.51 net) and showed real top categories, counterparts, subscription total, budget variance and the FX note. Forecast switched 6 -> 3 months and re-rendered the chart and table. Imports read a local CSV, previewed 2 valid rows, committed (created 2) and showed the history; the transactions appeared in the ledger. No console errors on any page. 50 web tests, typecheck and production build green.

L12: Independent verification (gentle-ai-verify) returned S1-S6 met, no blockers, clean migration upgrade/downgrade and no cross-user leak. Advisories fixed: the yearly cadence was unreachable under the 18-month window (now 36 months, with a yearly test), month labels are bounded to 1900-2100 (9999-12 is a 400, not a 500), import amounts beyond int64 are row errors, and detection now matches a stored merchant with irregular whitespace. The verifier's 10-test contract suite is committed as tests/test_phase1_reports_contract.py (one probe adjusted to the 36-month window). Full check: 59 py-core + 152 API + 57 web.
