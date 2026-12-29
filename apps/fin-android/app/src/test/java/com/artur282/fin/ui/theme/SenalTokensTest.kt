package com.artur282.fin.ui.theme

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SenalTokensTest {

    private val palette: Map<String, Color> = mapOf(
        "paper" to Paper,
        "ink" to Ink,
        "muted" to Muted,
        "gray" to Gray,
        "lightGray" to LightGray,
        "signal" to Signal,
        "signalDark" to SignalDark,
        "signalOnDark" to SignalOnDark,
        "positive" to Positive,
        "positiveSoft" to PositiveSoft,
        "warning" to Warning,
        "warningInk" to WarningInk,
        "warningSoft" to WarningSoft,
    )

    @Test
    fun colorPaletteMatchesDesignTokens() {
        val tokensFile = findTokensFile()
        val root = Json.parseToJsonElement(tokensFile.readText()).jsonObject
        val colors = root["colors"]?.jsonObject
            ?: error("${tokensFile.path} has no colors object")

        assertEquals(
            "Color tokens in design/senal/tokens.json must match the mapped palette in Color.kt",
            palette.keys.sorted(),
            colors.keys.sorted(),
        )

        colors.forEach { (key, element) ->
            val hex = element.jsonPrimitive.content
            val expected = parseHexColor(hex, key)
            assertEquals(
                "Color token '$key' ($hex) in design/senal/tokens.json does not match Color.kt",
                expected,
                palette.getValue(key),
            )
        }
    }

    private fun findTokensFile(): File {
        val workingDirectory = System.getProperty("user.dir") ?: "."
        var directory: File? = File(workingDirectory).absoluteFile
        while (directory != null) {
            val candidate = File(directory, "design/senal/tokens.json")
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        error("Could not locate design/senal/tokens.json from $workingDirectory")
    }

    private fun parseHexColor(hex: String, key: String): Color {
        val digits = hex.removePrefix("#")
        require(
            digits.length == 6 && digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' },
        ) {
            "Color token '$key' has an invalid hex value '$hex'"
        }
        return Color(0xFF000000L or digits.toLong(16))
    }
}
