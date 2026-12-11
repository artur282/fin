# 60-second Fin demo

The demo runs locally with disposable PostgreSQL, deterministic seed data and the
real API + web client, styled with the **Señal** system. Every number on screen
comes from those rows; nothing is mocked except the optional AI provider (`mock`),
which is labelled as such.

A recorded run (58.92 seconds) is in [`demo.webm`](demo.webm).

## Requirements

- Docker (the demo uses the disposable `postgres:16-alpine` container on port 55432).
- Python 3.12 + [uv](https://docs.astral.sh/uv/) and Node.js 24.
- Dependencies installed once:

```bash
make install
make web-install
```

## Run it

From the repository root:

```bash
make demo-reset
```

`make demo-reset` drops and recreates the `fin_demo` database, migrates, seeds,
and serves:

- Web: <http://127.0.0.1:5173>
- API docs: <http://127.0.0.1:8000/docs>
- User: `demo@example.com`
- Password: `demo-password-123`

Press <kbd>Ctrl</kbd>+<kbd>C</kbd> to stop both servers. `make demo` keeps the
existing `fin_demo` data instead of resetting it.

Cold start (database ready, migrations applied and servers healthy) measured
5 seconds on the development machine; installing dependencies is not included.

## The 60-second tour

| Time | Screen | What to point at |
|---|---|---|
| 0:00 | Login | Sign in with the demo credentials. The access token stays in memory; the refresh token is an httpOnly cookie. |
| 0:05 | Dashboard | Net cashflow **€14,865.06** from **36 transactions**, the 6-month chart and the two account balances. |
| 0:15 | Transactions | Filters, real counterparties and categories, and the cursor-based 'Load more'. |
| 0:25 | Subscriptions | The confirmed Netflix subscription with its next renewal and normalized monthly/annual cost. |
| 0:30 | Budgets | Groceries and Housing budgets; spending is computed from the category subtree. |
| 0:35 | Reports | December 2026: **€3,700.00** income, **€1,222.49** expenses, **€2,477.51** net; top categories/counterparties and the FX note. |
| 0:42 | Forecast | 3/6/12-month projection with the observed lower/upper band and subscription renewals. |
| 0:48 | Imports | Upload a CSV, map the columns, preview 2 valid rows and commit; the transactions appear in the ledger. |
| 0:54 | Ask | The seeded `mock` provider answers with an explicit '(mock)' label and cites a real transaction plus `month.net`. |

Screenshots of every step are in [`docs/screenshots/`](screenshots/). The
measured numbers, test counts and CI run are in [`docs/evidence.md`](evidence.md).

## What the demo proves

- The deterministic core works with no AI key: accounts, transactions, budgets,
  goals, reports, forecast, imports and sync.
- The AI gateway is optional and explicitly labelled; the demo uses the
  deterministic `mock` provider so it needs no external network.
- Money is integer minor units plus ISO-4217; reports are single-currency until
  FX exists, and the exclusion is counted and disclosed.

## Cleanup

```bash
make db-down
```

This stops the disposable PostgreSQL container. The `fin_demo` database lives in
that container, so the next `make demo-reset` starts from a clean seed again.
