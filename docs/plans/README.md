# Working plans

This directory contains the complete plan for this product and the shared platform. It is the specification used by the implementation and review work.

| File | Content |
|---|---|
| `portfolio-2027.md` | The two-product portfolio decision, the market evidence and the shared platform rules. |
| `00-shared-platform.md` | Conventions, AI provider registry, MCP, CLI, security, testing and documentation standards. |
| `02-fin.md` | The product specification, architecture, milestones, risks and open questions. |
| `04-roadmap.md` | Phase order, dependencies, pre-flight cut and decision gates. |
| `IMPLEMENTATION-NOTE.md` | What changed from the original monorepo recommendation and what exists in this repository today. |

## Status

Phase 0 and Phase 1 are implemented in this repository: the shared platform core, the Fin API (auth with rate limiting and password/email recovery, accounts, categories, transactions, sync, subscriptions, budgets, goals, reports, forecast, manual FX conversion, CSV/PDF imports with scanned-PDF OCR, optional AI gateway with cost caps/usage ledger/master-key rotation and receipt OCR, and local backup/encryption hardening), the web client (including `/receipts`, auth recovery pages, FX rates and the PWA app-shell service worker), the `fin` CLI with its MCP stdio proxy, the Tauri 2 desktop shell and Android client with local-first profiles, SQLCipher-encrypted local databases and sync. Remaining limits are PostgreSQL volumes/dumps not encrypted at rest, Android physical-device verification/release (including executing the SQLCipher migration instrumented test on a device), embeddings and signed desktop packages/.deb; permanent VPS/public hosting remains out of scope. See the root `README.md` and `ROADMAP.md` for the honest current state.

## How to use it

1. Read `IMPLEMENTATION-NOTE.md` first.
2. Read the product plan for the behavior and acceptance criteria.
3. Read `00-shared-platform.md` for conventions that apply to every module.
4. Keep this directory updated when a product decision changes; the issue and the pull request should link the affected section.
