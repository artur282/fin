package com.artur282.fin.ui.features

/** Send needs a non-blank question and no in-flight request. */
internal fun canSend(question: String, asking: Boolean): Boolean = !asking && question.isNotBlank()

/**
 * Ask accepts an attachment-only turn, matching AskViewModel.ask(). The
 * question alone is not enough to enable Send while a request is running.
 */
internal fun canSubmit(question: String, asking: Boolean, hasAttachments: Boolean): Boolean =
    canSend(question, asking) || (!asking && hasAttachments)

/** Short example prompts shown on the empty Ask screen. */
internal val askSuggestions: List<String> = listOf(
    "How much did I spend this month?",
    "Show my top spending categories",
    "What subscriptions renew next month?",
)
