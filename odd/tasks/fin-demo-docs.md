# fin-demo-docs

Objective: close milestone M10 (issue #20) — a reproducible 60-second demo, real screenshots, measured evidence, ADRs, two Spanish learning notes and a reviewer path. Branch: `main`. Runner: `make check` plus `make demo-reset`.

## Specs

S1. Demo. `make demo-reset` works from a clean checkout (dependencies installed) and starts a disposable `fin_demo` database, migrations, deterministic seed, API and web. It prints the URLs and demo credentials, reports its cold-start time, and stops both servers on Ctrl+C. The seed includes 2 accounts, 6 categories, 36 transactions, 48 change rows, 2 budgets, 1 goal, 1 confirmed subscription and 1 deterministic `mock` AI provider so `/ask` works without a key.

S2. Screenshots. Ten real screenshots (dashboard, transactions, subscriptions, budgets, goals, reports, forecast, imports, ask, AI settings) captured at 1280x900 with Playwright from the seeded database. `transactions.png` is the viewport; the rest are full-page. No image is edited and every number comes from the API.

S3. Measured evidence. `docs/evidence.md` records test counts, CI run/jobs, OpenAPI path count, migration head, demo cold start, seed counts and screenshot dimensions/sizes, each with the command or link used to measure it.

S4. Documentation. Two Spanish learning notes (`docs/learning/001-sincronizacion-sin-crdt.md`, `002-dinero-sin-floats.md`), ADR 0006 for server-authoritative sync, and `docs/reviewer-guide.md` with a ten-minute review path and a falsifiable checklist. At least four ADRs exist (0001-0006).

S5. Quality. README has a demo section, screenshots, documentation links and specific limitations. Every published number is measured or linked. No invented metrics, no secrets, no AI attribution. `make check` is green.

## Assumptions

- A1: The demo is local; there is no hosted demo in this milestone.
- A2: The mock AI provider is the demo path; real providers need a key and network and are not exercised in CI.
- A3: The 5-second cold start excludes dependency installation and is measured on the development machine.
- A4: The plan docs with user repo-split edits are not touched; root README and ROADMAP are safe to edit.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | seed mock provider + scripts/demo.sh + Makefile demo targets; 5s cold start |
| T2 | S4 | delegated | in progress | learning notes + ADR 0006 |
| T3 | S2, S3 | inline | done | docs/screenshots/*.png + docs/evidence.md |
| T4 | S5 | inline | done | README demo/screenshots/links, docs/reviewer-guide.md, docs/demo.md |
| T5 | S5 | inline | pending | full check, commit, push, close #20 |

## Log

L1 (user, verbatim): "continua"

L2: Decision — implement #20 (M10) after #17. Scope: local demo, screenshots, evidence, reviewer guide, two Spanish notes and ADR 0006; no hosted demo and no marketing copy.

L3: Demo script landed. `scripts/demo.sh` creates/reset `fin_demo`, migrates, seeds and serves; measured cold start 5s. Seed counts verified by SQL: 2 accounts, 6 categories, 36 transactions, 48 changes, 2 budgets, 1 goal, 1 subscription, 1 mock provider. `make demo`/`make demo-reset` documented.

L4: Ten Playwright screenshots captured at 1280x900 from the seeded app. `transactions.png` retaken as a viewport capture to keep it 1280x900; the rest are full-page. Sizes and dimensions recorded in docs/evidence.md.

L5: README updated with the demo command, screenshot table, documentation links and specific limitations; docs/demo.md and docs/reviewer-guide.md written; docs/evidence.md records every measured number and the CI run.
