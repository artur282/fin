# fin-pdf-import

Objective: implement plan §3.9 second step (issue #23) — import text-based PDF statements through the same preview/commit pipeline as CSV, and report scanned PDFs as unsupported (no OCR in v1). Branch: `main`. Runner: `make check`.

## Specs

S1. PDF preview. `POST /v1/imports/preview-pdf` accepts JSON `{account_id, filename, content_base64, mapping}`. Decode base64 strictly; reject invalid base64 with 400 `invalid_input`; reject decoded content over 10 MiB with 400 and `details.bytes/max_bytes`. Verify the account belongs to the user and is not deleted (404 otherwise). Extract tables with `pdfplumber`. Use the first table whose header contains every mapped column; if tables exist but none matches, return 400 with the found header and missing columns; if no table exists at all, return 400 with a message that says scanned PDFs are not supported because v1 has no OCR. Build a canonical CSV from that table and reuse the existing CSV parser, duplicate detection and row limits. Return the same `ImportPreviewResponse` as CSV.

S2. Persistence and commit. `Import` gains `file_hash` (nullable SHA-256 hex) and `source_format` (`csv`/`pdf`, default `csv`). CSV preview also stores the content hash and `csv`. PDF preview stores the canonical CSV in `content`, the mapping, the hash of the PDF bytes and `pdf`. Commit re-parses the stored canonical CSV with the existing code, so it is idempotent and source-agnostic. `ImportOut` exposes `file_hash` and `source_format`. The raw PDF is not stored.

S3. Web. The imports page accepts `.csv,.pdf`. A PDF is read locally as bytes, base64-encoded and sent to `preview-pdf`; a CSV keeps the existing text path. Preview, commit, errors, duplicates and history stay the same, and the history shows whether the import was CSV or PDF. The 10 MiB client check applies to both.

S4. Quality. Tests for the happy path, missing columns, blank/scanned PDF, invalid base64, size limit, foreign account, commit/re-commit and CSV regressions. No network in tests. Ruff, format, mypy strict, pytest, web typecheck/tests/build and `make check` pass. Docs and issue #23 reflect the real state.

## Assumptions

- A1: Text-based PDFs with extractable tables (ruled or whitespace-aligned) are in scope; scanned/image PDFs return a clear 400.
- A2: The raw PDF is not persisted; the canonical CSV extracted from the selected table is stored so commit is deterministic and source-agnostic.
- A3: JSON base64 keeps the API JSON-only (S1 of the previous slice); no multipart endpoint.
- A4: The first table that contains all mapped columns wins; multiple tables are not merged.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2 | delegated | done | routes/imports.py + services/pdf_import.py + model/schema/migration 733e0891ca7a + 7 tests |
| T2 | S3 | delegated | done | web imports page + base64 helper + tests, 65 web tests green |
| T3 | S4 | inline | done | 159 API + 65 web tests, browser E2E, docs, issue #23 |

## Log

L1 (user, verbatim): "Continúa toma la decisión que consideres pertinente"

L2: Decision — finish the import plan with PDF (#23) before moving to desktop/Android. `pdfplumber` and `reportlab` (dev) added by the parent; API and web work in parallel on disjoint surfaces.

L3: T2 complete and spot-checked by the parent: 65 web tests green. PDF files are read as base64 with a 32 KiB chunked encoder, dispatched to /v1/imports/preview-pdf, and the history shows a CSV/PDF badge. Typecheck and build were green in the worker report.

L4: T1 complete and spot-checked by the parent (46 imports+PDF tests green). The parent fixed the canonical CSV to use the mapping delimiter (a non-comma mapping previously failed) and added a test for it. Full API suite: 159 tests.

L5: End-to-end verified against the real API and PostgreSQL: a reportlab PDF with a Date/Amount/Payee table previewed 2 rows and committed 2 transactions with source=import; re-commit created 0; history showed source_format=pdf and a 64-char hash. In the browser, the same PDF was read as base64, previewed with 2 duplicate flags, committed with created 0/skipped 2 and shown with a PDF badge; no console errors. make check green: 59 py-core + 159 API + 65 web.
