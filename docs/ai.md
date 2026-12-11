# AI gateway

Fin works without AI. This page covers the optional assistant and
categorization, the provider setup and the security model.

## Configure a provider

The API needs a master key to store provider keys:

```bash
export FIN_MASTER_KEY="$(openssl rand -base64 32)"
```

For the Compose stack, add `FIN_MASTER_KEY` to `deploy/fin/.env`; the current
template does not list it yet.

Use the CLI:

```bash
fin providers add openai --model gpt-4.1-mini
# the API key is prompted with hidden input
fin providers list
fin providers test <id>
fin providers remove <id>
```

Or the web at `/settings/ai`. The API key is sent once, encrypted with
AES-256-GCM and never returned by any endpoint.

Supported provider ids: `mock`, `openai`, `anthropic`, `gemini`,
`openrouter`, `groq`, `deepseek`, `mistral`, `together`. `mock` is
deterministic and needs no key; it is for tests and demos only.

## Ask

```bash
fin ask "How much did I spend on groceries this month?"
fin ask "What is my forecast for the next three months?" --json
```

The API builds a bounded context from real data: account balances, the current
month report, budgets, six forecast months, active subscriptions and the last 20
transactions. The model must cite `transaction_ids` and/or `aggregate_ids`;
the API validates them and returns `insufficient_data` when the answer has no
valid citation. The web renders the answer with an "AI" label and the cited
rows.

Without a provider, `/ask` returns `ai_unavailable` (503) and the CLI exits
with code 3. `fin ask --no-ai` always exits 3 without a network call.

## Categorize

```bash
fin categorize <transaction-id>
fin categorize <transaction-id> --apply
```

The suggestion comes from the same counterparty's category history first, then
a category-name match, then an optional AI fallback constrained to the user's
categories. Nothing is written unless `--apply` is passed; the update goes
through the mutation service and appends a change row.

## Security

- `FIN_MASTER_KEY` is base64 32 bytes, from the environment, never committed.
- Stored blobs are `nonce || ciphertext || tag`; AAD is `user_id|provider`.
- Keys are decrypted only for one request and never logged or returned.
- Provider blobs stay encrypted inside database dumps; the v1 Compose stack
  does not encrypt the PostgreSQL volume or the dump files, so protect the host
  and the backup storage. Without the master key the blobs remain unreadable.
- Rotating the master key currently requires re-adding provider keys; a rotation
  command is a later task.

## Limitations

- No embeddings, OCR, provider billing or per-request cost caps yet.
- The model never executes SQL; the context is fixed by the API.
- A configured provider can still fail or rate-limit; the API returns a typed
  error and the core remains usable.
