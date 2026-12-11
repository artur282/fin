# Measured evidence

This page records what was measured, when and how. No number here is a target,
an estimate or marketing copy. Code snapshot: commit `55dce28` (the docs and
screenshots in this commit are the only additions after it).

## Tests and CI

| Metric | Value | Source |
|---|---|---|
| py-core tests | 60 passed | `make check` on 2026-12-11 |
| API tests | 183 passed | `make check` on 2026-12-11 |
| CLI tests | 78 passed | `make check` on 2026-12-11 |
| Web tests | 76 passed (15 files) | `make check` on 2026-12-11 |
| CI | success, 5/5 jobs | [run 48805662322](https://github.com/artur282/fin/actions/runs/48805662322) |
| Ruff / format / mypy | clean | `make check`, strict mypy |
| OpenAPI paths | 41 | `python -c "from fin_api.main import app; print(len(app.openapi()['paths']))"` |
| Migration head | `a8e2901cb0b8` | `uv run alembic heads` |

## Demo

| Metric | Value | How measured |
|---|---|---|
| Cold start | 5 s | `make demo-reset` printed 'Fin demo is ready in 5s' (database creation, migrations, seed, API and web healthy; dependencies already installed) |
| Demo video | 58.96 s, 5.6 MB | `ffprobe docs/demo.webm` (5,881,225 bytes) |
| Accounts | 2 | `select count(*) from accounts` on `fin_demo` |
| Categories | 6 | `select count(*) from categories` |
| Transactions | 36 | `select count(*) from transactions` |
| Change-log rows | 48 | `select count(*) from changes` |
| Budgets | 2 | `select count(*) from budgets` |
| Goals | 1 | `select count(*) from goals` |
| Subscriptions | 1 | `select count(*) from subscriptions` |
| AI providers | 1 (`mock`) | `select count(*) from ai_providers` |

The demo seed is deterministic for the calendar month it runs in and is safe
to run twice (the second run reports that the user already exists).

## Screenshots

All screenshots come from the seeded `fin_demo` database at a 1280x900 Playwright
viewport, with real API data. `transactions.png` is the viewport; the rest are
full-page captures.

| File | Dimensions | Size |
|---|---|---|
| `dashboard.png` | 1280x1267 | 151 KiB |
| `transactions.png` | 1280x900 | 103 KiB |
| `subscriptions.png` | 1280x900 | 56 KiB |
| `budgets.png` | 1280x900 | 93 KiB |
| `goals.png` | 1280x900 | 74 KiB |
| `reports.png` | 1280x1118 | 119 KiB |
| `forecast.png` | 1280x1568 | 145 KiB |
| `imports.png` | 1280x1335 | 138 KiB |
| `ask.png` | 1280x1000 | 86 KiB |
| `ai-settings.png` | 1280x1061 | 101 KiB |

The screenshots show the numbers that the API returned at capture time: the
dashboard net cashflow is **€14,865.06** from **36 transactions**; the December
report is **€3,700.00** income, **€1,222.49** expenses and **€2,477.51** net.
They are not edited.

## Reproduction

```bash
make install
make web-install
make check
make demo-reset
```

The API docs at <http://127.0.0.1:8000/docs> expose every endpoint used by the
demo. The web tests use mocked API data; the screenshots use the real API.
