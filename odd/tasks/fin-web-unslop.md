# Unslop Fin web (issue #69)

Objective: apply the unslop and unslop-anything design skills to the Fin web app without changing the chosen Señal brand (uppercase tracked labels, 900 page titles, square 2px black borders), fixing the web floor and craft defects from the audit.
Branch: main (work units as commits). Delivery strategy: ask-on-risk. Test runner: make check (web-check: typecheck, vitest, vite build) and Playwright probes.

## Specs

- S1 Contrast. Signal-red text and filled primary/active controls use signalDark #C7261B (5.64:1 on white, white on #C7261B 5.64:1); #E23B2E stays for the brand mark, charts, progress/error boundaries and focus ring. Warning text is #7A4A00 (6.24:1 on #F7E9CF, 7.48:1 on white). Input placeholders are #6B6B6B (5.33:1). Meta text on the black shell uses at least white/60 (7.22:1); dark aside eyebrows use signalOnDark #FF8A7A (8.24:1). Disabled controls stay exempt.
- S2 Targets and inputs. Inline card actions and Back links are at least 24 px tall, and 44 px on coarse pointers. The mobile menu button, mobile brand link, bottom nav and sidebar rows reach 44 px on coarse pointers. Checkboxes are 24 px (shrink-0) and their label rows reach 44 px on coarse pointers. Buttons and selects are at least 44 px on coarse pointers. Inputs, selects and textareas use 16 px text (>=44 px tall), so iOS does not zoom on focus. Buttons have pressed states.
- S3 Responsive. No page horizontal overflow at 320, 390, 768, 1280 or 1920 px, or at 640 px (200% zoom). Cards and grid items use min-w-0; TransactionTable shows Account and Category only at lg and scrolls inside its wrapper. Card grids that pair long and short content align to start (Dashboard, Accounts, Reports) so no hollow stretched boxes remain. Reports shows "No anomalies detected." once. Localized Month inputs fit (w-56) and PageHeader keeps actions on the right at desktop and stacks on mobile.
- S4 Mobile menu dialog. Opening the mobile menu moves focus to Close, marks the app shell and bottom nav inert, traps Tab inside the dialog, closes on Escape and returns focus to the Open menu button when closed by Escape or Close.
- S5 Type, copy, motion. 9 px text is bumped to the Señal 10 px label token; sentence-case hints and errors use 12 px; card titles use 14 px. The error boundary and fallback error message say what failed and the next step. Auth footer meta has no middle dots. The static AI badge on answers is removed. ProgressBar no longer animates width.
- S6 Artifacts. .unslop-anything/chart.md, config.json (accepted brand rules tracked-caps-label and heavy-weight) and visit report; design/senal/README.md and tokens.json document signalDark/signalOnDark/warningInk; wiring record check is accounted for in the visit report (one intentional handler change).
- S7 Verification. make check passes. Playwright re-probe on the demo shows zero contrast failures, zero <24 px targets (outside the skip link), no horizontal overflow at 320/390/640/768/1280/1920, focus reaches Close inside the open mobile menu and stays there, and the drawer restores focus to Open menu when closed. Touch emulation shows 44 px controls and 24 px checkboxes. Issue #69 closes after commits.

## Tasks

- T1 [S1] inline - done (e3b9deb, fa7a05e, 048887d)
- T2 [S2] inline - done (e3b9deb, fa7a05e, 048887d)
- T3 [S3] inline - done (e3b9deb, 048887d)
- T4 [S4] inline - done (e3b9deb, 048887d)
- T5 [S5] inline - done (e3b9deb, fa7a05e, 048887d)
- T6 [S6] inline - done (bfffb2c: chart, config, visit report, Señal tokens/README, ignore rule for wiring.json)
- T7 [S7] inline - done (make check passed; Playwright/dom-probe clean; commits e3b9deb..bfffb2c; issue #69 closed)

## Log

- L1 (user, verbatim): "Usa estás dos skills para mejorar el diseño de la aplicación https://github.com/erkamyaman/unslop-anythinghttps://github.com/heydamir/unslop"
- L2: Installed unslop-anything and unslop into ~/.config/opencode/skills (installed skills are user-level, not committed). Audit run: detector on src (105 findings: 91 tracked-caps-label, 6 heavy-weight, 4 template-punctuation, 2 oops-error, 1 animate-layout, 1 static-badge); Playwright screenshots + dom-probe on 13 routes at 390/768/1280/1920; 200% zoom (640 px) and 320 px checks; keyboard tab and mobile drawer checks. Case: light treatment inside the chosen Señal brand. Brand tells accepted: tracked-caps-label and heavy-weight (design/senal/tokens.json, README rule 5, user chose Señal in odd/tasks/fin-senal-ui.md). Issue #69 opened. Demo server started with scripts/demo.sh against fin_demo seed.
- L3: Fixed contrast (signalDark/signalOnDark/warningInk/placeholder/white opacity), target sizes (coarse-pointer 44 px, 24 px links/checkboxes, 44 px menu/brand, shrink-0), 16 px inputs, responsive overflow (min-w-0, table columns lg, items-start grids, w-56 month inputs, PageHeader flex), Reports duplicate anomalies copy, mobile drawer focus/inert/trap/restore, type drift (9->10 px labels, 12 px hints/errors, 14 px card titles), error copy, auth footer copy, static AI badge, ProgressBar layout transition, pressed states, Add transaction header anchor.
- L4: Verification 2026-12-17: make check passed (py-core 80, API, CLI, fin-web 299 tests + vite build). Playwright probes: 0 detector findings with config ignoreRules; dom-probe clean (0 contrast fails, 0 <24 px targets, no clipping, no overflow) at 320/390/640/768/1280/1920; drawer focus trap/inert/restore verified; touch emulation 44 px controls, 24 px checkbox; input font 16 px. Wiring check kept 35/35 links, 2/2 test ids, 32/32 files; 1 intentional onClick handler change (closeMenu) documented in the visit report. Report: .unslop-anything/visits/2026-12-17-1230-web-app.md.
- L5: Feature closed. Commit series on main: e3b9deb (primitives/shell), fa7a05e (auth pages), 048887d (app pages), bfffb2c (docs/artifacts), and this verification log commit. Issue #69 closed; pushed to origin/main. Not released: web-only design/accessibility polish, no packaging or API change.
