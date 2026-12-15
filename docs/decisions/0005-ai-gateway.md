# 0005 — Optional AI gateway with encrypted per-user keys

Status: accepted (2026-12-11)

## Context

Fin is useful without AI: the ledger, sync, budgets, reports and forecasts are
deterministic. The plan adds an optional assistant and categorization, but a
stolen provider key is expensive and a leaked prompt context is a privacy
incident. Clients must never talk to providers directly, and no AI feature may
be required for the core to work.

## Decision

- Providers are configured per user and stored in `ai_providers`. The key is
  encrypted with AES-256-GCM using a base64 32-byte `FIN_MASTER_KEY` from the
  environment. The nonce is prefixed to the ciphertext and the AAD is
  `user_id|provider`, so a copied blob cannot be replayed on another row.
- The API is the only component that calls a provider. The CLI and web call the
  API. Keys are never returned by any endpoint, never logged, and are decrypted
  only for the duration of one request.
- `POST /v1/ai/ask` builds a bounded context from real data (balances, current
  month report, budgets, forecast, subscriptions, last 20 transactions). The
  model receives that JSON and must return an answer plus citations; the API
  validates every citation against the context and marks the answer as
  insufficient when nothing valid is cited. SQL is never delegated to a model.
- `POST /v1/ai/categorize` uses deterministic evidence first: the category
  history of the same counterparty, then a category-name match. The AI fallback
  is constrained to the user's categories and is only a suggestion; writing
  requires an explicit `apply=true` and goes through the mutation service.
- A deterministic `mock` provider is available for tests and demos. Without a
  provider or without a master key, AI routes return `ai_unavailable` (503) and
  the rest of the product keeps working.
- Provider keys are encrypted at the application layer before they reach
  PostgreSQL. The v1 Compose stack does not encrypt the database volume or the
  dump files; a dump without `FIN_MASTER_KEY` does not reveal the keys, but the
  host and backup storage still need protection. Losing the master key requires
  re-entering provider keys.

## Consequences

- A master key rotation command is still pending: today a new key would require
  re-adding every provider. This is documented as a limitation.
- Provider billing, embeddings, OCR and per-request cost caps remain out of
  scope for this milestone.
- The mock provider must never be enabled in a real deployment; it is a
  development and test convenience.

## Amendment (2026-12-14): cost caps, usage ledger, key rotation and OCR

This amendment extends the gateway without changing the encryption or
grounding rules above:

- **Integer-micros pricing and cost estimates.** `packages/py-core` prices models in
  integer currency micros per million tokens from its built-in catalog, with JSON
  overrides via `FIN_AI_PRICING` (API settings) or `PY_CORE_AI_PRICING` (library
  level). AI responses keep the existing usage fields and add
  `estimated_cost_micros`; no floats are used.
- **Cost caps before any provider call.** `FIN_AI_MAX_COST_MICROS_PER_REQUEST` and
  `FIN_AI_DAILY_COST_CAP_MICROS` (integer micros, 0 disables) reject an over-cap
  request with the typed `cost_cap_exceeded` error (HTTP 429, CLI exit 3) before
  decrypting a provider key or making the provider HTTP call. The daily cap sums the
  user's ledger rows for the current UTC day.
- **Usage ledger.** Every call appends an `ai_usage` row (migration
  `d9f3b2a7c1e4`; OCR kind added by `e7b4c2d9a1f3`) with provider, kind
  (`ask`, `categorize`, `probe`, `ocr`), tokens and estimated micros.
- **Master-key rotation.** `fin-api rotate-master-key` reads `FIN_MASTER_KEY` and
  `FIN_MASTER_KEY_NEW` (names overridable with `--old-env`/`--new-env`),
  re-encrypts every stored provider secret in one transaction, verifies the new blob,
  and prints counts only. Any failure rolls back. After a successful run the operator
  switches `FIN_MASTER_KEY` to the new value and restarts the API; the old key no
  longer decrypts the rotated blobs.
- **Receipt and scanned-PDF OCR.** `POST /v1/ai/ocr` accepts a base64 JPEG/PNG/WebP
  image up to 5 MiB, validates magic bytes, strips metadata with Pillow, sends it to a
  vision-capable provider (or the deterministic `mock` provider) and returns a strict
  structured receipt `{merchant, date, amount_minor, currency}`. Images are never
  stored. The same vision path powers the scanned-PDF import fallback when no text
  table exists (bounded to 10 rendered pages; PDF caps 50 pages, 1000 table rows and
  10,000 cells) through the existing preview/commit pipeline. A non-vision provider is
  `unsupported_provider` (400); no configured vision provider returns `ai_unavailable`
  (503). OCR usage is recorded in the ledger with kind `ocr` and is subject to the
  cost caps.

The pending-rotation consequence above is resolved for provider secrets; embeddings and
provider billing remain out of scope. Server database volumes and dumps still stay
unencrypted at rest; local Android and desktop ledgers are SQLCipher-encrypted separately
([ADR 0010](0010-database-encryption-at-rest.md)).
