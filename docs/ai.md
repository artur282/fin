# AI gateway

Fin works without AI. This page covers the optional assistant, categorization,
receipt OCR, provider setup, cost controls, key rotation and the security
model.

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

Or the web at `/settings/ai`. New accounts can also connect their provider
during the first-run onboarding tour (`/onboarding`), where a provider and API
key can be saved or skipped. The API key is sent once, encrypted with
AES-256-GCM and never returned by any endpoint.

Supported provider ids: `mock`, `openai`, `anthropic`, `gemini`,
`openrouter`, `groq`, `deepseek`, `mistral`, `together`, `opencode`. `mock` is
deterministic and needs no key; it is for tests and demos only. `opencode`
targets the OpenCode Go gateway (`https://opencode.ai/zen/go/v1`, default
model `deepseek-v4.1-flash`) and automatically sends the required
`x-opencode-session` routing header on every request. Ask, summaries and
categorization use larger output budgets so reasoning models can spend tokens
thinking before they write the JSON answer.

Vision-capable providers are required for receipt OCR and scanned-PDF OCR. The
built-in catalog marks `mock`, `openai`, `anthropic`, `gemini`,
`openrouter` and `opencode` as vision-capable; other built-in providers default
to chat only.
Requesting OCR with an explicitly selected non-vision provider returns
`unsupported_provider` (400), and having no enabled vision provider returns
`ai_unavailable` (503) with `reason: "no_vision_provider"`.

## Ask

```bash
fin ask "How much did I spend on groceries this month?"
fin ask "What is my forecast for the next three months?" --json
```

The API builds a bounded context from real data: account balances (with
`balance_formatted`), categories, the current month report, budgets, six
forecast months, active subscriptions, goals, planned events, investments,
open reminders, the allocation settings, recent FX rates, aggregates, the
user's `preferred_language` (`en` or `es`, set during onboarding or in
Settings) and the last 20 transactions with `amount_formatted` major-unit
strings (for example `-15,400.00 VES`). The system prompt tells the model to answer in that
preferred language when present, otherwise in the question's language. The same
preference localizes the web, desktop and Android interface in Spanish when set
to `es` (#93); English is the default. The
model must cite `transaction_ids` and/or `aggregate_ids`; the API validates them
and returns `insufficient_data` when the answer has no valid citation and no
proposed action.

`POST /v1/ai/ask` also accepts `history` (up to 12 `{role, content}` messages,
for a threaded chat) and `attachments` (up to 4 images or PDFs, 5 MiB each).
Image attachments and scanned PDF pages go through the vision extractor;
text PDFs contribute up to 5 pages of extracted text. Attachment facts include
counterparty, date, direction (`expense` or `income`), positive amount with
`amount_formatted`, currency and duplicate-transaction summaries.

Ask never writes to the ledger. Instead the model returns `proposed_actions`
drafts: `create_transaction` (signed `amount_minor`, account/category ids
validated against your real data, duplicate detection), `create_planned_event`
(with `recurrence` for monthly income/expenses), `create_subscription`,
`create_goal`, `create_budget`, `create_account` and `create_category`.
Currencies are any 3-10 letter/digit code (for example USD, EUR, USDC, USDT,
BTC), not a fixed list: when the user registers savings or money in a currency
with no matching active account, the model proposes a `create_account` draft
(name, currency, `account_type`, optional opening balance through
`direction`/`amount_minor`) instead of saying the currency does not exist; a
new category can be proposed with `create_category` (name, direction, optional
`bucket`). The web Ask page shows draft cards with **Confirm** / **Dismiss**;
confirming calls the existing `POST /v1/transactions`, `/v1/planned-events`,
`/v1/subscriptions`, `/v1/goals`, `/v1/budgets`, `/v1/accounts` or
`/v1/categories` endpoint and refreshes the app data. Invalid drafts (unknown
account/category or currency mismatch) are dropped server-side.

The web Ask composer accepts images/PDFs/text via the attach (+) button and
also has a camera button that opens a live camera dialog (or falls back to a
`capture="environment"` file input when `getUserMedia` is unavailable),
capturing a JPEG of at most 1600 px on the longest side. Android has the same
camera action using the system camera through a FileProvider URI and compresses
oversized photos to the 5 MiB attachment limit. Local Android Ask mirrors the
context, draft kinds and validation on-device with the configured provider.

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

## OCR

```bash
fin ocr receipt.png
fin --json --provider openai ocr receipt.jpg
```

`POST /v1/ai/ocr` accepts `{"image_base64": "..."}` plus optional
`provider_id`/`model` and returns `{merchant, date, amount_minor, currency,
direction, provider, model, usage}`. `direction` is `expense` for receipts,
purchases and money sent, and `income` for money received such as a bank
transfer received, a deposit or a refund (legacy payloads default to
`expense`). The image is decoded strictly from base64, capped at 5 MiB, checked
for JPEG/PNG/WebP magic bytes and re-encoded with Pillow to strip metadata
(including EXIF) before the provider call. Images are never stored. The request
goes through the same cost caps and records an `ai_usage` row with kind `ocr`.
`fin --no-ai ocr IMAGE`, cost caps and no configured vision provider map to
exit 3; an explicitly selected non-vision provider (`unsupported_provider`)
exits 2.

The web `/receipts` page previews the selected image, fills merchant, date,
amount, currency and type (Expense/Income, prefilled from `direction`), lets
the user choose account and category, and creates a negative expense or a
positive income transaction on confirmation. Local profiles see a
server-required notice.

For PDF imports, when `/v1/imports/preview-pdf` finds no text table it renders
pages as bounded JPEGs and OCRs each one with the same vision provider, then
reuses the existing preview/commit pipeline. PDF processing is capped at 50
pages, 1000 table rows and 10,000 table cells; the OCR fallback renders at most
10 pages. Without a vision provider the scanned-PDF path returns a typed error
instead of silently failing.

## Cost controls and usage ledger

Model pricing is integer micros per million tokens from the built-in catalog in
`packages/py-core`; no floats are used. Override prices with `FIN_AI_PRICING`
on the API as a JSON object keyed by provider and model:

```bash
export FIN_AI_PRICING='{
  "openai": {
    "gpt-4.1-mini": {
      "input_micros_per_million": 400000,
      "output_micros_per_million": 1600000
    }
  }
}'
```

`packages/py-core` also reads `PY_CORE_AI_PRICING` directly at library level;
an explicit API override wins when both are set. Ask and OCR responses report
tokens and `estimated_cost_micros`; every provider call records the same
estimate in the usage ledger. The cost is a deterministic estimate from tokens
and the configured catalog, not a provider invoice.

Two API settings cap spend in integer micros; `0` or unset disables each cap:

- `FIN_AI_MAX_COST_MICROS_PER_REQUEST` compares the worst-case pre-call estimate
  (conservative 4 UTF-8 bytes per token plus the request's max output tokens).
- `FIN_AI_DAILY_COST_CAP_MICROS` sums the user's `ai_usage` rows for the current
  UTC day plus the estimate.

Over-cap requests are rejected before decrypting provider keys or calling the
provider with the typed `cost_cap_exceeded` error (HTTP 429). The CLI maps it to
exit code 3. Every completed call appends one `ai_usage` row (provider, kind
`ask`/`categorize`/`probe`/`ocr`, token counts and estimated micros) in the request
transaction; migrations `d9f3b2a7c1e4` and `e7b4c2d9a1f3` add the ledger and
the OCR kind.

## Rotate the master key

`fin-api rotate-master-key` re-encrypts every stored AI provider secret with a
new master key. It reads the current key from `FIN_MASTER_KEY` and the new key
from `FIN_MASTER_KEY_NEW` (override the variable names with `--old-env` and
`--new-env`):

```bash
cd apps/fin-api
export FIN_MASTER_KEY_NEW="$(openssl rand -base64 32)"
uv run fin-api rotate-master-key
# Rotated N provider secret(s); skipped M without a secret.
# then set FIN_MASTER_KEY to the new value and restart the API
```

The command validates both keys, re-encrypts every provider secret in one
transaction, verifies each new blob before commit and prints counts only (never
keys). Any failure rolls back and leaves the stored blobs unchanged. After
success, replace `FIN_MASTER_KEY` with the new value, restart the API and remove
`FIN_MASTER_KEY_NEW`; the old key no longer decrypts the rotated provider
secrets.

## Local desktop profile (#95)

A device-only desktop profile does not need a server for **Ask**:

- **Settings → AI providers** lists/creates/patches/removes providers and runs the
  same Test button. Provider metadata (provider, model, optional base URL, enabled
  flag, last use/error) lives in localStorage under `fin:local-ai-providers:<profileId>`;
  API keys live only in the OS keyring (`fin-desktop` / `ai-provider:<id>`). Saving a key
  never returns it to the page, and a missing/locked keyring is a typed error with no
  plaintext fallback.
- The offline request layer serves `/v1/ai/status`, `/v1/ai/providers*` and
  `/v1/ai/ask` locally, so the page keeps using the API client and never asks to connect
  to a server. Other AI endpoints (OCR, summaries, anomalies, categorization, framework
  parsing) report that they are unavailable in a device-only profile.
- Ask builds a bounded read-only context from the local ledger (accounts and balances,
  categories, last 20 transactions, current-month report, budget status, active
  subscriptions, goals and FX rates). The desktop bridge calls the provider directly
  (OpenAI-compatible providers including OpenCode's session header, Anthropic and Gemini;
  deterministic `mock` works offline), with keys read from the keyring and provider
  errors mapped to safe messages that never echo bodies or keys.
- Citations are validated against the real rows and drafts support
  `create_transaction` (account/category/currency/date validation, signed amount,
  duplicate warnings); nothing is written until the user confirms. History is sent for
  follow-ups. JPEG/PNG/WebP image attachments are supported; PDF attachments return a
  local-unsupported message.
- **Ask is the default view at `/`**; the dashboard lives at `/dashboard`. In local mode
  the sync bar and server-only navigation items are hidden, and unavailable features say
  they are not available on this device instead of requesting a server.

## Security

- `FIN_MASTER_KEY` is base64 32 bytes, from the environment, never committed.
- Stored blobs are `nonce || ciphertext || tag`; AAD is `user_id|provider`.
- Keys are decrypted only for one request and never logged or returned.
- Provider blobs stay encrypted inside database dumps; the v1 Compose stack
  does not encrypt the PostgreSQL volume or the dump files, so protect the host
  and the backup storage. Without the master key the blobs remain unreadable.
- OCR processes stripped images in memory and does not store uploaded images.
- Cost caps reject over-cap calls before provider access; usage estimates are
  recorded per user and never include prompts or keys.

## Limitations

- No embeddings and no provider billing/invoice reconciliation yet; cost
  figures are deterministic estimates from the local pricing catalog.
- The model never executes SQL; the context is fixed by the API.
- A configured provider can still fail or rate-limit; the API returns a typed
  error and the core remains usable.
- OCR requires a vision-capable provider; `mock` is for tests and demos, and
  scanned-PDF OCR only covers the first 10 rendered pages within the PDF caps.
- Server database volumes and dumps are not encrypted at rest; protect the host and
  backup storage. Local Android and desktop ledgers are SQLCipher-encrypted at rest
  ([ADR 0010](decisions/0010-database-encryption-at-rest.md)).
