# Receipt OCR and scanned-PDF OCR (issue #50)

Branch: main. Delivery: feature commits on main. Test runner: make check.

## Specs

- S1. Extend py-core multimodal chat minimally with image attachments (mime + base64) supporting OpenAI-compatible, Anthropic, Gemini and deterministic Mock providers; text-only calls unchanged.
- S2. API OCR endpoint (e.g. POST /v1/ai/ocr): strict base64, max 5 MiB, JPEG/PNG/WebP magic sniff, re-encode/strip EXIF via Pillow, use enabled vision provider or mock, return merchant/date/amount_minor/currency/usage with typed errors when no vision provider; no image stored server-side; enforce existing AI cost path.
- S3. Scanned-PDF import fallback: when a PDF has no extractable text/table, render bounded pages to images and use OCR to extract rows into the existing preview/commit pipeline; typed error when OCR unavailable; text-based PDFs and existing error semantics preserved.
- S4. Web receipt UI with image picker, extracted-field preview and confirm to create transaction; Imports copy updated; CLI optional ocr command; tests use mock provider only; make check green; docs updated.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 API/py-core | delegated | done | multimodal py-core + /v1/ai/ocr + scanned PDF fallback + fin ocr; core 80, API 257, CLI 116 green |
| T2 | S4 web/CLI | delegated | done | CLI ocr; web /receipts flow, Imports/AI copy; web 272 tests + build green |
| T3 | verification/docs | inline | done | README/ROADMAP/docs/ai.md/docs/cli.md updated; full make check (80/307/116/295) + cargo/android gates green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): providers are text-only; pdf_import raises 400 OCR unsupported when no table; pdfplumber/pypdfium2/pillow locked; ImportsPage handles CSV/PDF base64 up to 10 MiB; tests use reportlab and mock provider.

L3 (API+py-core+CLI, 2026-12-14): py-core multimodal image attachments across providers + deterministic mock OCR JSON; API /v1/ai/ocr with base64/5 MiB/mime/EXIF validation, vision gating, structured receipt schema, cost caps and ai_usage kind ocr migration e7b4c2d9a1f3; scanned PDF fallback renders up to 10 bounded pages into existing preview/commit; fin ocr CLI. core 80, API 257, CLI 116 green. Web receipt UI and docs remain.

L4 (web, 2026-12-14): types/api ocrReceipt, lib/ocr validation + expense sign, /receipts page with image preview, extracted field editor, account/category selection, confirm creates transaction, typed no-vision/cost-cap/invalid errors, local-profile notice; ImportsPage scanned-PDF copy updated; AISettingsPage vision hint; 272 web tests + typecheck + build green.

L5 (final verification, 2026-12-14): full gates green (80/307/116/295; Android and desktop gates green).
