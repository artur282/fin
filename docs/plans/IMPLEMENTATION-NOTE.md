# Implementation note: from one monorepo to two repositories

**Date:** 2026-12-11
**Status:** accepted for the bootstrap.

## Context

The original shared-platform plan recommended one monorepo, `artur282/portfolio-2027`, with `apps/` for two products, `packages/py-core` for Python and `crates/ai-core` + `crates/mcp-kit` for Rust.

The owner chose independent repositories instead, one per product, so each product can be reviewed, demoed and released on its own.

## Decision

- **Fin** keeps the Python shared core in `packages/py-core`.
- **Aurea Studio** keeps the Rust shared core in `crates/ai-core` and `crates/mcp-kit`.

The plan text is preserved. Where it says `apps/fin-api` or `apps/aurea-studio`, read the path relative to the repository that owns that product.

## Consequences

- Each repository is independently runnable and can have its own CI and release cadence.
- The Python core lives in Fin. If another Python product appears, it can adopt the same package; product code must never leak into the core.
- The Rust core is not duplicated: Aurea Studio is the only Rust product and the workspace already gives it a clear boundary.

## What exists today

This repository contains the Phase 0 shared core and the complete plan. It does not contain a deployed service, a product UI or a published metric.
