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
    fun translatesSubtitlesNotesAndScreenCopy() {
        assertEquals("Resumen mensual · 2026-12 · EUR", translateUiText("Monthly overview · 2026-12 · EUR", "es"))
        assertEquals("RESUMEN MENSUAL · 2026-12 · EUR", translateUiText("MONTHLY OVERVIEW · 2026-12 · EUR", "es"))
        assertEquals("Reporte mensual · 2026-12 · USD", translateUiText("Monthly report · 2026-12 · USD", "es"))
        assertEquals("NUEVA TRANSFERENCIA", translateUiText("NEW TRANSFER", "es"))
        assertEquals("Configuración", translateUiText("Setup", "es"))
        assertEquals("CONFIGURACIÓN", translateUiText("SETUP", "es"))
        assertEquals("Ocultar", translateUiText("Dismiss", "es"))
        assertEquals("Cambiar", translateUiText("Change", "es"))
        assertEquals(
            "Perfil, idioma, respaldo, sincronización, actualizaciones y servidor",
            translateUiText("Profile, language, backup, sync, updates and server", "es"),
        )
        assertEquals(
            "Se cifra en este dispositivo y no se vuelve a mostrar",
            translateUiText("Encrypted on this device and never shown again", "es"),
        )
        assertEquals(
            "Crea un perfil local con una cuenta Efectivo y categorías iniciales. Sin cuenta, sin contraseña, sin red.",
            translateUiText(
                "Creates a local profile with a Cash account and starter categories. No account, no password, no network.",
                "es",
            ),
        )
        assertEquals(
            "Las filas en otras monedas se convierten a esta usando el último tipo de cambio en o antes de la fecha de cada transacción. Dejalo vacío para la moneda predeterminada.",
            translateUiText(
                "Foreign rows convert to this currency using the latest FX rate on or before each transaction date. Leave it empty for the base currency.",
                "es",
            ),
        )
        assertEquals(
            "Solo se incluyen transacciones en EUR; 0 transacciones en otras monedas quedan excluidas porque la v1 no tiene conversión de monedas.",
            translateUiText(
                "Only EUR transactions are included; 0 transactions in other currencies are excluded because v1 has no FX conversion.",
                "es",
            ),
        )
        assertEquals(
            "Solo se incluyen transacciones en EUR; 1 transacción en otra moneda queda excluida porque no hay tipo de cambio aplicable.",
            translateUiText(
                "Only EUR transactions are included; 1 transactions in other currencies is excluded because no FX rate applies.",
                "es",
            ),
        )
        assertEquals(
            "Se convirtieron 2 transacciones a USD con tipos de cambio; 1 transacción en otra moneda queda excluida porque no hay tipo de cambio aplicable.",
            translateUiText(
                "Converted 2 transactions to USD using FX rates; 1 transactions in other currencies is excluded because no FX rate applies.",
                "es",
            ),
        )
        assertEquals(
            "3 transacciones en otras monedas excluidas",
            translateUiText("3 transactions in other currencies excluded", "es"),
        )
    }

    @Test
    fun englishKeepsSubtitlesNotesAndNewCopyUntouched() {
        assertEquals("Monthly overview · 2026-12 · EUR", translateUiText("Monthly overview · 2026-12 · EUR", "en"))
        assertEquals("New transfer", translateUiText("New transfer", "en"))
        assertEquals(
            "Only EUR transactions are included; 0 transactions in other currencies are excluded because v1 has no FX conversion.",
            translateUiText(
                "Only EUR transactions are included; 0 transactions in other currencies are excluded because v1 has no FX conversion.",
                "en",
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
