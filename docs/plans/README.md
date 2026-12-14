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

Phase 0 and Phase 1 are implemented in this repository: the shared platform core, the Fin API (auth, accounts, categories, transactions, sync, subscriptions, budgets, goals, reports, forecast and CSV/PDF imports), the web client for all of them, and the `fin` CLI with its MCP stdio proxy. Desktop, Android, scanned-PDF OCR, the AI gateway and a real VPS deployment are not implemented yet. See the root `README.md` and `ROADMAP.md` for the honest current state.

## How to use it

1. Read `IMPLEMENTATION-NOTE.md` first.
2. Read the product plan for the behavior and acceptance criteria.
3. Read `00-shared-platform.md` for conventions that apply to every module.
4. Keep this directory updated when a product decision changes; the issue and the pull request should link the affected section.
