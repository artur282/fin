# fin-senal-ui

Objective: implement the chosen **Señal** design system across the web client, keeping all logic, labels and tests, and publish reusable tokens for desktop (Tauri) and Android. Branch: `main`. Runner: `npm run typecheck`, `npm test`, `npm run build`, plus Playwright QA at 1440x900 and 390x844.

## Specs

S1. Tokens. Archivo self-hosted from `public/fonts` (no third-party font requests); paper #FFFFFF, ink #111111, muted #5F5F5F, gray #8A8A8A, light gray #F4F4F4, signal red #E23B2E, signal dark #C7261B, positive #0A6B3D, positive soft #E2F0E7, warning #B36B00, warning soft #F7E9CF. Zero radius, 2 px black borders, no shadows, uppercase small labels/buttons with wide tracking. Tokens also exported as `design/senal/tokens.json`.

S2. Shell. Desktop: 240 px black sidebar with white text and a red active item, topbar with breadcrumb, email and square avatar, white content on a Swiss grid. Mobile: white topbar with the Fin brand, hamburger and avatar; fixed bottom nav with Home/Moves/Budgets/Reports/Ask; full-screen black drawer with every route and sign out. Auth pages use a split black statement panel and a white form.

S3. Components. Buttons, inputs, selects, textareas, cards, badges, banners, empty states, spinners, progress bars, tables, cashflow bars and the forecast band all follow the Señal palette and shape. Positive amounts are green, negative and signal are red, warnings ochre.

S4. Pages. Every existing route (login, register, dashboard, accounts, transactions, subscriptions, budgets, goals, reports, forecast, imports, ask, AI settings, settings) renders in Señal. No business logic, API call, label or test contract changes.

S5. Quality. `typecheck`, 76 tests and the production build pass; Playwright QA at 1440x900 and 390x844 shows no horizontal overflow, one active screen, working drawer and bottom nav, no JavaScript page errors. Screenshots in `docs/screenshots/` and `docs/demo.webm` are recaptured from the live Señal app.

## Assumptions

- A1: The Tauri desktop and Android clients are not built; they will consume `design/senal/tokens.json` when they exist.
- A2: The web client is the only production surface in this slice.
- A3: The demo uses the seeded mock AI provider; the real providers are unchanged.
- A4: The user's uncommitted repo-split edits are not staged.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | index.css, index.html, self-hosted Archivo, design/senal |
| T2 | S2 | inline | done | Layout.tsx, LoginPage, RegisterPage |
| T3 | S3, S4 | inline | done | ui.tsx, charts, progress, table and all pages |
| T4 | S5 | inline | done | Playwright 1440/390, screenshots, video, docs |
| T5 | S5 | inline | pending | make check, commit, push, close #25 |

## Log

L1 (user, verbatim): "escogo Señal ya puedes proceder con el desarrolo"

L2: Applied Señal tokens to Tailwind v4 in `index.css` (palette remap, Archivo, zero radius, no shadows) and rewrote the primitives and shell. Desktop sidebar, breadcrumb topbar, mobile bottom nav and full-screen drawer.

L3: Auth pages use a black statement panel ("Your money. One signal.") and a white form. Positive amounts moved to green; negative/signal red; warnings ochre; charts black/red; progress black/ochre/red.

L4: Playwright QA at 1440x900 and 390x844: no horizontal overflow on any route, desktop sidebar visible, mobile bottom nav visible, drawer opens/closes, brand visible, zero JavaScript page errors. The only console entry is the expected 401 from the anonymous refresh probe on the login screen.

L5: Archivo is self-hosted (latin + latin-ext WOFF2) with no Google Fonts requests; Playwright confirms `document.fonts.check("16px Archivo")` and a 200 for the local font.

L6: Recaptured the ten desktop screenshots at 1280x900, added mobile dashboard/drawer screenshots at 390x844, and re-recorded the 58.92-second demo video with the Señal UI. Updated README, evidence, demo and reviewer guide; design gallery README marks Señal as chosen and `design/senal/tokens.json` is the cross-platform source.
