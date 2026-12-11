# Portfolio 2027 — implementation roadmap

**Status:** plan. No implementation code yet.
**Scope:** RentaSegura, Fin and Aurea Studio.
**Rule:** every phase ends with a working demo, tests and updated docs; no phase is “done” because code exists.

---

## 1. Phase overview

| Phase | Weeks | Product | Deliverable | Exit criterion |
|---|---:|---|---|---|
| 0 | 1 | Shared | Python/Rust provider core, keyring/vault, MCP/CLI templates, config, mock provider | Contract tests pass; one mock chat works |
| 1 | 4 | Fin | API + auth + accounts/transactions + sync + web + VPS Compose | Two-client sync test; `docker compose up -d` on a clean VPS |
| 2 | 2 | Fin | Tauri desktop + SQLite outbox + sync | Offline edit, reconnect, converge; conflict dialog |
| 3 | 2 | RentaSegura | API + web app + Chrome extension | 20-listing golden set; extension analyzes a real page |
| 4 | 4 | Fin | Android + WorkManager sync + core screens | Login, transactions, budgets, sync on device |
| 5 | 4 | Aurea Studio | GPUI shell + EPUB/PDF + Piper + queue + CLI/MCP | Convert a book; output plays in Áurea |
| 6 | 1–2 | Profile | Hub, README, LinkedIn, CV, videos, applications | No 404; demos recorded; 10–15 applications |

**Full plan:** 16–20 weeks with parallel work. **Pre-flight cut:** phases 0–2 (7 weeks) plus the start of phase 3; Android and Aurea Studio after arrival.

---

## 2. Dependencies

- Phase 0 blocks every other phase; the provider registry and CLI/MCP templates are reused.
- Fin phase 1 blocks phases 2 and 4; the sync protocol is the contract.
- RentaSegura phase 3 depends on the shared provider/CLI/MCP core, not on Fin.
- Aurea Studio phase 5 depends on the Rust crate core (`ai-core`, `mcp-kit`) but not on Fin.
- Profile phase 6 depends on at least two working demos; it can start with the first.

Parallelization:

- After phase 0, Fin API and RentaSegura API can run in parallel if there are two workstreams.
- Fin desktop and RentaSegura web can run in parallel; they do not share code.
- Fin Android and Aurea Studio GPUI can run in parallel after their APIs/cores stabilize.
- One person, sequential order: Fin → RentaSegura → Fin Android → Aurea Studio. The plan assumes one person.

---

## 3. Pre-flight cut (before 8 February 2027)

**Commitment:** two working demos and one desktop app.

1. **Fin API + web + VPS + sync** (weeks 1–5): auth, accounts, transactions, subscriptions, budgets, reports, change log, push/pull, Compose, TLS, backup.
2. **Fin desktop** (weeks 6–7): Tauri, SQLite outbox, sync, conflict dialog.
3. **RentaSegura start** (week 8): API + web + extension MVP if time allows; otherwise it starts after arrival.

**Not committed before the flight:** Fin Android, Aurea Studio GPUI, multi-user Fin, AI live providers. They remain in the plan.

Why this cut: a working multi-platform Fin (API + web + VPS + sync + desktop) is the strongest interview story; RentaSegura is smaller and can follow. If RentaSegura is more important, swap phase 2 for phase 3 and ship the desktop after.

---

## 4. Full plan

### Phase 0 — Shared core (1 week)

- Python: config, provider registry, adapters (OpenAI-compatible/Anthropic/Gemini), keyring/vault interface, mock provider, MCP kit, CLI kit, error envelope.
- Rust: `ai-core` (provider trait, OpenAI-compatible/Anthropic/Gemini adapters, keyring), `mcp-kit`.
- Tests: provider contract, mock chat, MCP tool schema, CLI snapshot.
- Deliverable: a tiny CLI that chats with a mock provider and lists models.

### Phase 1 — Fin API + web + VPS (4 weeks)

Week 1: auth, users/devices, accounts, transactions, categories, migrations.
Week 2: sync change log, push/pull, idempotency, conflict, two-client test.
Week 3: subscriptions, budgets, reports, forecast, CSV import.
Week 4: React web, Compose, Caddy, backup, seed, README.

Exit: `docker compose up -d` on a clean VPS; two clients sync; monthly report; 60-second demo.

### Phase 2 — Fin desktop (2 weeks)

Week 1: Tauri shell, same UI, SQLite schema, local repositories, keyring.
Week 2: outbox, sync engine, conflict dialog, offline banner, packaging.

Exit: offline edit → reconnect → converge; no duplicate; AppImage/deb.

### Phase 3 — RentaSegura (2 weeks, can extend to 3)

Week 1: API, extraction, price/image/payment signals, golden set, report.
Week 2: web app, Chrome extension, CLI, MCP, demo.

Exit: 20-listing golden set; extension analyzes a real listing; no false positives on the legitimate set.

### Phase 4 — Fin Android (4 weeks)

Week 1: project, Hilt, Room, API client, login, dashboard.
Week 2: transactions, accounts, categories, budgets.
Week 3: subscriptions, reports, forecast, import, receipt capture.
Week 4: WorkManager sync, conflicts, settings, export/delete, APK.

Exit: core flows + sync on a real device/emulator; no duplicate; offline queue.

### Phase 5 — Aurea Studio (4 weeks)

Week 1: core, SQLite, EPUB import, chapters/sentences.
Week 2: Piper, FFmpeg, one chapter, marks, CLI convert.
Week 3: GPUI shell, library, convert view, queue, voices.
Week 4: PDF, export, MCP, AI optional, packaging, demo.

Exit: convert a public-domain book; output plays in Áurea; AppImage/deb.

### Phase 6 — Profile and job search (1–2 weeks)

- Hub README/PLAN, product READMEs, ADRs, learning docs.
- LinkedIn headline/About/experience/skills/Featured/Open to Work.
- CV variants.
- 60-second videos.
- 10–15 prioritized applications, referrals, follow-ups.

---

## 5. Decision gates

| Gate | Question | Default |
|---|---|---|
| G0 | Is the shared provider/CLI/MCP core usable? | If not, fix before domain work |
| G1 | Does the sync proof pass? | If not, no desktop/Android work |
| G2 | Is the VPS Compose reproducible? | If not, no hosted demo claim |
| G3 | Is RentaSegura’s golden set credible? | If not, reduce signals to two |
| G4 | Is GPUI stable enough for the library/queue? | If not, document the blocker; do not silently switch |
| G5 | Are two demos recorded and working? | If not, delay the job-search wave |

---

## 6. Definition of done (per phase)

1. CI green; tests cover the new behavior.
2. Demo works from a clean checkout/device.
3. No secret, no paid service, no invented metric.
4. Docs updated: README, architecture, API/MCP/CLI, limitations.
5. ADR written for every non-obvious decision.
6. The feature can be explained in an interview without reading the code.

---

## 7. Risks to the roadmap

| Risk | Impact | Mitigation |
|---|---|---|
| Multi-platform scope | Slips the date | Pre-flight cut; Fin first; Android/Aurea after |
| Sync bugs | Data loss/duplicates | Change log + idempotency + two-client test; no CRDT |
| GPUI instability | Aurea UI slips | Thin UI; core/CLI/MCP tested independently; pin version |
| Android parity | Phase 4 grows | Feature matrix; core + sync first; extras v1.1 |
| AI provider changes | Adapter churn | OpenAI-compatible first; contract tests; mock |
| VPS/security | Hosted demo risk | Caddy TLS, firewall, non-root, backups, restore test |
| Time | Three products is ambitious | Explicit pre-flight cut; Aurea first re-scope |

---

## 8. What “complete” means

- **RentaSegura:** web + extension + CLI + MCP; 20-listing golden set; deployed demo or local Compose; README with evidence.
- **Fin:** API + web + desktop + Android + VPS Compose + CLI + MCP; sync proof; AI optional; README with evidence.
- **Aurea Studio:** GPUI desktop + CLI + MCP; EPUB/PDF; Piper; marks; output plays in Áurea; README with evidence.

A product is not “complete” because the code compiles. It is complete when the demo, tests, docs and limitations are all true at the same time.