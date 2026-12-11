# Contributing

Thanks for taking the time to improve Fin.

## Workflow

1. Open an issue from the feature or bug template. One issue = one behavior.
2. Create a branch: `feat/short-name` or `fix/short-name`.
3. Keep the change reviewable: code, tests and docs together.
4. Run `make check` before opening a pull request.
5. Open a pull request that links the issue and lists the verification evidence.

Direct pushes to `main` are reserved for the maintainer; force pushes and branch deletion are blocked.

## Commits

Use Conventional Commits:

    tipo(scope): descripción imperativa

Examples: `feat(core): add Gemini adapter`, `fix(cli): return exit code 3 on missing key`, `docs: explain the provider registry`.

Do not add AI attribution or `Co-Authored-By` trailers.

## Tests

Every behavior change needs an observable test. Prefer a failing test first, then the smallest implementation that makes it pass. Tests must run without network access or paid services.

## Shared core

The shared platform core is intentionally small and dependency-light. Do not import product-specific code into the core, and do not add a provider SDK when a typed HTTP adapter is enough.

If you change the core in a repository where it is vendored, mirror the same change in the sibling repository and keep both copies identical.

## Security

Never commit API keys, tokens, `.env` files, private listings or personal data. Redact logs and screenshots. Report vulnerabilities through the private advisory link in `SECURITY.md`.

## License

By contributing you agree that your contribution is licensed under the MIT license of this repository.
