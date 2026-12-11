# Agent guide

## Read first

- `README.md`
- `docs/plans/README.md`
- `docs/plans/02-fin.md`
- `docs/plans/00-shared-platform.md`
- `AGENTS.md`

## Rules

- One issue = one behavior. Open or link the issue before committing a feature.
- Direct commits to `main` are allowed for the maintainer; never force push or delete `main`.
- Run `make check` before every commit.
- Keep code, tests and docs in the same change.
- Never commit API keys, tokens, `.env` files, private listings or personal data.
- Do not add AI attribution to commits.
- Update `docs/plans/` when a product decision changes.

## Shared core

`packages/py-core` is the shared platform core. It is vendored identically in Fin and RentaSegura. Any change to it must be mirrored in both repositories and kept byte-identical. Do not import product-specific code into the core.

## Edit surfaces

- `packages/py-core/**` for the shared core.
- `docs/**` for plans, ADRs and limits.
- `.github/**` for repository automation.
- `apps/**` for product code once it exists.

Never edit `.venv`, `dist`, build caches or generated files.

## Verification

    make install
    make check
