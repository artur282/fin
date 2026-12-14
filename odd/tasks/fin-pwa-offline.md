# PWA offline service worker (issue #48)

Branch: main. Delivery: feature commits on main. Test runner: make web-check.

## Specs

- S1. Add public/sw.js and src/lib/pwa.ts with same-origin caching that never intercepts /v1, /health, non-GET or cross-origin: navigation network-first with cached /index.html fallback; static assets cache-first/SWR; precache app shell; activate cleans old caches.
- S2. Register only in production builds when serviceWorker exists; versioned cache name; updateViaCache none; tests for pure route/caching decisions where feasible.
- S3. Fix manifest to Señal colors and icons; nginx serves /sw.js with no-cache; update README limitations to say the app shell loads offline while browser data/auth offline stays unchanged.
- S4. make web-check green.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | done | sw.js + pwa.ts + manifest/nginx; typecheck, 212 web tests, build green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): index.html has manifest metadata, manifest colors mismatch Señal (#0f766e vs #e23b2e), main.tsx only mounts React, nginx caches assets immutable 30d.

L3 (web, 2026-12-14): public/sw.js app-shell worker with /v1,/health,non-GET,cross-origin bypass, versioned cache, /index.html navigation fallback; src/lib/pwa.ts production-gated registration and helpers; manifest Señal colors; nginx /sw.js no-cache; README updated. typecheck, 212 tests and build green. Open: old icon.svg palette untouched.
