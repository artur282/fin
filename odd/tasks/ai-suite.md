# AI improvements suite (issues #63-#68)

Objective: ship six bounded AI/insight features on the existing optional AI gateway while keeping the deterministic core working without a key.
Branch: main (work units as commits). Delivery strategy: ask-on-risk. Test runner: make check (pytest, ruff, mypy, vitest, vite build).

## Specs

- S1 (issue #63): Learn categorization rules from manual category corrections. Rules are keyed by normalized counterparty and are checked before history, name and AI suggestions. Suggestion source adds `rule`. Endpoints list/delete rules; bulk categorize uncategorized transactions with suggestion preview.
- S2 (issue #64): `POST /v1/ai/ocr` additionally returns `suggested_category_id`, `suggested_category_name`, `suggested_category_confidence`, `suggested_category_source` and `duplicate_transactions`. Web Receipts page prefills the suggested category and warns about possible duplicates.
- S3 (issue #65): `POST /v1/imports/infer-mapping` infers delimiter, date/amount/optional columns and date format from headers and samples, deterministic rules first and optional AI fallback. Import mapping gains opt-in `normalize_counterparty` applied during preview and commit. Web Imports page can infer mapping and toggle normalization.
- S4 (issue #66): `POST /v1/ai/ask` uses a bounded read-only tool loop (recent_transactions, category_totals, budget_status, list_subscriptions, forecast) with validated citations; response includes `tools_used`. Mock provider behavior stays compatible.
- S5 (issue #67): `GET /v1/anomalies` deterministically detects duplicate transactions, unusual expenses and subscription price changes. Optional `explain=true` adds a bounded AI explanation. Web Reports page shows anomalies.
- S6 (issue #68): `POST /v1/ai/summary` returns deterministic key points for a month plus an optional AI narrative (deterministic fallback without provider). `GET /v1/budgets/suggestions` derives suggested monthly budgets from recent history. Web Reports/Budgets pages surface both.

## Tasks

- T1 [S1] inline - done (60ac21b)
- T2 [S2] inline - done (b4a3b59)
- T3 [S3] inline - done (05e67f5)
- T4 [S4] inline - done (b16b63d)
- T5 [S5] inline - done (c38a302)
- T6 [S6] inline - done (d3148dc)

## Log

- L1: User asked "Que mejoras con IA se pueden incorporar a la aplicación?" and then authorized "Haz todas esas implementaciones" for the six proposed improvements: learned categorization rules, receipt OCR full transaction proposal with dedupe, smart import mapping and counterparty normalization, read-only tool-based ask, anomaly/duplicate detection, and monthly narrative summary plus budget suggestions.

- L2: All six features implemented on main with work-unit commits, backend + web tests, and docs updated. Verification: make check passed (core 80, API 327, CLI 116, web 297 tests + builds); alembic upgrade/downgrade/upgrade verified after fixing frozen ai_usage constraint names in e7 new and existing migration.
