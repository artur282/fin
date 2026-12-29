package com.artur282.fin.ui.features

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val MAX_ASK_ATTACHMENT_BYTES = 5 * 1024 * 1024

private val CAMERA_FILENAME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())

/** Timestamped JPEG filename for camera captures in the Ask chat. */
internal fun cameraPhotoFilename(timestampMillis: Long): String =
    "photo-${CAMERA_FILENAME_FORMAT.format(Instant.ofEpochMilli(timestampMillis))}.jpg"

/** True for attachments that can be previewed as an image thumbnail. */
internal fun isImageAttachment(mediaType: String): Boolean =
    mediaType.trim().lowercase(Locale.ROOT).startsWith("image/")

/**
 * Downscales/recompresses a camera JPEG until it fits the upload limit.
 * Returns the original bytes when it already fits; never grows the image.
 */
internal fun cameraJpegBytes(raw: ByteArray): ByteArray {
    if (raw.isEmpty() || raw.size <= MAX_ASK_ATTACHMENT_BYTES) return raw
    val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
    var scale = 1.0
    var quality = 85
    var output = raw
    repeat(8) {
        val width = maxOf(1, (bitmap.width * scale).toInt())
        val height = maxOf(1, (bitmap.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val stream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        if (scaled !== bitmap) scaled.recycle()
        output = stream.toByteArray()
        if (output.size in 1..MAX_ASK_ATTACHMENT_BYTES) {
            bitmap.recycle()
            return output
        }
        scale *= 0.75
        quality = maxOf(45, quality - 10)
    }
    bitmap.recycle()
    return output
}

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
