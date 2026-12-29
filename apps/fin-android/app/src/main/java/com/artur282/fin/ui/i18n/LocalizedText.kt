package com.artur282.fin.ui.i18n

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import java.util.Locale

/**
 * Active interface language. FinRoot updates it from the server/local profile
 * preference (and onboarding updates it while the user is choosing a language).
 * Compose text reads the snapshot state, so switching language recomposes the
 * visible copy immediately.
 */
object UiLanguage {
    var current: String by mutableStateOf("en")
        private set

    fun set(raw: String) {
        current = if (raw.trim().lowercase(Locale.ROOT) == "es") "es" else "en"
    }
}

private fun normalizeKey(value: String): String =
    value.replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)

private fun preserveCase(source: String, translated: String): String {
    val trimmed = source.trim()
    val hasUppercaseLetter = trimmed.any { it.isLetter() && it.isUpperCase() }
    val hasLowercaseLetter = trimmed.any { it.isLetter() && it.isLowerCase() }
    return if (trimmed.length > 1 && hasUppercaseLetter && !hasLowercaseLetter) {
        translated.uppercase(Locale.ROOT)
    } else {
        translated
    }
}

private fun lookupExact(key: String, source: String): String? {
    val value = ES_DICTIONARY[key] ?: return null
    return preserveCase(source, value)
}

private val PATTERNS: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("^Showing (\\d+) loaded transactions?\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Mostrando ${m.groupValues[1]} ${if (m.groupValues[1] == "1") "transacción cargada" else "transacciones cargadas"}."
    },
    Regex("^Showing (\\d+) loaded transactions?$", RegexOption.IGNORE_CASE) to { m ->
        "Mostrando ${m.groupValues[1]} ${if (m.groupValues[1] == "1") "transacción cargada" else "transacciones cargadas"}"
    },
    Regex("^Step (\\d+) of (\\d+) · Personal ledger$", RegexOption.IGNORE_CASE) to { m ->
        "Paso ${m.groupValues[1]} de ${m.groupValues[2]} · Libro personal"
    },
    Regex("^(\\d+) months? left$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "mes restante" else "meses restantes"}"
    },
    Regex("^(\\d+) days? left$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "día restante" else "días restantes"}"
    },
    Regex("^(\\d+) accounts? ready$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "cuenta lista" else "cuentas listas"}"
    },
    Regex("^(\\d+) active accounts$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "cuenta activa" else "cuentas activas"}"
    },
    Regex("^(\\d+) providers?$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "proveedor" else "proveedores"}"
    },
    Regex("^(\\d+) transactions?$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "transacción" else "transacciones"}"
    },
    Regex("^(\\d+) anomalies?$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "anomalía" else "anomalías"}"
    },
    Regex("^(\\d+) months?$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "mes" else "meses"}"
    },
    Regex("^Attachments \\((\\d+)/(\\d+)\\)$", RegexOption.IGNORE_CASE) to { m ->
        "Adjuntos (${m.groupValues[1]}/${m.groupValues[2]})"
    },
    Regex("^Loading (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Cargando ${m.groupValues[1].lowercase(Locale.ROOT)}"
    },
    Regex("^Backup written:? (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Copia escrita: ${m.groupValues[1]}"
    },
    Regex("^Delete \"(.+)\"\\? This cannot be undone\\.$", RegexOption.IGNORE_CASE) to { m ->
        "¿Eliminar \"${m.groupValues[1]}\"? Esta acción no se puede deshacer."
    },
    Regex("^Delete \"(.+)\"\\? It has not reached the server, so it will be removed from this device\\.$", RegexOption.IGNORE_CASE) to { m ->
        "¿Eliminar \"${m.groupValues[1]}\"? No llegó al servidor, así que se quitará de este dispositivo."
    },
    Regex("^Delete \"(.+)\"\\? It stays in the outbox until the server confirms the delete\\.$", RegexOption.IGNORE_CASE) to { m ->
        "¿Eliminar \"${m.groupValues[1]}\"? Queda en la cola hasta que el servidor confirme la eliminación."
    },
    Regex("^Delete \"(.+)\"\\? This removes it from this device\\.$", RegexOption.IGNORE_CASE) to { m ->
        "¿Eliminar \"${m.groupValues[1]}\"? Esto lo quita de este dispositivo."
    },
    Regex("^(\\d+) of (\\d+) selected$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} de ${m.groupValues[2]} seleccionados"
    },
    Regex("^Selected: (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Seleccionado: ${m.groupValues[1]}"
    },
    Regex("^No account uses (.+)\\. Create one first\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Ninguna cuenta usa ${m.groupValues[1]}. Creá una primero."
    },
    Regex("^REF (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "REF. ${m.groupValues[1]}"
    },
    Regex("^The server rejected (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "El servidor rechazó ${m.groupValues[1]}"
    },
    Regex("^AI is already configured with (\\d+) providers?\\. Continue to keep them\\.$", RegexOption.IGNORE_CASE) to { m ->
        "La IA ya está configurada con ${m.groupValues[1]} ${if (m.groupValues[1] == "1") "proveedor" else "proveedores"}. Continuá para conservarla."
    },
    Regex("^Your ledger already has (\\d+) accounts?: (.+)\\. Continue to keep them\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Tu libro ya tiene ${m.groupValues[1]} ${if (m.groupValues[1] == "1") "cuenta" else "cuentas"}: ${m.groupValues[2]}. Continuá para conservarlas."
    },
    Regex("^Last 6 months in (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Últimos 6 meses en ${m.groupValues[1]}"
    },
    Regex("^Last 6 months \\((.+)\\)$", RegexOption.IGNORE_CASE) to { m ->
        "Últimos 6 meses (${m.groupValues[1]})"
    },
    Regex("^From (\\d+) transactions? in (.+)\\.$", RegexOption.IGNORE_CASE) to { m ->
        "De ${m.groupValues[1]} ${if (m.groupValues[1] == "1") "transacción" else "transacciones"} en ${m.groupValues[2]}."
    },
    Regex("^(\\d+) transactions? in other currencies (?:is|are) excluded from cashflow; this dashboard shows base-currency \\((.+)\\) totals only\\. Reports and budgets convert them with the FX rates from Settings\\.$", RegexOption.IGNORE_CASE) to { m ->
        "${m.groupValues[1]} ${if (m.groupValues[1] == "1") "transacción queda excluida" else "transacciones quedan excluidas"} del flujo de caja; este panel muestra solo totales en la moneda predeterminada (${m.groupValues[2]}). Reportes y presupuestos las convierten con los tipos de cambio de Ajustes."
    },
    Regex("^Converted transactions: (\\d+)$", RegexOption.IGNORE_CASE) to { m ->
        "Transacciones convertidas: ${m.groupValues[1]}"
    },
    Regex("^Excluded transactions: (\\d+)$", RegexOption.IGNORE_CASE) to { m ->
        "Transacciones excluidas: ${m.groupValues[1]}"
    },
    Regex("^Detected (\\d+) new, updated (\\d+), skipped (\\d+)\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Detectadas ${m.groupValues[1]} nuevas, actualizadas ${m.groupValues[2]}, omitidas ${m.groupValues[3]}."
    },
    Regex("^Save (.+)/month to reach it by (.+)\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Ahorrá ${m.groupValues[1]}/mes para alcanzarla el ${m.groupValues[2]}."
    },
    Regex("^Target date (.+) · (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Fecha objetivo ${m.groupValues[1]} · ${m.groupValues[2]}"
    },
    Regex("^Priority (\\d+) · Required (.+)/month · (\\d+) months? left$", RegexOption.IGNORE_CASE) to { m ->
        "Prioridad ${m.groupValues[1]} · Requerido ${m.groupValues[2]}/mes · ${m.groupValues[3]} ${if (m.groupValues[3] == "1") "mes restante" else "meses restantes"}"
    },
    Regex("^Buffer over target: (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Margen sobre el objetivo: ${m.groupValues[1]}"
    },
    Regex("^Linked to (.+)$", RegexOption.IGNORE_CASE) to { m ->
        "Vinculada a ${m.groupValues[1]}"
    },
    Regex("^Reports and budgets convert transactions in other currencies to ([A-Z0-9]+) using these rates\\.$", RegexOption.IGNORE_CASE) to { m ->
        "Los reportes y presupuestos convierten las transacciones en otras monedas a ${m.groupValues[1]} usando estos tipos de cambio."
    },
    Regex("^Delete 1 (.+) = (.+) (.+) on (.+)\\? The rate stops applying to local reports and budgets immediately\\.$", RegexOption.IGNORE_CASE) to { m ->
        "¿Eliminar 1 ${m.groupValues[1]} = ${m.groupValues[2]} ${m.groupValues[3]} del ${m.groupValues[4]}? El tipo de cambio deja de aplicarse a reportes y presupuestos locales de inmediato."
    },
    Regex("^Showing first (\\d+) of (\\d+) rows$", RegexOption.IGNORE_CASE) to { m ->
        "Mostrando ${m.groupValues[1]} de ${m.groupValues[2]} filas"
    },
    Regex("^Monthly overview · (\\d{4}-\\d{2}) · ([A-Z0-9]{3,10})$", RegexOption.IGNORE_CASE) to { m ->
        "Resumen mensual · ${m.groupValues[1]} · ${m.groupValues[2]}"
    },
    Regex("^Monthly report · (\\d{4}-\\d{2}) · ([A-Z0-9]{3,10})$", RegexOption.IGNORE_CASE) to { m ->
        "Reporte mensual · ${m.groupValues[1]} · ${m.groupValues[2]}"
    },
    Regex("^(\\d+) transactions? in other currencies excluded$", RegexOption.IGNORE_CASE) to { m ->
        val count = m.groupValues[1]
        "$count ${if (count == "1") "transacción en otra moneda excluida" else "transacciones en otras monedas excluidas"}"
    },
    Regex("^Only ([A-Z0-9]+) transactions are included; (\\d+) transactions in other currencies are excluded because v1 has no FX conversion\\.$", RegexOption.IGNORE_CASE) to { m ->
        val count = m.groupValues[2]
        "Solo se incluyen transacciones en ${m.groupValues[1]}; $count ${if (count == "1") "transacción en otra moneda queda excluida" else "transacciones en otras monedas quedan excluidas"} porque la v1 no tiene conversión de monedas."
    },
    Regex("^Only ([A-Z0-9]+) transactions are included; (\\d+) transactions? in other currencies (?:is|are) excluded because no FX rate applies\\.$", RegexOption.IGNORE_CASE) to { m ->
        val count = m.groupValues[2]
        "Solo se incluyen transacciones en ${m.groupValues[1]}; $count ${if (count == "1") "transacción en otra moneda queda excluida" else "transacciones en otras monedas quedan excluidas"} porque no hay tipo de cambio aplicable."
    },
    Regex("^Converted (\\d+) transactions? to ([A-Z0-9]+) using FX rates; (\\d+) transactions? in other currencies (?:is|are) excluded because no FX rate applies\\.$", RegexOption.IGNORE_CASE) to { m ->
        val converted = m.groupValues[1]
        val excluded = m.groupValues[3]
        "Se convirtieron $converted ${if (converted == "1") "transacción" else "transacciones"} a ${m.groupValues[2]} con tipos de cambio; $excluded ${if (excluded == "1") "transacción en otra moneda queda excluida" else "transacciones en otras monedas quedan excluidas"} porque no hay tipo de cambio aplicable."
    },
)

private fun translateCore(core: String): String {
    val key = normalizeKey(core)
    lookupExact(key, core)?.let { return it }
    val punctuation = Regex("([.:!?…]+)$").find(core)
    if (punctuation != null) {
        val suffix = punctuation.groupValues[1]
        val base = core.dropLast(suffix.length)
        lookupExact(normalizeKey(base), base)?.let { return it + suffix }
    }
    for ((regex, replace) in PATTERNS) {
        val match = regex.matchEntire(core)
        if (match != null) return preserveCase(core, replace(match))
    }
    val labelValue = Regex("^([A-Za-z][A-Za-z ]{1,30}):\\s+(.+)$").matchEntire(core)
    if (labelValue != null) {
        val labelSource = labelValue.groupValues[1]
        val label = lookupExact(normalizeKey(labelSource), labelSource)
        if (label != null) return "$label: ${labelValue.groupValues[2]}"
    }
    return core
}

/** Translates a UI string to Spanish; English and unknown strings stay intact. */
fun translateUiText(text: String, language: String = UiLanguage.current): String {
    if (language != "es" || text.isBlank()) return text
    val match = Regex("^(\\s*)([\\s\\S]*?)(\\s*)$").matchEntire(text) ?: return text
    val leading = match.groupValues[1]
    val core = match.groupValues[2]
    val trailing = match.groupValues[3]
    val translated = translateCore(core)
    if (translated == core) return text
    return leading + translated + trailing
}

/**
 * Drop-in replacement for material3 Text used by the app UI. Every visible
 * label, title, button, hint, placeholder and error rendered through Text is
 * translated based on [UiLanguage.current] while English stays the identity.
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    style: TextStyle = LocalTextStyle.current,
) {
    MaterialText(
        text = translateUiText(text),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontStyle = fontStyle,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        letterSpacing = letterSpacing,
        textDecoration = textDecoration,
        textAlign = textAlign,
        lineHeight = lineHeight,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        minLines = minLines,
        onTextLayout = onTextLayout,
        style = style,
    )
}
