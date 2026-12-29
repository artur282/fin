package com.artur282.fin.ui.features

import java.util.Locale

private val ALLOWED_ATTACHMENT_TYPES = setOf(
    "image/jpeg",
    "image/png",
    "image/webp",
    "application/pdf",
    "text/plain",
    "text/markdown",
)

/**
 * Resolves the attachment MIME type from the content resolver, falling back to
 * the filename extension when the provider reports null or octet-stream.
 */
internal fun attachmentMediaType(resolvedType: String?, filename: String): String {
    val normalized = resolvedType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normalizedType = when (normalized) {
        "image/jpg" -> "image/jpeg"
        "text/x-markdown" -> "text/markdown"
        else -> normalized
    }
    if (normalizedType in ALLOWED_ATTACHMENT_TYPES) return normalizedType
    val lower = filename.lowercase(Locale.ROOT)
    return when {
        lower.endsWith(".pdf") -> "application/pdf"
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".md") || lower.endsWith(".markdown") -> "text/markdown"
        lower.endsWith(".txt") -> "text/plain"
        normalizedType.isNotEmpty() -> normalizedType
        else -> "image/jpeg"
    }
}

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
