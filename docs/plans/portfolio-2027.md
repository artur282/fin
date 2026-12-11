> **Copy note:** this is the portfolio-level plan copied into a product repository. The source of truth is the portfolio hub at https://github.com/artur282/Portafolio. The ODD execution log stays in the hub and is not copied here.

# Portfolio 2027 — plan

> **Status: plan stage.** No implementation code, no deployed service, no published metric.
> The ODD execution log stays in the portfolio hub (`odd/tasks/portfolio-v3.md`); the product plans are copied here so this repository is self-contained.

**Goal:** three products that solve a real problem. Two are multi-platform; one is a pure-Rust desktop app. Every product has a CLI, an MCP server and optional multi-provider AI.
**Budget:** 0 € — local models, local emulators and free tiers only.
**Rule:** a number is published only when it is measured.

**Detailed plans:**
- [Shared platform: AI providers, MCP, CLI and conventions](./00-shared-platform.md)
- [RentaSegura](./01-rentasegura.md)
- [Fin](./02-fin.md)
- [Aurea Studio](./03-aurea-studio.md)
- [Implementation roadmap](./04-roadmap.md)

---

## 1. The three products

| # | Product | Platforms | Real problem | Core stack |
|---|---|---|---|---|
| **A** | **RentaSegura** | Web app + Chrome extension + CLI + MCP | Rental scams: **1,017 vacation-rental scams in 2025**, more than 50% in three regions; advance payment, urgency, fake profiles and reused images. | Python · FastAPI · PostgreSQL/SQLite · React/TypeScript · WXT · optional AI |
| **B** | **Fin** | Web + Tauri desktop + Android + VPS (Docker Compose) + CLI + MCP | Personal finance is fragmented: accounts, transactions, budgets, subscriptions, goals and multi-currency. **204 USD/year** lost on forgotten subscriptions; **89%** underestimate their spend. | Python/FastAPI · PostgreSQL · React/TypeScript · Tauri 2/Rust · Kotlin/Compose · Docker Compose |
| **C** | **Aurea Studio** | Pure-Rust desktop (GPUI) + CLI + MCP | The desktop version of Áurea: preparing EPUB/PDF audiobooks on a phone is slow, and real-time TTS can drain **40–50% of battery per hour**. | Rust · GPUI · Piper · FFmpeg · SQLite · optional AI |

All three share the same platform rules:

- **AI is optional.** The deterministic core works without an API key.
- **Bring your own key.** OpenAI/ChatGPT, Anthropic/Claude, Google Gemini, OpenRouter, Groq, DeepSeek, Mistral, Together, local Ollama/LM Studio and OpenCode go through one provider registry.
- **MCP server in every app.** The app exposes its domain as MCP tools; an optional MCP client can consume browser/filesystem tools.
- **CLI in every app.** The CLI uses the same service layer as the API/UI; `--json`, `--no-ai`, `--provider` and `--model` are first-class.

## 2. Fin — the ecosystem

```
Android (Kotlin/Compose, Room, WorkManager) ─┐
Tauri desktop (Rust, SQLite, sync engine) ───┼── HTTPS ── FastAPI ── PostgreSQL 16
Web PWA (React/TypeScript) ──────────────────┘             │
                                                          ├── AI gateway (optional)
                                                          ├── MCP server
                                                          └── Caddy + Docker Compose on a VPS
```

### 2.1 Sync model (server-authoritative, not CRDT)

- The server owns the canonical state. Every mutation is appended to a `changes` table with a monotonic `seq`.
- Clients keep a local database and an **outbox** of pending mutations. Each mutation carries `mutation_id`, `client_id`, `entity`, `entity_id`, `op`, `base_version` and `payload`.
- `POST /sync/push` is idempotent by `mutation_id`; `GET /sync/pull?since=<seq>` returns changes and the next cursor.
- If `base_version` is stale, the server returns a conflict; the client rebases and shows the conflicting values. Finance needs auditability and a deterministic resolution, not arbitrary merges.
- Deletes are tombstones. Every entity has `version`, `updated_at` and `deleted_at`.
- **Proof:** two clients edit offline, sync, converge; no duplicate transaction; a stale edit produces one visible conflict; the cursor is monotonic.

### 2.2 Fin surfaces

- **API:** FastAPI, Pydantic v2, SQLAlchemy 2 async, Alembic, PostgreSQL 16. Auth: Argon2id + JWT access/refresh; single-user self-hosted default, multi-user optional.
- **Web:** React 19 + TypeScript + Vite + TanStack Query + Recharts + Tailwind; PWA. Online-first; talks to the API.
- **Desktop:** Tauri 2 + React 19/TypeScript (same UI) + Rust sync engine + SQLite + OS keyring. Offline edits queue in SQLite; sync on reconnect.
- **Android:** Kotlin 2.x + Jetpack Compose + Material 3 + Hilt + Room + WorkManager + Ktor + kotlinx.serialization + DataStore + EncryptedSharedPreferences + CameraX/ML Kit + Vico. Full feature parity with the web app; local Room database and outbox.
- **VPS:** Docker Compose with `db`, `api`, `web`, `caddy`, `backup`. `docker compose up -d` + `.env`; Caddy issues TLS; migrations and seed run on start; healthchecks and `pg_dump` backups. One command, one domain.
- **CLI:** `fin login`, `fin sync`, `fin import`, `fin report`, `fin ask`, `fin budget`, `fin forecast`, `fin mcp`. It is an API client with a local token in the keyring.
- **AI gateway:** optional; per-user provider keys encrypted at rest with a master key; `/ai/chat`, `/ai/categorize`, `/ai/ask`, `/ai/ocr`, `/ai/health`. Keys never appear in logs. If AI is disabled, the deterministic core still works.
- **MCP:** server inside the API; `fin mcp` starts a local stdio proxy to the API. Write tools require `--allow-write` and confirmation.

### 2.3 Fin features

Accounts, transactions, categories and rules, subscriptions and recurring charges, budgets, goals, cashflow forecast, monthly reports, multi-currency (EUR/USD/VES), CSV/PDF import, receipt capture, natural-language questions, export/delete all data. No bank connections in v1.

## 3. RentaSegura — web + Chrome extension

```
Chrome extension (WXT, Manifest V3) ─┐
Web app (React/TypeScript) ──────────┼── FastAPI ── PostgreSQL
CLI (Typer) ─────────────────────────┘        ├── AI gateway (optional)
                                              └── MCP server
```

- **Web app:** React 19 + TypeScript + Vite + Tailwind; paste a listing URL/text, upload screenshots, read the report and checklist; history is optional.
- **Chrome extension:** WXT + React; side panel/popup; reads the active listing DOM with user consent and sends it to the API; no scraping at scale.
- **Backend:** Python 3.12, FastAPI, Pydantic v2, SQLAlchemy 2 async, Alembic, PostgreSQL 16 (API) / SQLite (CLI local analysis).
- **Signals v1:** price anomaly against a public €/m² reference; reused images via perceptual hash against a local set; off-platform/advance payment before viewing. Additional urgency/contract signals are evidence, not scored in v1.
- **AI:** LLM extraction/explanation and vision for screenshots; optional; deterministic parser is the baseline.
- **CLI + MCP:** `rentasegura analyze`, `price`, `checklist`, `mcp`; tools `analyze_listing`, `price_check`, `image_reuse`, `get_checklist`, `explain_risk`.
- **Distribution:** web on Cloudflare Pages/Fly or the same Compose; extension via unpacked build for the demo; Firefox Add-ons is free; Chrome Web Store has a one-time 5 USD fee, optional.
- **Proof:** 20-listing golden set (10 scam, 10 legitimate); per-signal tests; no false positives on the legitimate set in the demo.

## 4. Aurea Studio — pure Rust with GPUI

```
GPUI desktop (Rust) ── core (EPUB/PDF, Piper, FFmpeg, SQLite) ── CLI/MCP
```

- **UI:** GPUI (Zed's Rust UI framework) + `gpui-component` where compatible; Linux first, macOS later. No React, no Tauri, no web view.
- **Core:** Rust stable; EPUB/PDF extraction; sentence splitting; Piper voices; FFmpeg Ogg/Opus; JSON sentence marks; queue with pause/resume/cancel; SQLite library.
- **AI:** optional; local provider registry and OS keyring; summaries, text cleanup and voice recommendation. TTS is always local.
- **CLI + MCP:** `aurea-studio convert`, `voices`, `library`, `export`, `mcp`; tools `list_books`, `list_voices`, `convert_book`, `job_status`, `export_to_device`.
- **Export:** local network/QR or USB folder; output matches Áurea's import format. No sync in v1.
- **Proof:** EPUB/PDF fixtures; sentence alignment; deterministic conversion; a cancelled job resumes; output plays in Áurea.
- **Risk:** GPUI is younger than Tauri and its API can change; the UI is Linux-first; core/CLI/MCP are tested independently.

## 5. Shared platform

### 5.1 AI providers — the OpenCode pattern

OpenCode resolves providers from a catalog and keeps credentials outside the repository; its config uses `env` names, `baseURL` and a model list. We copy that shape, not its code:

```jsonc
{
  "providers": {
    "openai": {
      "type": "openai-compatible",
      "base_url": "https://api.openai.com/v1",
      "api_key_env": "OPENAI_API_KEY",
      "models": ["gpt-4.1-mini"]
    },
    "anthropic": {
      "type": "anthropic",
      "api_key_env": "ANTHROPIC_API_KEY",
      "models": ["claude-sonnet-4-5"]
    },
    "opencode": {
      "type": "openai-compatible",
      "base_url": "https://opencode.ai/...",
      "api_key_env": "OPENCODE_API_KEY"
    },
    "ollama": {
      "type": "openai-compatible",
      "base_url": "http://127.0.0.1:11434/v1",
      "api_key_env": "OLLAMA_API_KEY"
    }
  }
}
```

- **Fin and RentaSegura:** the API owns the provider registry and an encrypted key vault; web, desktop, Android and extension call the AI gateway. This avoids implementing four provider stacks.
- **Aurea Studio:** the Rust app owns the registry and uses the OS keyring; no server.
- **Keys:** OS keyring where there is an OS; encrypted vault with a master key on the VPS; environment override for development; never in git, never in logs.
- **Adapters:** OpenAI-compatible first (covers most providers), Anthropic and Gemini native. Model metadata from `models.dev`.
- **Degradation:** no key or provider failure means AI features are unavailable; deterministic features still work.

### 5.2 MCP and CLI

- **Fin:** MCP server in the API; `fin mcp` proxies stdio to it. Tools: `list_accounts`, `query_transactions`, `list_subscriptions`, `budget_status`, `forecast_cashflow`, `categorize_transaction`, `add_transaction`.
- **RentaSegura:** MCP server in the API; `rentasegura mcp` proxies stdio. Tools: `analyze_listing`, `price_check`, `image_reuse`, `get_checklist`, `explain_risk`.
- **Aurea Studio:** local `rmcp` server; `aurea-studio mcp`. Tools: `list_books`, `list_voices`, `convert_book`, `job_status`, `export_to_device`.
- Read-only tools by default; write tools require `--allow-write` and confirmation. CLI flags: `--json`, `--no-ai`, `--provider`, `--model`, `--db`, `--config`.

## 6. Timeline (realistic)

This is now a multi-platform product plan, not an eight-week portfolio. The honest estimate is **16–20 weeks** for all three, with parallel work.

| Phase | Weeks | Deliverable |
|---|---|---|
| 0 | 1 | Shared Python core: provider registry, keyring, MCP/CLI kit, config, mock provider |
| 1 | 4 | Fin API + sync + web + VPS Compose: auth, change log, push/pull, dashboard, one-command deploy |
| 2 | 2 | Fin desktop Tauri: same UI, SQLite outbox, sync, keyring |
| 3 | 4 | Fin Android: Room, WorkManager sync, core features, receipt capture |
| 4 | 3 | RentaSegura: API, web app, Chrome extension, CLI, MCP |
| 5 | 4 | Aurea Studio: GPUI shell, EPUB/PDF, Piper, queue, CLI, MCP |
| 6 | 1–2 | Profile, hub, CV, demos, job-search wave |

**Pre-flight cut (8 weeks):** Fin API + web + VPS + sync (5 weeks) and Fin desktop Tauri (2 weeks), with RentaSegura starting in week 8. Android and Aurea Studio are completed after arrival. This is the only honest cut that leaves working demos before the flight. If RentaSegura is more important than the desktop, swap Phase 2 for RentaSegura and ship the desktop after.

**Full plan:** 16–20 weeks. Aurea Studio GPUI is the first thing to re-scope if the date moves; it has the least reusable code.

## 7. Why these three

The decision comes from **300 live postings** (LinkedIn 100, InfoJobs 100, Indeed 100; Spain, 2026-12-08):

- **Python is the volume market:** 146/300 postings mention it (48.7%); Testing 173, CI/CD 104, AWS 96, Docker 78, LLM 71, TypeScript 85, React 82, RAG 42, FastAPI 31, PostgreSQL 43.
- **Rust is a differentiator, not the volume:** 31/300 (10.3%); the remote/DACH market values systems work. Aurea Studio proves Rust with GPUI, not another CRUD API.
- **React/TypeScript is strong enough** to justify the web/desktop UIs (82/85 mentions).
- **Kotlin/Android is already covered by Áurea.** Fin's Android client extends it to a second real product; it is not a third Kotlin-only experiment.
- **AI providers + MCP + CLI + sync** are the platform differentiator: they show architecture, security and product thinking beyond "one more API".

## 8. Profile and hub (plan only)

- **GitHub profile README:** remove every Caliber/Continuum link; feature RentaSegura, Fin and Aurea Studio when their repos exist; keep Áurea, OxideZap, ASCII Forge and PortSlayer as supporting evidence; add CI badges, topics, license and a 60-second demo.
- **Portfolio hub:** this `README.md` and `PLAN.md` link only to public, existing repositories; status is plan, implementation or measured, never "production-grade" before evidence.
- **`portfolio-web`:** update cards/links/status; fix every 404; deploy to Cloudflare Pages/Workers (free) or keep a local static export; add CV download and contact.
- **LinkedIn:** headline `Backend & AI Engineer | Python · FastAPI · RAG/LLM | Valencia, feb 2027 · Remote EU`; rewrite About with proof and work authorization (Spanish nationality/UE, availability 8 Feb 2027); add outcomes; pin Python, FastAPI, PostgreSQL; add RAG/LLM, Docker, CI/CD, React/TypeScript, Kotlin/Android, MCP, multi-provider AI and sync; feature the new projects; set Open to Work to Backend/AI/Software Engineer in Spain + remote EU.
- **CV:** two variants (Python/AI and Rust/systems), one page, links, work authorization, availability, measured results.
- **Publication:** one LinkedIn post per milestone, neutral Spanish, hook with a number, 5–7 lines, demo video, repo link.

## 9. Definition of done

- CI green from the first commit; tests against a real PostgreSQL service where applicable.
- One-command demo with seeded data; the demo never shows an empty screen.
- README first screen: what it is, the 60-second demo, measured metrics, review path, limitations.
- ADRs and Spanish learning docs exist.
- Zero paid services; no secrets; `.env.example` only.
- Every app: CLI + MCP server + provider registry; works without AI; one provider tested with a mock; one real provider optional.
- Fin: sync proof with two clients, one conflict, no duplicate transaction; VPS `docker compose up -d` works on a clean machine.
- RentaSegura: web + extension share the same API; 20-listing golden set.
- Aurea Studio: GPUI app, CLI and MCP share the same core; output plays in Áurea.
- Every public link resolves; no old Caliber/Continuum links.

## 10. Limitations (honest)

- The 300-posting sample is directional, not a census; LinkedIn has no "other" family, InfoJobs has no Rust, 5 InfoJobs descriptions failed, seniority is skewed to senior and salary is published in fewer than half of postings.
- Fin is a multi-platform product; 16–20 weeks is a realistic estimate, not eight. The pre-flight cut is explicit.
- RentaSegura gives risk signals, not a guarantee; false positives are possible and the product says so.
- Fin v1 uses CSV/PDF, not bank APIs; PDF parsing varies by bank and is tested per fixture.
- The Fin AI gateway stores per-user keys encrypted on the user's own VPS; AI is optional and can be disabled.
- Aurea Studio uses GPUI, which is younger than Tauri and Linux-first; core/CLI/MCP are tested independently.
- No sync for Aurea Studio in v1; the focus is desktop conversion and export.