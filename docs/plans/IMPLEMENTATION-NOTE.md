# Implementation note: from one monorepo to three repositories

**Date:** 2026-12-11
**Status:** accepted for the bootstrap.

## Context

The original shared-platform plan recommended one monorepo, `artur282/portfolio-2027`, with `apps/` for the three products, `packages/py-core` for Python and `crates/ai-core` + `crates/mcp-kit` for Rust.

The owner chose three independent repositories instead, one per product, so each product can be reviewed, demoed and released on its own.

## Decision

- **Fin** keeps the Python shared core in `packages/py-core`.
- **RentaSegura** keeps the same Python shared core in `packages/py-core`, byte-identical to Fin during the bootstrap.
- **Aurea Studio** keeps the Rust shared core in `crates/ai-core` and `crates/mcp-kit`.

The plan text is preserved. Where it says `apps/fin-api`, `apps/rentasegura-api` or `apps/aurea-studio`, read the path relative to the repository that owns that product.

## Consequences

- Each repository is independently runnable and can have its own CI and release cadence.
- The Python core is duplicated for now. Any change must be mirrored in Fin and RentaSegura and kept identical. When the first product milestone lands, the core can move to a versioned package and both repositories can depend on that version.
- The Rust core is not duplicated: Aurea Studio is the only Rust product and the workspace already gives it a clear boundary.

## What exists today

This repository contains the Phase 0 shared core and the complete plan. It does not contain a deployed service, a product UI or a published metric.
