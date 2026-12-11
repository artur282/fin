# Fin roadmap

**Status:** Phase 0 is implemented in `packages/py-core`. The product (API, web, desktop, Android, VPS) is specified, not built.

## Now

- [x] Repository contract: README, CI, templates, labels, branch protection, security policy.
- [x] Shared Python core: configuration, provider registry, OpenAI-compatible/Anthropic/Gemini adapters, mock provider, secret-store interface, typed errors, MCP stdio kit, CLI kit, money and UUIDv7.
- [x] Complete plan in `docs/plans/`.
- [ ] Phase 1: FastAPI skeleton, auth, accounts and transactions.
- [ ] Phase 1: server-authoritative sync change log and two-client proof.
- [ ] Phase 1: React dashboard and transaction views.
- [ ] Phase 1: Docker Compose VPS deployment with TLS and backup.

## Next

- [ ] Phase 2: Tauri 2 desktop with SQLite outbox and conflict UI.
- [ ] Phase 4: Android client with Room and WorkManager sync.
- [ ] Phase 7: optional AI gateway with encrypted per-user keys.
- [ ] Phase 8: CLI and MCP tools documented and tested.

## Later

- [ ] Reports, forecast and CSV/PDF import hardening.
- [ ] Receipt OCR.
- [ ] Signed desktop packages and an Android release.
- [ ] Public demo with seeded data.

## Out of scope for v1

- Bank connections, tax advice, teams, real-time collaboration and CRDT sync.
- A hosted multi-user service; the default is a self-hosted single user.

The detailed milestones, risks and acceptance criteria are in [`docs/plans/02-fin.md`](docs/plans/02-fin.md) and [`docs/plans/04-roadmap.md`](docs/plans/04-roadmap.md).
