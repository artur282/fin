package com.artur282.fin.ui

import com.artur282.fin.ui.i18n.UiLanguage

/** Bottom navigation destinations. AI chat is the first and default tab. */
enum class FinTab(val label: String) {
    AI("AI"),
    HOME("Home"),
    MOVES("Moves"),
    REPORTS("Reports"),
    MORE("More"),
}

/**
 * Label shown in the bottom bar and rail. The Spanish "Movimientos" does not
 * fit five tabs at the capped label size, so navigation uses the banking
 * shorthand "Movs" while the page keeps its full title.
 */
fun barLabel(tab: FinTab, language: String = UiLanguage.current): String =
    if (language == "es" && tab == FinTab.MOVES) "Movs" else tab.label
