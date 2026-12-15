# Fin web

React 19 + TypeScript + Vite client for Fin. This is the Phase 1 client: sign in,
dashboard, accounts, transactions, subscriptions, budgets, goals, monthly reports,
cashflow forecast, CSV/PDF imports, Ask and AI provider settings. Every number comes
from the API, and features the API does not expose stay disabled.

The forecast chart and the cashflow chart are lazy-loaded, so Recharts stays out of the
main bundle until a chart is rendered.

## Requirements

- Node.js 24 (npm 11 is bundled with it).
- A running Fin API at `http://127.0.0.1:8000`.

## Develop against the local API

```bash
npm install
npm run dev
```

Vite serves the app at `http://localhost:5173` and proxies `/v1` and `/health`
to `http://127.0.0.1:8000` (see `vite.config.ts`). Same-origin requests mean the
httpOnly refresh cookie set by the API works in development without CORS tricks.

Start the API from the repository root:

```bash
make db-up
cd apps/fin-api
uv run fin-api migrate
uv run fin-api seed     # optional demo@example.com / demo-password-123
uv run fin-api serve
```

To talk to a different API instead of the proxy, set `VITE_API_URL`:

```bash
VITE_API_URL=https://fin.example.com npm run dev
```

That API must allow the dev origin in `FIN_CORS_ORIGINS` and must send the refresh
cookie with `credentials: include`.

## Scripts

| Script | What it does |
|---|---|
| `npm run dev` | Vite dev server with the `/v1` and `/health` proxy |
| `npm run build` | `tsc --noEmit && vite build`, output in `dist/` |
| `npm run typecheck` | `tsc --noEmit` |
| `npm run test` | `vitest run` |
| `npm run preview` | Serve the production build locally |

Vitest covers the money helpers (decimal to minor units, negatives, half-away-from-zero
rounding, formatting, monthly cashflow), account balance derivation, the API client's
401 -> refresh -> retry behavior, and a LoginPage accessibility smoke test (labelled
fields and an explicit submit button).

## Auth model

- The access token is a 15-minute JWT held in a module variable in `src/lib/api.ts`.
  It is never written to `localStorage`, `sessionStorage` or a JS-readable cookie.
- The refresh token is an httpOnly `fin_refresh` cookie set by the API. The browser
  sends it with `POST /v1/auth/refresh` (**no request body**, `credentials: "include"`);
  JavaScript never reads or stores it. The route validates a JSON body when one is
  present, so sending `{}` would be rejected; keeping the body empty is what selects
  the cookie path.
- A request that returns `401` with code `unauthorized` triggers exactly one refresh
  and one retry. If that fails, the in-memory session is cleared and the protected
  layout redirects to `/login`.
- On page load the app tries to restore the session from the refresh cookie.
- Register is a bootstrap path: the API rejects it once the instance has a user
  (`403`). The server error is shown verbatim. When the server requires a verified
  email, registration returns the account without tokens and the login page tells
  the user to check their email.
- Forgot password sends `POST /v1/auth/password/forgot` and shows the generic
  response. `/reset-password` reads `token` from the query string, enforces an
  8-128 character password with confirmation, and returns to `/login` with a notice.
- `/verify-email` posts the query token once; when it is missing or invalid the
  page offers to resend the verification email through
  `POST /v1/auth/email/resend`. Settings also offers a resend action for a signed-in
  profile.

## Routes

| Route | Content |
|---|---|
| `/login` | Sign in; links to password recovery |
| `/register` | Bootstrap registration; server errors shown verbatim |
| `/forgot-password` | Request a password reset link |
| `/reset-password?token=...` | Choose a new password; returns to `/login` |
| `/verify-email?token=...` | Verify the email address or resend the link |
| `/` | Dashboard: base-currency net cashflow, 6-month chart, balances, latest 10 |
| `/accounts` | List (including archived), create and archive accounts; balances from real transactions |
| `/transactions` | Cursor-paginated ledger with filters, load more, create form |
| `/settings` | Profile, devices with revoke, honest disabled data actions, sign out |

Every route except the public auth pages (`/login`, `/register`, `/forgot-password`,
`/reset-password`, `/verify-email`) and `/welcome` is protected and redirects to
`/login` when there is no session.

## Money rules

- Amounts cross the API as integer minor units plus an ISO-4217 currency.
- Decimal input is parsed with string arithmetic (no float math) and rounded half
  away from zero at the currency precision, so `1.005` EUR is `101` minor units.
- Formatting uses `Intl.NumberFormat` with the account currency.
- Account balances are `opening_balance_minor` plus every transaction returned by the
  API (deleted rows are already excluded server-side).
- The dashboard cashflow uses only transactions in the user's base currency. Other
  currencies are counted and called out instead of being converted, because no FX
  rates are exposed in this slice.
- The dashboard walks the cursor API up to 50 pages x 200 transactions (10,000 rows).
  If that cap is reached the UI says so instead of pretending the totals are complete.

## PWA

`public/manifest.webmanifest`, `public/icon.svg`, `public/sw.js` and the
`theme-color` meta tag make the app installable and let the app shell load offline.
`src/lib/pwa.ts` registers the worker only in production builds when the browser
exposes Service Workers, using `updateViaCache: "none"` and a versioned cache name.
The worker precaches `/`, `/index.html`, `/manifest.webmanifest` and
`/icon.svg`, serves navigations network-first with the cached shell as fallback,
caches same-origin static assets cache-first after a 200 response, and deletes old
Fin caches on activate. It never intercepts `/v1`, `/health`, non-GET or
cross-origin requests.

Offline support is limited to the app shell. Browser data reads and writes,
authentication and cookies still require the network; this web client does not
consume the API sync endpoints yet, so there is no background sync, outbox or push
notification support. This is a documented limitation, not a hidden fake.

## Docker

```bash
docker build -t fin-web .
docker run --rm -p 8080:80 fin-web
```

The Dockerfile builds with `node:24-alpine` (`npm ci` + `npm run build`) and serves
the static bundle from `nginx:alpine`. `nginx.conf` falls back to `index.html` so SPA
routes work. In the VPS stack Caddy terminates TLS and routes `/v1` to the API, so the
default empty `VITE_API_URL` (same origin) is the intended deployment.

## Layout

```text
src/
  components/   small accessible UI primitives, layout, chart, table, error boundary
  lib/          api.ts, auth.tsx, money.ts, queries.ts, types.ts, format.ts, balances.ts, pwa.ts
  pages/        Login, Register, Dashboard, Accounts, Transactions, Settings
  App.tsx       providers, router, query client
  main.tsx      entry point
public/         manifest, icon and service worker
```

## Limitations (honest)

- This slice has auth, accounts, transactions and the dashboard only. There are no
  subscriptions, budgets, goals, reports, forecasts, imports, receipts, AI screens or
  "ask your money" features. The API does not expose them yet either.
- Accounts can be created and archived; editing or unarchiving is not in the UI yet.
- Transactions can be listed, filtered, paginated and created; editing, deleting and
  bulk categorization are not in the UI yet.
- The base currency is read-only in Settings because the API has no profile update
  endpoint in this slice.
- Data export and "delete all data" are disabled on purpose with a "not available
  yet" note. No button pretends to work.
- The service worker caches only the app shell: the shell loads offline, while
  browser data reads and writes, authentication and cookies still require the
  network. There is no offline data cache, client outbox or sync UI.
- Multi-currency cashflow is not converted (no FX rates in this slice).
- Registration only succeeds on an instance with no users.
- The UI copy is English; API error messages are displayed exactly as the server
  returns them.
