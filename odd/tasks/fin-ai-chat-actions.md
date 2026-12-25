# fin-ai-chat-actions

Objective: turn Fin's AI Ask into a capture chat with history/attachments and draft actions (expense/income transactions and recurring planned events) confirmed by the user, plus direction-aware OCR for receipts and bank transfers. Branch: `main`. Issue: #89. Delivery: ask-on-risk. Test runner: `make check` (py-core, API with PostgreSQL, CLI, web).

## Specs

S1. Ask attachments. `POST /v1/ai/ask` accepts `attachments` (max 4; `filename`, `media_type` in image/png|jpeg|webp or application/pdf, strict base64 `data_base64`, max 5 MiB each). Images go through the vision OCR extractor; text PDFs contribute up to 5 pages / bounded extracted text; scanned PDFs OCR up to 2 rendered pages. Typed errors (`invalid_input`) for bad base64/type/size/PDF. Attachment facts (counterparty, date, direction, positive amount + formatted amount, currency, duplicate transaction summaries) are passed to the ask model; image extraction records `ocr` usage.

S2. Chat history. `POST /v1/ai/ask` accepts `history` (max 12 `{role: user|assistant, content}` messages) and sends it to the model between the system prompt and the current question. The web Ask page keeps a thread of turns, shows previous questions/answers, supports "New chat", and sends prior turns as history (attachments only on the turn that carries them). Empty question requires at least one attachment.

S3. Draft actions, never writes. Ask responses include `proposed_actions`: validated drafts of kind `create_transaction` or `create_planned_event` with direction, signed `amount_minor` (+ income / − expense), `amount_formatted`, currency, account id/name, optional category id/name, date, counterparty/description/name/recurrence/notes. The model system prompt instructs it to propose actions for register/create requests using the provided account/category ids; it never writes. Drafts with invalid account/category/currency/date are dropped without failing the answer; a non-empty action list prevents the "insufficient data" fallback and adds `N draft(s) proposed` to `context_summary`. The Ask page renders draft cards with Confirm and Dismiss; Confirm calls `POST /v1/transactions` or `POST /v1/planned-events` (absolute amount + direction for planned events) and invalidates queries; Dismiss discards locally. Mock provider keeps working with empty actions.

S4. Duplicate warning. `create_transaction` drafts include `duplicate_transactions` when an existing non-deleted non-transfer transaction has the same date, currency and absolute amount (limit 5). The draft card shows the warning before Confirm; confirming is still the user's choice.

S5. Transfer direction in OCR and Receipts. `/v1/ai/ocr` extracts `direction` (`expense` for receipts/purchases/money sent, `income` for received transfers/deposits/refunds), defaults `expense` for legacy payloads/mocks, and returns it in `AIOCRResponse`. Category suggestion uses the signed amount for the detected direction. The Receipts page shows a Type selector (Expense/Income) prefilled from OCR direction; confirming saves `-abs(amount)` for expense and `+abs(amount)` for income, so a received bank transfer can be recorded as income. Currency OCR schema accepts 3-10 uppercase codes (USDC/USDT).

S6. Major-unit formatting in Ask. Context accounts (`balance_formatted`), transactions/tool transactions (`amount_formatted`), aggregates, budgets, subscriptions, forecasts and tool results include human-readable major-unit amounts; the system prompt says to quote `amount_formatted` for prose. Formatting uses currency minor-unit digits (2 by default, JPY 0, KWD 3) with thousands separators and sign, e.g. `-15,400.00 VES`.

S7. Ask page chat UX. The composer accepts text and up to 4 image/PDF attachments with client-side size/type validation, shows selected file chips with removal and image previews, disables send while pending, renders the threaded conversation with the answer card per turn, shows API errors per turn, and clears the thread with New chat. Existing unavailable-provider state and citations stay.

S8. Tests and docs. API tests cover attachment validation + OCR facts + income transfer action + PDF text attachment, history pass-through, draft action validation/signed amounts/planned events/duplicates/no DB writes, OCR direction/suggestion, formatted context. Web tests cover Ask thread, attachments, draft confirm/dismiss/duplicate warning, Receipts type selector/income save, `receiptTotalToTransactionMinor` direction. `make check` equivalent green; `docs/ai.md` and README updated; work committed on main linked to #89.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2, S3, S4, S6 | inline | done | API: `AIAskRequest` history/attachments, proposed action schema + `_finalize_proposed_actions`, `chat_attachments.py`, `amount_format.py`, formatted context/tools, prompt rules; tests `test_ai_chat_actions.py` (5) + updated OCR tests; full API suite 358 passed; real OpenCode text expense, transfer image income, receipt duplicate, recurring income verified |
| T2 | S5 | inline | done | `ocr.py` direction + 3-10 currency schema/prompt; `/v1/ai/ocr` direction + signed suggestion; test income direction; real OCR transfer image returned `direction: income` |
| T3 | S7 | inline | done | AskPage chat thread/history/New chat, attachments chips+validation, draft cards with Confirm/Dismiss/duplicate warning; ReceiptsPage Type selector; `askAttachments.ts`, `ocr.ts` direction helper; web 329 tests + typecheck/build green; live UI draft confirm created +$150 and was cleaned up |
| T4 | S8 | inline | done | docs/ai.md + README updated; test counts API 358, web 329, py-core 82; ruff/format/mypy clean; commits + issue #89 closure recorded below; release bump pending |

## Log

L1 (user, verbatim): "Ok vuelve a probar la aplicación usando la IA 
La idea es que la aplicación se una especie de chat de IA que le vas pasando todos tus gastos y egresos que como automatizar cosas como gastos e ingresos mensuales de forma que se pueda tener constancia de tus ingresos 

Ejemplo le mando la foto de una factura y me lo descontando o le envío una tranferencia bancaria que recibí para que lo registre como un ingreso"

L2: QA re-test with OpenCode native provider confirmed Ask is read-only, Receipts OCR works for invoices but saves a received-transfer image as an expense, no AI recurring events exist, and Ask misreads VES minor units. Report listed five gaps/features.

L3 (user, verbatim): "Haz todo eso"

L4: Issue #89 opened. Implementing attachments/history/drafts in Ask, direction-aware OCR + Receipts Type selector, formatted amounts in context, duplicate warnings, tests, docs.

L5: Backend completed. `POST /v1/ai/ask` accepts history (max 12) and attachments (max 4, 5 MiB, images/PDF), returns `proposed_actions` drafts validated against real accounts/categories without writing; duplicates flagged; `context_summary` adds "N draft(s) proposed"; Ask context/tools include major-unit formatted amounts (`-15,400.00 VES`, `150.00 USD`) and categories. OCR extraction now returns `direction` (expense/income), schema accepts 3-10 codes and `/v1/ai/ocr` returns direction + signed category suggestion. Tests: new `test_ai_chat_actions.py` (proposal/no-write, validation/duplicates/planned event, history+income transfer image+formatting, PDF text, attachment validation) and OCR direction tests; full API 358 passed, ruff/format/mypy clean.

L6: Web completed. AskPage is a threaded chat with attachments, draft action cards (Confirm/Dismiss, duplicate warning) and history; ReceiptsPage has an Expense/Income Type selector prefilled from OCR direction and saves received transfers positive. Tests: AskPage thread/drafts/attachment tests, ReceiptsPage income test, ocr direction test; web 329 tests + typecheck/build green.

L7: Real OpenCode Go QA after restarting the live API: text expense produced an `Efectivo USD` / `Comida` expense draft (-12.00 USD, 2026-12-25); transfer image produced an income draft (+150.00 USD, Maria Perez, 2026-12-24) after clarifying the account in a follow-up message (history works); receipt image was recognized as an existing duplicate and not proposed; recurring salary produced a monthly `create_planned_event` draft (500.00 USD, 2027-01-01, Binance Simple Earn); OCR of the transfer image returned `direction: "income"`. Browser UI showed the INCOME DRAFT card, Confirm created the transaction (`REGISTERED MARIA PEREZ ($150.00).`), then the test transaction was deleted. Model follow-up missed returning `proposed_actions` once despite claiming a draft; prompt strengthened to require the array whenever a draft is promised.

L8: Commits 01c001a (API), 738197d (web), dfad55d (docs) on main; issue #89 closed. Release bump `289e5f3` and tag `v0.4.0` pushed (includes #88 + #89); release workflow run 51741778756 completed with all 5 jobs green (py-core, AppImage, Android APK, desktop Windows installer, Publish GitHub release). Docs commit `22af84f`.
