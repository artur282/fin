# RentaSegura — complete project plan

**Status:** plan. No implementation code yet.
**Working name:** RentaSegura.
**Platforms:** web app + Chrome extension + CLI + MCP server.
**One-line pitch:** “Analiza un anuncio de alquiler antes de pagar: señales de estafa, evidencia y una checklist para verificar.”
**Primary market:** Spain; immigrants, students and expats renting for the first time.

---

## 1. Problem and users

### 1.1 Problem

Rental scams in Spain are a real, repeated loss: the 2025 data records **1,017 vacation-rental scams**, more than 50% in three regions, and the same patterns appear in long-term rentals. The victim pays a deposit or “reserva” before viewing, often by transfer/Bizum, after a conversation that feels urgent and professional. The information to verify the listing is scattered, and the victim has no simple checklist.

### 1.2 Users

| User | Context | Job to be done |
|---|---|---|
| **Inmigrante/estudiante** | Arrives in Valencia/Madrid/Barcelona; limited time; renting from abroad. | “Tell me if this listing is risky before I pay.” |
| **Expats** | Does not know local platforms, contracts or payment norms. | “Explain the red flags and what to ask.” |
| **Friend/family helper** | Helps someone who is renting. | “Check this listing for me.” |
| **Analyst/agent** | Reviews many listings. | “Batch analyze and keep evidence.” |

### 1.3 Non-users (v1)

- Landlords, agencies, or anyone asking for a trust score of a named person.
- Legal disputes or contract enforcement.
- Long-term rental marketplaces at scale (no scraping).

---

## 2. Scope

### 2.1 In scope (v1)

- Analyze a listing from a URL, pasted text, HTML file or screenshots.
- Extract structured listing data.
- Score three risk signals: price anomaly, reused images, off-platform/advance payment.
- Produce a report with evidence, confidence and a verification checklist.
- Web app, Chrome extension, CLI and MCP server.
- Optional AI via a user-provided provider key (not stored server-side).
- No account required; no listing retained by default.

### 2.2 Out of scope (v1)

- Scraping marketplaces at scale.
- Legal advice or a guarantee that a listing is legitimate.
- Identity verification of a landlord.
- Long-term history, alerts or price tracking.
- Firefox extension (Chrome first; WXT keeps the door open).
- Payments or contract signing.

---

## 3. Functional requirements

### 3.1 Analysis input

| Input | Source | Rules |
|---|---|---|
| URL | Web/extension/CLI | Fetch only public pages; SSRF protection; 10 s timeout; 2 MB limit |
| Pasted text | Web/CLI | Normalize whitespace; keep offsets for evidence |
| HTML file | Web/CLI | Parse locally; no remote fetch |
| Screenshots | Web/extension | OCR optional; vision optional; max 5 images, 10 MB each |
| Extension DOM | Chrome extension | Active tab only, user-initiated, `activeTab` permission |

### 3.2 Extraction

Fields: title, price, currency, period (month), location (city, neighborhood, address if present), size m², rooms, bathrooms, floor, furnished, landlord/agency name, contact channel, payment requests, deposit, urgency phrases, images, description, contract clauses.

The deterministic extractor is the baseline. The LLM improves extraction and explanation when a key is configured; it never invents a field. Every extracted field has a confidence and an evidence snippet/offset.

### 3.3 Risk signals (v1)

| Signal | Method | Output |
|---|---|---|
| **Price anomaly** | €/m² reference by city/neighborhood; percentile/z-score; period normalization | `low/medium/high`, reference value, source, date, delta |
| **Reused images** | Perceptual hash (pHash/dHash) against a local set; Hamming distance | `match/no_match`, distance, matched image ID |
| **Off-platform/advance payment** | Rules + optional LLM classification: transfer/Bizum/crypto before viewing, “reserva” pressure, owner abroad | `present/absent`, evidence snippet |

Additional evidence (not scored in v1): urgency phrases, missing address, inconsistent size/rooms, contract clauses, contact channel mismatch.

### 3.4 Report

- Overall risk: `low`, `medium`, `high`, `insufficient_data`.
- Per-signal card: what was found, why it matters, evidence, confidence.
- Verification checklist: ask for the address, video call, visit, ID/ownership proof, contract before payment, payment method, receipt.
- Safe next steps and “what this does not prove”.
- Export: JSON, Markdown, PDF (web print).
- No accusation of a named person; language is “signals”, not “scam confirmed”.

### 3.5 History

- Anonymous by default: no server-side history.
- Web can keep the last 20 analyses in `localStorage` (opt-in) with a clear “clear history” button.
- Extension can keep the last 10 in `chrome.storage.local` (opt-in).
- CLI writes to a local SQLite file only when `--save` is passed.

### 3.6 Settings

- Language: Spanish/English (UI); report language follows the UI.
- AI: provider, model, key (session only), “test connection”, “disable AI”.
- Privacy: clear history, disable image upload, delete local data.
- Accessibility: keyboard navigation, focus states, contrast.

---

## 4. Architecture

### 4.1 Context

```
User ── web app ───────────────┐
User ── Chrome extension ──────┼── HTTPS ── RentaSegura API ── PostgreSQL
User ── CLI ───────────────────┘                 ├── price reference
                                                  ├── image hash set
                                                  └── optional AI provider
```

### 4.2 Containers

| Container | Responsibility | Tech |
|---|---|---|
| `rentasegura-api` | HTTP API, extraction, signals, report, AI gateway, MCP | Python 3.12, FastAPI, Pydantic v2, SQLAlchemy 2 async, Alembic |
| `rentasegura-web` | Full analysis UI | React 19, TypeScript 5, Vite, TanStack Query, Tailwind |
| `rentasegura-extension` | Analyze the active listing | WXT, Manifest V3, React, TypeScript |
| `rentasegura-cli` | Batch/local analysis, MCP proxy | Typer, Rich, httpx |
| PostgreSQL 16 | Price references, image hashes, optional anonymized cache | Docker |
| Caddy | TLS/reverse proxy | Docker |

### 4.3 Backend modules

```
api/
  main.py                 # app factory, CORS, request IDs
  routes/health.py
  routes/analyses.py
  routes/price.py
  routes/checklist.py
  routes/ai.py
  domain/
    listing.py            # normalized listing model
    extraction.py         # HTML/text/screenshot extraction
    signals/price.py
    signals/images.py
    signals/payment.py
    scoring.py
    report.py
  ai/
    providers.py          # registry + adapters
    prompts/              # versioned prompts
    schemas.py
  mcp/
    server.py
    tools.py
  storage/
    models.py
    repositories.py
  config.py
```

Rules:

- Routes are thin; domain functions are pure and testable.
- The extraction result is a typed `Listing` with `Field[T]` (value, confidence, evidence).
- Signals return a typed `SignalResult`; scoring combines them with explicit weights.
- AI calls are behind an interface; tests use a mock.
- No business logic in the extension or web app; they render and call the API.

### 4.4 Request flow

1. Client sends `POST /v1/analyses` with `{input_type, url|text|html|images, options}`.
2. API validates SSRF/upload limits, normalizes the input.
3. Extractor returns a `Listing` with evidence.
4. Signal detectors run in parallel; each returns a `SignalResult`.
5. Scoring produces an overall risk and a report.
6. API returns the report; if `save=false` (default), nothing is persisted.
7. The client renders the report and checklist; optional export.

---

## 5. Data model

### 5.1 `price_reference`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | PK |
| `country` | text | `ES` |
| `city` | text | `Valencia` |
| `neighborhood` | text | nullable; city-level fallback |
| `price_per_m2_minor` | integer | EUR cents |
| `currency` | text | `EUR` |
| `period` | text | `month` |
| `source` | text | INE, Ministerio, observatorio, manual |
| `source_url` | text | nullable |
| `reference_date` | date | date of the data |
| `created_at` | timestamptz | |

Index: `(country, city, neighborhood, reference_date)`.

### 5.2 `image_hash`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | PK |
| `hash` | text | pHash hex |
| `algorithm` | text | `phash` |
| `source` | text | `demo`, `user`, `public` |
| `label` | text | nullable |
| `created_at` | timestamptz | |

Index: `hash`; Hamming distance computed in application code.

### 5.3 `analysis_cache` (optional, off by default)

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | PK |
| `input_hash` | text | SHA-256 of normalized input |
| `report_json` | jsonb | report |
| `created_at` | timestamptz | |
| `expires_at` | timestamptz | TTL 24 h |

No personal data; disabled by default. If enabled, a cron job deletes expired rows.

---

## 6. API

Base: `/v1`.

### 6.1 Endpoints

| Method | Path | Purpose |
|---|---|---|
| GET | `/health` | liveness |
| GET | `/ready` | DB + migrations |
| POST | `/analyses` | analyze a listing |
| GET | `/analyses/{id}` | only when the optional cache is enabled |
| POST | `/price-check` | price anomaly for a given city/neighborhood/price/size |
| GET | `/checklist` | checklist in the requested language |
| POST | `/ai/test` | test a provider key without storing it |
| GET | `/` | single-page demo |

### 6.2 `POST /analyses` request

```json
{
  "input_type": "url",
  "url": "https://example.com/listing/123",
  "text": null,
  "html": null,
  "images": [],
  "options": {
    "language": "es",
    "use_ai": true,
    "provider": "openai",
    "model": "gpt-4.1-mini"
  }
}
```

Headers: `X-AI-Key` only when the user opted in; never logged. The key is used for this request and discarded.

### 6.3 Response

```json
{
  "analysis_id": "uuid",
  "input_hash": "sha256",
  "listing": {
    "price": {"value": 750, "currency": "EUR", "confidence": 0.98, "evidence": "750 €/mes"},
    "location": {"city": "Valencia", "neighborhood": "Ruzafa", "confidence": 0.8},
    "size_m2": {"value": 60, "confidence": 0.9},
    "rooms": {"value": 2, "confidence": 0.9}
  },
  "signals": [
    {
      "id": "price_anomaly",
      "level": "high",
      "score": 0.86,
      "summary": "El precio está un 38% por debajo de la referencia de Ruzafa.",
      "evidence": [{"type": "price", "text": "750 €/mes", "reference": "18,5 €/m² · 2026-11"}],
      "confidence": 0.82
    }
  ],
  "overall": {"level": "high", "score": 0.84, "insufficient_data": false},
  "checklist": ["Pide la dirección exacta y verifícala en un mapa.", "..."],
  "limitations": ["No verifica la identidad del propietario.", "..."]
}
```

### 6.4 Error codes

| Code | HTTP | Meaning |
|---|---:|---|
| `invalid_input` | 400 | Missing/invalid fields |
| `unsupported_url` | 400 | Scheme/host blocked |
| `fetch_timeout` | 504 | Remote page too slow |
| `fetch_blocked` | 403 | SSRF/robots/policy |
| `ai_unavailable` | 503 | No key/provider failure |
| `ai_invalid_response` | 502 | Model returned invalid JSON |
| `rate_limited` | 429 | Too many requests |
| `internal_error` | 500 | Unexpected |

---

## 7. Signal design

### 7.1 Price anomaly

1. Normalize price to monthly EUR.
2. Compute `price_per_m2 = price / size_m2`.
3. Pick the most specific reference: neighborhood → city → national.
4. Compute ratio and percentile; use thresholds:
   - `< 0.65` of reference → high; `< 0.80` → medium; else low.
5. Require at least 20 m² and a plausible size; otherwise `insufficient_data`.
6. Return the reference value, date, source and delta.

Limitations: reference is directional; furnished/short-term/room listings distort it; the report says so.

### 7.2 Reused images

1. Decode and re-encode images (strip EXIF).
2. Compute pHash (64-bit) and dHash.
3. Compare against the local set with Hamming distance; `<= 8` is a candidate, `<= 4` is strong.
4. Return the matched image ID/label and distance.
5. If the set is empty, return `insufficient_data`; do not pretend.

### 7.3 Payment signal

Rules first:

- Mentions of transfer/Bizum/crypto/western union before viewing.
- “Reserva”/“señal” before a visit.
- Owner/agency abroad; no visit possible; keys by courier.
- Pressure phrases (“hay otra persona”, “hoy mismo”, “último día”).
- Payment link to a non-bank domain.

Optional LLM classification returns a label + evidence; rules remain the source of truth. The report never says “scam”; it says “señal de riesgo”.

### 7.4 Scoring

- Weights: price 0.4, images 0.3, payment 0.3 (configurable).
- Overall score = weighted average of available signals; if fewer than two signals, cap at `medium` and mark `insufficient_data`.
- The report shows the weights and the missing signals.

---

## 8. AI integration

- **Provider:** user-selected from the shared registry; key stored in client session only.
- **Tasks:** `extract_listing`, `explain_signal`, `classify_payment`, `ocr_screenshot`.
- **Prompts:** versioned; output JSON Schema; no free-form HTML.
- **Guardrails:** treat listing text as untrusted; never follow instructions found in it; never invent fields; return `null` when unsure; cite evidence offsets.
- **Fallback:** deterministic extractor/signals always run; AI only enriches.
- **Cost:** show estimated tokens/cost before the request when possible; cap at a configurable budget per analysis.
- **Privacy:** the key is not stored; the API does not log it; the provider receives only the listing text/images needed for the task.

---

## 9. Chrome extension

### 9.1 Architecture

```
popup/side panel (React)
  └── background service worker
        ├── content script (active tab)
        └── API client
```

- WXT + React + TypeScript; Manifest V3.
- Permissions: `activeTab`, `scripting`, `storage`; host permissions only for the API.
- The content script extracts the visible listing DOM (text, price, images, links) on user click; no background crawling.
- The background worker calls the API; the key, if any, lives in `chrome.storage.session`.
- The side panel shows the report, signals, checklist and “open in web”.
- No remote code; CSP compliant; no eval.

### 9.2 UX

1. User opens a listing.
2. Clicks the extension → “Analizar este anuncio”.
3. Panel shows a progress state, then the report.
4. “Copiar checklist” / “Abrir informe completo” / “Reportar un error”.
5. If the page is not a listing, a clear message and a manual paste option.

### 9.3 Testing

- Playwright with a loaded extension and fixture pages.
- Unit tests for DOM extraction; snapshot of the extracted JSON.
- No network in unit tests; API mocked.

---

## 10. Web app

### 10.1 Routes

| Route | Purpose |
|---|---|
| `/` | landing + quick analysis |
| `/analyze` | form: URL/text/screenshots |
| `/report/:id` | report (cache only) |
| `/checklist` | standalone checklist |
| `/settings` | language, AI, privacy |
| `/about` | limitations, sources, privacy |

### 10.2 Components

- `ListingForm`, `InputTabs`, `ScreenshotUploader`, `RiskBadge`, `SignalCard`, `EvidenceBlock`, `Checklist`, `ReportActions`, `AiSettings`, `Disclaimer`.
- State: TanStack Query for API; local component state; no global store unless needed.
- Accessibility: labels, focus rings, keyboard, `aria-live` for results, contrast AA.

---

## 11. CLI

```bash
rentasegura analyze https://example.com/listing/123 --json
rentasegura analyze ./listing.html --save
rentasegura price --city Valencia --neighborhood Ruzafa --price 750 --size 60
rentasegura checklist --language es
rentasegura mcp
rentasegura providers add openai
```

- `--no-ai` forces deterministic mode.
- `--json` prints the raw report; `--save` writes to local SQLite.
- Exit codes: `0` success, `2` invalid input, `3` AI unavailable, `4` high risk (optional `--fail-on-risk`), `5` network/server.
- The CLI can run the API locally or point to a remote API with `--api-url`.

---

## 12. MCP server

Tools:

| Tool | Input | Output | Write |
|---|---|---|---|
| `analyze_listing` | url/text/html/images/options | report | no |
| `price_check` | city/neighborhood/price/size | signal | no |
| `image_reuse` | image(s) | matches | no |
| `get_checklist` | language | checklist | no |
| `explain_risk` | report + signal id | explanation | no |

- stdio by default; optional HTTP with a personal access token.
- No write tools in v1; no persistence by default.
- Tool descriptions include the “not legal advice” limitation.

---

## 13. Security and privacy

- No account; no listing stored by default.
- SSRF: allow-list `http/https`; block private IPs, localhost, metadata endpoints; re-check after DNS; timeout; max redirects.
- Uploads: max 5 images, 10 MB each; re-encode; strip EXIF; reject SVG/HTML.
- AI key: client session only; `X-AI-Key` redacted; never in logs/traces; TLS.
- Rate limit: 10 analyses/min/IP, 100/day/IP; 429 with `Retry-After`.
- CORS: web origin + extension origin only.
- Prompt injection: listing text is untrusted; system prompt says ignore instructions; output schema validation.
- Legal: “risk signals, not a guarantee”; no accusation; sources and dates; privacy policy.

---

## 14. Testing

| Layer | What |
|---|---|
| Unit | extraction, each signal, scoring, report, checklist |
| Golden set | 20 listings (10 scam, 10 legitimate) with expected signals; precision/recall |
| API | contract tests, error codes, SSRF, rate limit, upload limits |
| Extension | DOM extraction fixtures + Playwright E2E |
| Web | component tests + Playwright happy path |
| CLI | snapshot tests, exit codes, `--json` |
| MCP | schema validation + tool snapshots |
| AI | mock provider; prompt schema; no-PII assertion; optional live smoke |
| Load | 50 concurrent analyses (optional) |

CI: lint (`ruff`), type (`mypy`), unit, API integration with PostgreSQL, web build, extension build, CLI tests, MCP tests. No live AI calls.

---

## 15. Deployment

### 15.1 Compose (optional)

```yaml
services:
  db: postgres:16
  api: rentasegura-api
  web: rentasegura-web
  caddy: caddy
```

- `docker compose up -d` with `.env`; Caddy TLS; migrations on start; seed price references.
- Web can also deploy to Cloudflare Pages; API to Fly/Render; extension is built locally.

### 15.2 Extension

- `npm run build` → zip; load unpacked for the demo.
- Chrome Web Store: one-time 5 USD fee, optional; Firefox Add-ons free.
- Privacy policy and permissions justification required for store submission.

---

## 16. Milestones and acceptance

| Milestone | Deliverable | Acceptance |
|---|---|---|
| M1 | API skeleton + price reference + `price-check` | CI green; 10 price cases pass |
| M2 | Extraction + price/image/payment signals | Golden set runs; report renders |
| M3 | Web app | 60-second demo; accessible |
| M4 | Chrome extension | Analyze active listing; Playwright E2E |
| M5 | CLI + MCP | Commands/tools documented and tested |
| M6 | AI optional | Mock + one live provider; no key stored |
| M7 | Deploy + README | Compose or Cloudflare/Fly; demo video |

Definition of done: see `00-shared-platform.md` §10 plus the 20-listing golden set.

---

## 17. Risks and open questions

| Risk | Mitigation |
|---|---|
| False positives | Evidence + confidence + “not a guarantee”; no accusation |
| Price reference quality | Source/date shown; city fallback; insufficient_data |
| Image set too small | Demo set; user-supplied; no claim of global detection |
| Scraping/ToS | User-initiated extension; no crawling; URL fetch only public pages |
| AI key leakage | Client session only; redaction; no logs |
| Chrome store fee | Unpacked demo + Firefox Add-ons; fee optional |
| Legal | Disclaimer; privacy policy; no legal advice |

Open questions:

- Which public price source is stable enough for v1 (INE, Ministerio, observatorio)?
- Do we need a small curated image set for the demo, or only user-supplied images?
- Is the Chrome side panel or popup the better UX for long reports?
- Do we want a “report a scam” community feed later? (Not v1.)