# Chart

Stack: React 19 + TypeScript + Vite + Tailwind v4, Recharts (apps/fin-web)
Platforms: Web app and PWA, light theme only
Visits: on

## Top tasks
1. Record a transaction and review the ledger (Transactions, Dashboard)
2. Read the monthly report and budget status (Reports, Budgets)
3. Ask a grounded question about the ledger (Ask)

## Users and context
Single-user self-hosted personal ledger. Used at a desk and one-handed on a phone; repeat visits to check balances and record expenses.

## Brand
- Color: #E23B2E signal red for brand marks, charts, progress and focus; #C7261B signalDark for red text and filled controls; #FF8A7A signalOnDark on #111.
- Type: Archivo (self-hosted) for the interface; JetBrains Mono for identifiers.
- Keep: uppercase tracked small labels and buttons; 30px 900 uppercase page titles; 0px radius, 2px #111 borders, no shadows (design/senal/tokens.json).
- Style: Señal (chosen in odd/tasks/fin-senal-ui.md)

## Accepted
- tracked-caps-label: Señal labels are uppercase with tracking by design (tokens.json label 10px/700, button 11px/700); user chose Señal.
- heavy-weight: Señal page titles and the wordmark use 900 by design (tokens.json pageTitle 900); user chose Señal.

## Off limits
- Navigation structure and routes: keep the sidebar, bottom nav and drawer destinations.
- API contracts, auth flow, money rules and data flow: design changes never touch them.
- Dark theme: not part of this web client; one light Señal surface.
