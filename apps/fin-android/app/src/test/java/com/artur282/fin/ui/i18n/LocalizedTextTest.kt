package com.artur282.fin.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalizedTextTest {

    @Test
    fun englishAndUnknownTextStayUntouched() {
        assertEquals("Settings", translateUiText("Settings", "en"))
        assertEquals("A phrase without a translation", translateUiText("A phrase without a translation", "es"))
    }

    @Test
    fun translatesCommonUiStringsCaseInsensitively() {
        assertEquals("Ajustes", translateUiText("Settings", "es"))
        assertEquals("INICIAR SESIÓN", translateUiText("SIGN IN", "es"))
        assertEquals("Cuenta: Cartera", translateUiText("Account: Cartera", "es"))
        assertEquals("Ajustes:", translateUiText("Settings:", "es"))
        assertEquals("  Panel  ", translateUiText("  Dashboard  ", "es"))
    }

    @Test
    fun translatesDynamicCountsAndPatterns() {
        assertEquals("Mostrando 1 transacción cargada.", translateUiText("Showing 1 loaded transaction.", "es"))
        assertEquals("Mostrando 8 transacciones cargadas.", translateUiText("Showing 8 loaded transactions.", "es"))
        assertEquals("3 meses restantes", translateUiText("3 months left", "es"))
        assertEquals("1 mes restante", translateUiText("1 month left", "es"))
        assertEquals("Adjuntos (2/4)", translateUiText("Attachments (2/4)", "es"))
        assertEquals("Paso 2 de 5 · Libro personal", translateUiText("Step 2 of 5 · Personal ledger", "es"))
        assertEquals("¿Eliminar \"Café\"? Esta acción no se puede deshacer.", translateUiText("Delete \"Café\"? This cannot be undone.", "es"))
        assertEquals(
            "Los reportes y presupuestos convierten las transacciones en otras monedas a EUR usando estos tipos de cambio.",
            translateUiText("Reports and budgets convert transactions in other currencies to EUR using these rates.", "es"),
        )
        assertEquals(
            "Los reportes y presupuestos convierten las transacciones en otras monedas usando estos tipos de cambio.",
            translateUiText("Reports and budgets convert transactions in other currencies using these rates.", "es"),
        )
        assertEquals("Hasta 6 decimales.", translateUiText("Up to 6 decimal places.", "es"))
        assertEquals(
            "¿Eliminar 1 EUR = 0.9 USD del 2026-12-01? El tipo de cambio deja de aplicarse a reportes y presupuestos locales de inmediato.",
            translateUiText(
                "Delete 1 EUR = 0.9 USD on 2026-12-01? The rate stops applying to local reports and budgets immediately.",
                "es",
            ),
        )
    }

    @Test
    fun uiLanguageNormalizesUnsupportedValuesToEnglish() {
        UiLanguage.set("es")
        assertEquals("es", UiLanguage.current)
        UiLanguage.set("fr")
        assertEquals("en", UiLanguage.current)
        UiLanguage.set("en")
    }
}
