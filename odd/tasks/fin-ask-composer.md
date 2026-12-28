# fin-ask-composer

Objective: make Ask (Preguntar) feel like a modern AI chat: centered greeting when empty, a bottom composer with attach (+), removable image/PDF chips, auto-growing input (Enter sends, Shift+Enter newline), provider/model selector and send button; the conversation survives route changes within the session. Branch: `main`. Issue: #97. Delivery: ask-on-risk. Test runner: `npm run typecheck && npm run test && npm run build` in `apps/fin-web`; full `make check` at closure.

## Specs

S1. Empty state. With no turns, Ask shows a centered greeting block (localized) above the composer: title, short helper text and up to three suggestion prompts that fill the composer when clicked.

S2. Composer. A single Señal-styled bar at the bottom of the chat (sticky while scrolling):
- attach (+) button opening the hidden file input accepting JPEG/PNG/WebP/PDF, up to 4 attachments of 5 MiB each; selected files render as removable chips/thumbnails inside the composer, with validation errors inline.
- auto-growing textarea (1-6 rows), max 2000 characters, placeholder, Enter sends and Shift+Enter inserts a newline; disabled send when empty or asking.
- provider/model selector listing every enabled provider (provider label + model) when more than one exists; the chosen provider is sent as `provider_id` with the ask request (local and server).
- send button with pending spinner state.
S3. Chat thread. User bubbles right with attachment thumbnails, assistant answers as cards with citations, context, and draft cards with Confirm/Dismiss. Page header stays compact (`Ask`) with a `New chat` action when a conversation exists.

S4. Session persistence. Navigating away from Ask and back renders the existing conversation (module-level store, no reload persistence). `New chat` clears it. In-memory only; nothing is written to the ledger without confirmation.

S5. Localization and accessibility. Every new string has an ES translation; controls have accessible names, the composer is a labelled form, Enter/Shift+Enter behavior is documented in the placeholder/hint.

S6. Tests and docs. AskPage tests cover greeting + suggestions, attach button/chips/removal/errors, Enter vs Shift+Enter, provider selector and provider_id, pending state, persistence across remount and New chat. Update README/docs if copy changes. Commit on `main` linked to #97.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | inline | done | `AskPage.tsx` rewritten: centered greeting + suggestion chips when empty, single Señal composer with attach (+), removable chips, auto-grow textarea (Enter sends, Shift+Enter newline), provider/model selector when multiple enabled providers send `provider_id`, send button, sticky bottom composer in conversations, module-level turn cache with New chat reset; `AskPage.test.tsx` 14 tests green |
| T2 | S5, S6 | inline | done | ES dictionary entries/patterns for greeting, suggestions, placeholder, attach label, provider label, char hint, attachment hints; accessible labels (Message, Attachments, Send, Remove file, AI provider); web typecheck/build ok, 50 files / 397 tests green; README/ROADMAP updated |

## Log

L1 (user, verbatim): "mejora la parte donde se envian mensaje y se adjuntan  archivos y imagenes en Preguntar @pasted-image-1.png que esa tipo los chats de ia" (reference image: centered greeting above a pill composer with + attach, placeholder, model picker and mic).

L2: Issue #97 opened.

L3: Implemented the composer redesign and tests; ES copy added to the dictionary; AskPage tests cover greeting/suggestions, Enter vs Shift+Enter, provider selector/provider_id, remount persistence + New chat, attachment chip removal, drafts and errors.

L4: Released in v0.8.1 (9f32e6d, Release run 52402571618 green). Verified in the installed Windows app after auto-update: centered Spanish greeting ("¿QUÉ QUERÉS SABER SOBRE TU DINERO?"), suggestion chips, single composer with Adjuntar archivos (+), placeholder, counter and "Enter para enviar · Shift+Enter para una nueva línea"; real OpenCode deepseek-v4.1-flash ask answered with citations and localized context summary. Remaining mixed-language composer hint fixed under #99 and released as v0.8.2.
