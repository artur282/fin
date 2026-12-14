# ADR 0001: one repository per product

**Status:** accepted, 2026-12-11
**Context:** the shared platform plan recommended a monorepo. The owner wants each product to be independently reviewable and demoable.
**Decision:** Fin is a standalone repository. The shared Python core lives in `packages/py-core`. The Rust core lives in Aurea Studio.
**Alternatives considered:** a monorepo (simpler code sharing, heavier review surface); a shared package repository (clean dependency, extra repository and release overhead).
**Consequences:** each repository has its own CI and release cadence. The Python core can be published as a versioned package when a second Python product needs it. Product code must never leak into the core.
