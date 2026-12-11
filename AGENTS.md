# Fin agent notes

This file holds project-specific build rules. See `README.md` for product features.

## Read first

- `README.md`
- `docs/plans/README.md`
- `docs/plans/02-fin.md`
- `docs/plans/00-shared-platform.md`
- `AGENTS.md`

## Build and verification

- `make check` is the final word. It runs Ruff, mypy and pytest; run it after every code change.
- For a focused loop, use `uv run pytest -q`, `uv run ruff check .` and `uv run mypy src` from `packages/py-core`. The local `.venv` must never be committed.
- Tests must run without network access or paid services. Use the mock provider.
- Never commit API keys, tokens, `.env` files, personal finance data or personal data.
- Do not add AI attribution to commits.
- Commits and pushes are allowed. Every commit and push must be based on a feature; do not commit unrelated changes together.
- Push authorization is required only for projects under `/home/arthur/Documentos/Desarrollo/trabajo`.
- For projects under `/home/arthur/Documentos/Desarrollo/personal`, every committed and pushed feature must be linked to an issue. Create the issue first if it does not exist.

## Git workflow

- **Work only on `main`.** No feature branches: features land as commits on `main`.
- **One feature, many commits.** Split each feature into a series of commits so every step is a separate checkpoint that can be inspected or reverted on its own. Keep each commit a coherent, buildable step; never mix unrelated changes in one commit.
- **Open the issue before starting, close it when done.** A feature starts by creating its issue, and that issue is closed once the feature is finished.
- **Release after the session's issues are closed.** When every issue opened in the session is closed, run the release if the change is release-worthy.

### Release

The release workflow (`.github/workflows/release.yml`) runs on any `v*` tag push and publishes the `py-core` wheel and sdist plus `SHA256SUMS`. Until the Fin product is packaged, this is the only release artifact.

1. Bump `version` in `packages/py-core/pyproject.toml`.
2. Update version references in `README.md` and `ROADMAP.md` when they mention it.
3. Commit as `chore(release): bump py-core to X.Y.Z`.
4. Tag `vX.Y.Z` on a green commit and push the tag.

Never reuse a tag. A tag is not a release until the `publish` job succeeds.

## Shared core

`packages/py-core` is the shared platform core. It is vendored identically in Fin and RentaSegura. Any change must be mirrored in both repositories and kept byte-identical. Do not import product-specific code into the core.

## Fast iteration

Use the package environment for the edit loop:

    cd packages/py-core
    uv run pytest -q
    uv run ruff check .
    uv run mypy src

`make check` and CI remain the final authority. There is no Blaze or native toolchain in this Python repository.

## UI QA

The product UI is not implemented yet. When it exists:

- Web: use Playwright against a seeded API; inspect console and network; do not rely on blind clicks.
- Desktop: use the `computer-use-linux` MCP on Linux; take a snapshot, locate controls by role/name, act with `element_index`, and verify with a fresh tree.
- Screenshots only for visual evidence or canvas-like surfaces.

## Edit surfaces

- `packages/py-core/**` for the shared core.
- `docs/**` for plans, ADRs and limits.
- `.github/**` for repository automation.
- `apps/**` for product code once it exists.

Never edit `.venv`, `dist`, build caches or generated files.
