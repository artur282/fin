# Fin

Tus finanzas personales en todos tus dispositivos, con sincronización propia y una VPS que puedes levantar con un comando.

[![CI](https://github.com/artur282/fin/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/artur282/fin/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Status: Phase 0](https://img.shields.io/badge/status-phase%200%20%C2%B7%20shared%20core-yellow)](ROADMAP.md)

> **Status: Phase 0.** This repository contains the shared platform core and the complete plan. The API, web app, desktop app, Android app and VPS deployment are **not implemented yet**. There is no hosted demo and no published metric.

## Why Fin

Personal finance is fragmented across a bank app, a spreadsheet, a subscriptions list and a mental note about the rent. Fin is a self-hosted, multi-platform workspace for accounts, transactions, categories, budgets, goals, subscriptions, reports and a cashflow forecast. It is designed for people who move between EUR, USD and VES, and for anyone who wants their financial data on a server they control.

The product rules are deliberately boring:

- The deterministic core works without an AI key.
- Money is stored as integer minor units plus an ISO-4217 currency; never as a float.
- The server is the source of truth; clients keep an outbox and sync through a monotonic change log.
- Every AI feature is optional and brings its own provider key.
- No bank connections in v1. No tax advice. No invented metrics.

## What works today

`packages/py-core` is a real, tested package:

- JSON configuration and a built-in provider catalog (OpenAI, Anthropic, Gemini, OpenRouter, Groq, DeepSeek, Mistral, Together, OpenCode, Ollama, LM Studio and a deterministic mock).
- Async provider registry with lazy adapters.
- OpenAI-compatible, Anthropic Messages and Gemini generateContent adapters.
- Secret-store interface with memory, environment and optional OS keyring implementations.
- Typed error envelope, MCP stdio kit, CLI kit, money value object, UUIDv7, UTC timestamps and JSON logging with redaction.
- 59 tests; no live provider call is required.

Run it:

    git clone https://github.com/artur282/fin.git
    cd fin
    make install
    make check

    cd packages/py-core
    .venv/bin/py-core models
    .venv/bin/py-core chat "hola" --provider mock
    .venv/bin/py-core providers list

The mock provider is the default; no API key or network is needed.

## Product plan

The complete working plan lives in [`docs/plans/`](docs/plans/):

- [`02-fin.md`](docs/plans/02-fin.md) — users, features, data model, sync protocol, API, web, desktop, Android, VPS, AI, MCP, CLI, security, testing and milestones.
- [`00-shared-platform.md`](docs/plans/00-shared-platform.md) — conventions, provider registry, MCP, CLI, security, testing and documentation standards.
- [`04-roadmap.md`](docs/plans/04-roadmap.md) — phase order, dependencies, pre-flight cut and decision gates.
- [`portfolio-2027.md`](docs/plans/portfolio-2027.md) — the three-product portfolio and the market evidence.
- [`IMPLEMENTATION-NOTE.md`](docs/plans/IMPLEMENTATION-NOTE.md) — why this repository is standalone and where the shared core lives.

## Planned architecture

    Android (Kotlin/Compose, Room, WorkManager) ─┐
    Tauri desktop (Rust, SQLite, sync engine) ───┼── HTTPS ── FastAPI ── PostgreSQL 16
    Web PWA (React/TypeScript) ──────────────────┘             │
                                                              ├── AI gateway (optional)
                                                              ├── MCP server
                                                              └── Caddy + Docker Compose on a VPS

Sync is server-authoritative: every mutation is appended to a change log, `push` is idempotent by `mutation_id`, `pull` uses a monotonic cursor, and a stale `base_version` produces a visible conflict. It is not a CRDT: finance needs auditability and deterministic resolution.

## Repository layout

    Fin/
      packages/py-core/       Shared Python core (provider registry, MCP kit, CLI kit)
      docs/plans/             Complete product and platform plan
      docs/decisions/         Architecture decision records
      .github/                CI, release, Dependabot and issue/PR templates
      ROADMAP.md              Now / Next / Later
      Makefile                install, lint, type, test, build

Product modules (`apps/fin-api`, `apps/fin-web`, `apps/fin-desktop`, `apps/fin-android`, `deploy/`) will be added in the phases described in the plan.

## Requirements

For the current Phase 0:

- Python 3.12
- [uv](https://docs.astral.sh/uv/)
- GNU Make

The product phases will add Node.js 24, Rust stable, Docker Compose and the Android toolchain.

## Development

    make install     # create packages/py-core/.venv and install dev dependencies
    make check       # ruff, mypy and pytest
    make build       # wheel and sdist

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for the issue-first workflow and commit conventions.

## CI and releases

- Every push and pull request to `main` runs formatting, lint, type checking, tests, a package build and a workflow YAML parse.
- Releases are tag-driven (`v*`). The workflow builds the wheel and sdist, writes `SHA256SUMS` and publishes a GitHub release. There is no release yet.
- Branch protection blocks force pushes and deletion; it does not force pull requests for this personal repository.

## Security and privacy

- No API keys in the repository, configuration files, logs or tests.
- The keyring integration is optional; the environment store is read-only.
- Logs redact bearer tokens and common key/value secret shapes.
- The future API will use Argon2id, short-lived access tokens, refresh rotation, device revocation, encrypted provider keys and private vulnerability reporting.
- Report a vulnerability through [GitHub private advisory](https://github.com/artur282/fin/security/advisories/new), never in a public issue.

## Limitations

- This is Phase 0: no API, UI, desktop, Android, VPS deployment, hosted demo or release.
- The provider catalog is a starting point, not a live model registry. Unknown models are configurable.
- Streaming is a provider interface default that yields the complete answer; real SSE streaming is a later adapter milestone.
- The Python core is vendored identically in Fin and RentaSegura until the first product milestone; changes must be mirrored.
- The mock provider is for tests and demos, not for production answers.

## License

MIT. See [`LICENSE`](LICENSE).