# fin-ai-gateway

Objective: implement milestone M7 (plan §9, issue #17) — an optional AI gateway with encrypted per-user provider keys, a constrained ask pipeline with citations, and deterministic-first categorization — then wire the CLI and web surfaces. Branch: `main`. Runner: `make check`.

## Specs

S1. Provider configuration. `GET /v1/ai/providers` lists the user's providers (never the key); `POST /v1/ai/providers` stores `{provider, model, api_key, base_url?, enabled?}`; `PATCH /v1/ai/providers/{id}` updates model/base_url/api_key/enabled; `DELETE` removes; `POST /v1/ai/providers/{id}/test` returns `{provider, ok, message}`. Keys are encrypted with AES-256-GCM using a base64 32-byte `FIN_MASTER_KEY`; AAD is `user_id|provider`; the key is never returned, logged or written in clear text. A real provider needs the master key and an API key; the mock provider needs neither. Duplicate provider per user is 409; foreign ids are 404.

S2. Ask. `POST /v1/ai/ask` `{question, provider_id?, model?}` builds a bounded context from real data only: account balances, current-month report, budgets, six forecast months, active subscriptions and the last 20 transactions, plus a map of aggregate ids. The model must return JSON `{answer, insufficient_data, citations {transaction_ids, aggregate_ids}}`; citations are validated against the context, invalid ones are dropped, and an uncited answer becomes `insufficient_data` with an explicit message. No provider -> 503 `ai_unavailable`. The response includes cited transaction rows, provider, model, usage and a context summary.

S3. Categorize. `POST /v1/ai/categorize` `{transaction_id, apply}` suggests a category from the same counterparty's history first (confidence capped at 99), then a category-name match in description/counterparty, then an optional AI fallback constrained to the user's categories of the matching kind. Nothing is written unless `apply=true`; applying uses the mutation service so a version bump and change row are recorded. No suggestion returns `source="none"`.

S4. Degradation. `GET /v1/ai/status` reports `{available, providers, master_key}`. The deterministic core works with no key and no provider. The mock provider is deterministic for tests and demos. The CLI `--no-ai` flag and a missing provider exit with code 3.

S5. CLI. `fin ask` (with `--provider`/`--model`), `fin providers list|add|test|remove`, and `fin categorize <transaction_id> [--apply]`. Human output never prints a key; `--json` passes the API payload through. Errors map to the existing exit codes (503 -> 3).

S6. Web. New `/ask` page and `/settings/ai` page. Ask is disabled with a link to AI settings when no provider is available; answers show an "AI" label, provider/model, cited transactions and aggregate ids, and the insufficient-data state. AI settings add/list/test/remove providers, mask the key input and never render a stored key.

S7. Quality. Every behavior has a test; ruff, format, mypy strict and pytest pass for API/CLI/web; docs and ADR updated; no key, token or personal data in the repository or logs.

## Assumptions

- A1: One configuration per provider type per user.
- A2: The mock provider is available for tests/demos and requires no master key.
- A3: The model never writes SQL; the context is assembled by the API.
- A4: AI categorization is a suggestion; applying requires an explicit request from the client.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | inline | done | commit f02a2c2, 15 tests, migration a8e2901cb0b8 |
| T2 | S5 | delegated | done | commit pending, 78 CLI tests |
| T3 | S6 | delegated | done | AskPage + AISettingsPage, 76 web tests |
| T4 | S7 | inline | done | docs/ADR 0005 in 16165b8, independent verifier S1-S7 met, contract suite test_ai_gateway_verify.py |

## Log

L1 (user, verbatim): "Continúa"

L2: Decision — implement #17 after #18. The deterministic core stays AI-free; the gateway is opt-in per user. Keys are encrypted in PostgreSQL with FIN_MASTER_KEY and are never returned by any endpoint.

L3: API foundation landed: AIProvider model and migration, AES-GCM crypto, ask/categorize services, provider CRUD + status + test routes, 15 tests (crypto, CRUD, isolation, ask citations, categorization rules/apply/none, invalid master key). Full API suite 175 tests green; alembic check clean.

L4: Categorization degrades to source=none when the selected provider fails (the error is stored in last_error), so a broken AI key never blocks the deterministic path. Test added; the AI suite is 16 tests.

L5: CLI slice complete: `fin ask` (with --no-ai and provider/model resolution), `fin providers list|add|test|remove` and `fin categorize --apply`, all API-backed. 78 CLI tests, ruff/format/mypy green. The key is prompted hidden and never printed; a 503 maps to exit 3.

L6: Web slice complete and verified in the browser against the real API: /ask disabled with a link when no provider exists, mock provider added from /settings/ai (status Available), answer rendered with the AI badge, Mock/model, 15 tokens, cited transaction and month.net aggregate, context summary, zero console errors. 76 web tests, typecheck and build green.

L7: CLI E2E against the same API: login, providers list showed the mock provider, `fin --json ask` returned the mock answer with citations, and `--no-ai` exited 3. 78 CLI tests green.

L8: Independent verification at 86a015a found three blockers: a provider 4xx body quoting the key reached the 503 error envelope, categorize returned 502 when its AI fallback failed, and the AI docs/ADR were not committed. All three are fixed at 16165b8 (provider error details stripped, source=none degradation, docs and ADR 0005 committed). At 16165b8 the verifier reports S1-S7 met.

L9: The verifier's provider-test advisory was real: probe_provider used list_models(), which returns the configured catalog without opening a connection, so an unreachable provider reported ok. It now performs a minimal one-token chat. The verifier's five independent probes are committed as tests/test_ai_gateway_verify.py; the API suite is 183 tests. Remaining advisory: deploy/fin/.env.example is read-only in this environment and lacks FIN_MASTER_KEY; docs/ai.md tells operators to add it.
