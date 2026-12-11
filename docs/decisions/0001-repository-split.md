# ADR 0001: one repository per product

**Status:** accepted, 2026-12-11
**Context:** the shared platform plan recommended a monorepo. The owner wants each product to be independently reviewable and demoable.
**Decision:** Fin is a standalone repository. The shared Python core lives in `packages/py-core` and is vendored identically in RentaSegura during the bootstrap. The Rust core lives in Aurea Studio.
**Alternatives considered:** a monorepo (simpler code sharing, heavier review surface); a shared package repository (clean dependency, extra repository and release overhead).
**Consequences:** each repository has its own CI and release cadence. The Python core must be mirrored until it is published as a versioned package. Product code must never leak into the core.
