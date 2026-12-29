package com.artur282.fin.ui.features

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
}
