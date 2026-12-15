# AI gateway cost caps and master-key rotation (issue #49)

Branch: main. Delivery: feature commits on main. Test runner: make check.

## Specs

- S1. Pricing metadata in py-core/ai gateway for input/output tokens per million (integer micros), deterministic cost estimate, usage response exposes estimated cost micros; mock provider works without network.
- S2. Per-request and daily cost caps configurable (env settings), enforced before any provider call with a typed error and zero provider calls when exceeded; persist usage ledger (migration + table) and reset boundaries in UTC; existing chat/ask/categorize tests stay green.
- S3. Master-key rotation: CLI/service command re-encrypts all ai_providers.secret from old FIN_MASTER_KEY to new key in one transaction, verifies round-trip, refuses invalid keys, never logs plaintext keys.
- S4. Tests cover caps (per-request, daily, under cap), cost calculation, rotation success/failure; docs/README limits updated; make check green.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | done | pricing + caps + ai_usage + rotation; docs/ai.md, README, ROADMAP, ADR 0005 updated; full make check green (80/307/116/295) |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): ai_gateway encrypts provider keys with AES-256-GCM under FIN_MASTER_KEY; usage only transient tokens; latest alembic a8e2901cb0b8; docs/ai.md lists rotation/cost caps as missing.

L3 (API+CLI+core, 2026-12-14): py_core/pricing.py integer micros pricing with env overrides, additive estimated_cost_micros; API settings caps FIN_AI_MAX_COST_MICROS_PER_REQUEST / FIN_AI_DAILY_COST_CAP_MICROS (0 disables), pre-call typed cost_cap_exceeded, ai_usage ledger migration d9f3b2a7c1e4 on c4f1a9d2b7e6, ledger recording for ask/categorize/probe; fin-api rotate-master-key transactional re-encrypt with round-trip verify and counts-only output; CLI cost display and exit code. core 72, API 231, CLI 108 green. Parent updates docs/ai.md, README, ROADMAP, ADR 0005.

L4 (final verification, 2026-12-14): docs/ai.md, README, ROADMAP, docs/deploy-local.md and ADR 0005 updated; full gates green (80/307/116/295).
