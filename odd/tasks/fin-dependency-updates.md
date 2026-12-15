# Dependency updates and CI audits (issue #29)

Branch: main. Delivery: direct commits on main. Test runner: make check, cargo test/clippy, make android-check.

## Specs

- S1. Upgrade every open Dependabot dependency on main: actions/setup-java v6; rich <16 in fin-cli and py-core; mypy <3 in fin-api, fin-cli and py-core; reportlab <6 dev in fin-api; vite 8, vitest 5, typescript 7 and @vitejs/plugin-react 6 in fin-web; sha2 0.11 in fin-desktop Cargo; regenerate tracked uv.lock and package-lock.json files and fix any breakage so all suites pass.
- S2. .github/dependabot.yml covers all ecosystems: pip (py-core, fin-api, fin-cli), npm (fin-web and fin-desktop), cargo (fin-desktop), docker (api and web), github-actions, gradle (fin-android).
- S3. CI audits: pin workflow actions to commit SHAs with version comments; pin pip-audit and run it for py-core too; run npm audit including dev dependencies for fin-web and npm audit for fin-desktop; keep existing gates green and non-blocking where appropriate.
- S4. Replace the weak test_dependency_policy helper with packaging Version/SpecifierSet across API, CLI and py-core manifests and tracked locks; fail on unsupported specifiers, duplicate lock versions and mismatches; add negative helper tests.
- S5. Defer or close Docker major bumps that do not match CI runtimes (python 3.15, node 26) and close superseded Dependabot PRs when the main changes are pushed. Close issue #29 once alerts stay at zero.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | done | Upgraded rich/mypy/reportlab + locks, web deps, sha2 0.11, action SHA pins, dependabot ecosystems, CI audits, dependency policy tests; make check green; cargo test/clippy green with GNOME SDK env (exact command needs host libs) |
| T2 | S5 + verification | inline | done | Superseded Dependabot PRs closed after push; #30/#31 Docker majors closed as deferred (CI 3.12/24); #29 closed with alerts at 0; full make check green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (context, 2026-12-14): issue #29 remains open; 10 open Dependabot PRs #32-#41 (and older #2,#4,#5,#6,#7,#10,#30,#31). Desktop CI was red on PRs; investigate with cargo test/clippy locally.

L3 (T1, 2026-12-14): S1 package upgrades. Python: rich -> <16 in fin-cli and py-core; mypy -> <3 in fin-api, fin-cli and py-core; reportlab -> <6 in fin-api dev. Relocked apps/fin-api/uv.lock (rich 15.0.0, mypy 2.4.1, reportlab 5.1.3, ast-serialize 0.13.1) and apps/fin-cli/uv.lock (rich 15.0.0, mypy 2.4.1). Web: @vitejs/plugin-react ^6.3.1, typescript ~7.0.2, vite ^8.4.2 (resolved 8.4.3), vitest ^5.1.2; regenerated package-lock with root version 0.1.3. Desktop: sha2 0.11 (Cargo.lock sha2 0.11.3, digest 0.10 chain removed; updater.rs unchanged); desktop package-lock root version 0.1.3.

L4 (T1, 2026-12-14): S2-S4 CI/ecosystem/tests. Actions pinned to commit SHAs with version comments: checkout v7.0.1, setup-python v7.1.0, setup-java v6.3.0, setup-node v4.4.0, setup-uv v6.8.0, upload-artifact v7.0.2, download-artifact v8.0.2, rustsec/audit-check v2.0.0, softprops/action-gh-release v2.6.2, dtolnay/rust-toolchain pinned to stable commit with explicit toolchain input. Audits: pip-audit pinned to 2.10.1 and added to py-core; web npm audit includes dev dependencies; desktop npm audit added; audit steps continue-on-error. dependabot.yml adds npm /apps/fin-desktop and gradle /apps/fin-android. tests/test_dependency_policy.py in API and CLI rewritten with packaging Version/SpecifierSet/Requirement across API, CLI and py-core manifests and tracked locks, failing on unsupported specifiers, duplicate lock versions and mismatches, with negative helper tests (RED: 6 failed each before manifest/lock updates; GREEN: 12 passed each).

L5 (T1 verification, 2026-12-14): make check green (py-core 64, API 203, CLI 90, web 198). Exact "cd apps/fin-desktop/src-tauri && cargo test && cargo clippy --all-targets -- -D warnings" fails on this host because system pkg-config lacks cairo, gdk-pixbuf, libsoup-3.0 and javascriptcoregtk-4.1. With the documented GNOME SDK env from scripts/desktop-build.sh (PKG_CONFIG_PATH, PKG_CONFIG_SYSROOT_DIR, RUST_FONTCONFIG_DLOPEN) cargo test passes (89 lib + 63 bin, 1 network E2E ignored) and cargo clippy --all-targets -- -D warnings passes. Local audits with pinned pip-audit on fin-api/fin-cli found no known vulnerabilities; npm audit on fin-web/fin-desktop reports 0 vulnerabilities.

L6 (T2 for parent): Deferred Docker PRs #30 (python 3.15-alpine) and #31 (node 26-alpine) conflict with CI python 3.12 / node 24 and requires-python >=3.12. Superseded open PRs to close after push: #2, #4, #5, #6, #7, #10, #32-#41. Close issue #29 once alerts stay at zero.

L6 (closure, 2026-12-14): full integration gates green (80/307/116/295, Android, cargo 126+72, clippy); Dependabot alerts 0; superseded PRs and #29 closed; Docker major bumps #30/#31 closed as deferred.
