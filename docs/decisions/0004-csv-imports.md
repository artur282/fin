# 0004 — CSV imports are a two-step, idempotent pipeline

Status: accepted (2026-12-11)

## Context

Bank exports differ in delimiter, date format and column names, and users need
to see what will be imported before it lands in their ledger. Re-uploading the
same statement must not duplicate transactions.

## Decision

`POST /v1/imports/preview` receives the raw CSV text as a JSON string plus a
column mapping, parses every row and stores the import with its content and
mapping. It returns every row with a row-level error or duplicate flag, and it
never writes to the ledger.

`POST /v1/imports/{id}/commit` re-parses the stored content, creates one
transaction per valid non-duplicate row through `apply_mutation`
(`source="import"`), and uses a stable `external_id` (the mapped column or a
SHA-256 of date, amount, description and counterparty). The existing partial
unique index on `(account_id, external_id)` makes a second commit a no-op.

Each insert runs in its own savepoint so one bad row cannot abort the batch. A
row is never partially written: preview and commit share the same parser.

## Consequences

- Limits: 10 MiB and 5000 data rows per import; larger files are rejected with
  a typed error.
- The raw statement is stored server-side so commit is deterministic; it is not
  exposed by the history endpoints.
- PDF (text-based) reuses this pipeline: `pdfplumber` extracts the first table that contains
  every mapped column, converts it into the same canonical CSV and stores that text with the
  PDF's SHA-256 and `source_format="pdf"`. Commit stays source-agnostic and idempotent, and
  the raw PDF is not persisted. Scanned/image PDFs return a typed 400 because v1 has no OCR.
- Bank-specific formats and OCR stay out of scope.
