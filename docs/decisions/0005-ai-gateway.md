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
