package com.artur282.fin.ui.features

import com.artur282.fin.ui.i18n.translateUiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUiTest {
    @Test
    fun canSendRequiresNonBlankQuestionAndNotAsking() {
        assertFalse(canSend("", false))
        assertFalse(canSend("   \n\t", false))
        assertTrue(canSend("How much did I spend?", false))
        assertFalse(canSend("How much did I spend?", true))
        assertFalse(canSend("", true))
    }

    @Test
    fun canSubmitAllowsAttachmentOnlyTurns() {
        assertTrue(canSubmit("", false, hasAttachments = true))
        assertTrue(canSubmit("Question", false, hasAttachments = false))
        assertFalse(canSubmit("", false, hasAttachments = false))
        assertFalse(canSubmit("   ", false, hasAttachments = false))
        assertFalse(canSubmit("Question", true, hasAttachments = true))
        assertFalse(canSubmit("", true, hasAttachments = true))
    }

    @Test
    fun askSuggestionsAreUniqueNonBlankAndTrimmed() {
        assertEquals(3, askSuggestions.size)
        assertTrue(askSuggestions.all { it.isNotBlank() })
        assertTrue(askSuggestions.all { it == it.trim() })
        assertEquals(askSuggestions.size, askSuggestions.toSet().size)
    }

    @Test
    fun attachmentMediaTypeResolvesImagesPdfAndTextByTypeAndExtension() {
        assertEquals("image/png", attachmentMediaType("image/png", "receipt.png"))
        assertEquals("image/jpeg", attachmentMediaType("image/jpg", "photo.JPG"))
        assertEquals("application/pdf", attachmentMediaType(null, "statement.PDF"))
        assertEquals("text/plain", attachmentMediaType("text/plain; charset=utf-8", "notes.txt"))
        assertEquals("text/markdown", attachmentMediaType("text/x-markdown", "plan.md"))
        assertEquals("text/markdown", attachmentMediaType("application/octet-stream", "plan.md"))
        assertEquals("text/plain", attachmentMediaType("application/octet-stream", "notes.txt"))
        assertEquals("image/webp", attachmentMediaType(null, "receipt.webp"))
        assertEquals("image/gif", attachmentMediaType("image/gif", "anim.gif"))
    }

    @Test
    fun chatCopyHasSpanishTranslations() {
        assertEquals("¿Por dónde empezamos?", translateUiText("Where should we start?", "es"))
        assertEquals("Fin IA", translateUiText("Fin AI", "es"))
        assertEquals("Nuevo chat", translateUiText("New chat", "es"))
        assertEquals("Adjuntar archivo", translateUiText("Attach file", "es"))
        assertEquals("Texto / Markdown", translateUiText("Text / Markdown", "es"))
        assertEquals("Pensando", translateUiText("Thinking", "es"))
        assertEquals(
            "Fin IA puede equivocarse. Revisá la información importante antes de confirmar borradores.",
            translateUiText(
                "Fin AI can make mistakes. Check important info before confirming drafts.",
                "es",
            ),
        )
        assertEquals(
            "Adjuntá una imagen (PNG, JPEG, WebP), un PDF, texto o Markdown.",
            translateUiText("Attach an image (PNG, JPEG, WebP), a PDF, text or Markdown file.", "es"),
        )
        assertEquals("Tomar foto", translateUiText("Take photo", "es"))
        assertEquals("Borrador de cuenta", translateUiText("Account draft", "es"))
        assertEquals("Borrador de categoría", translateUiText("Category draft", "es"))
        assertEquals("Categoría creada.", translateUiText("Category created.", "es"))
        assertEquals(
            "No hay cámara disponible en este dispositivo",
            translateUiText("No camera available on this device", "es"),
        )
    }

    @Test
    fun cameraPhotoFilenameUsesTimestampAndJpegBytesPassThroughWhenSmall() {
        val filename = cameraPhotoFilename(1_798_000_000_000L)
        assertTrue(filename.startsWith("photo-"))
        assertTrue(filename.endsWith(".jpg"))
        assertTrue(Regex("photo-\\d{8}-\\d{6}\\.jpg").matches(filename))

        val small = ByteArray(4) { 1 }
        assertEquals(small, cameraJpegBytes(small))
        assertTrue(MAX_ASK_ATTACHMENT_BYTES == 5 * 1024 * 1024)
    }

    @Test
    fun imageAttachmentsAreDetectedForThumbnails() {
        assertTrue(isImageAttachment("image/jpeg"))
        assertTrue(isImageAttachment("IMAGE/PNG"))
        assertTrue(isImageAttachment(" image/webp "))
        assertFalse(isImageAttachment("application/pdf"))
        assertFalse(isImageAttachment("text/markdown"))
        assertFalse(isImageAttachment(""))
    }
}
