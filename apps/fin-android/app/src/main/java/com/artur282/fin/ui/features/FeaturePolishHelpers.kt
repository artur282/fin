package com.artur282.fin.ui.features

import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.domain.Money
import java.util.Locale

/** Presentation status for a single preview row of an import. */
enum class ImportPreviewRowStatus { Ok, Duplicate, Error }

/** Text fields shown for one import preview row, already formatted for a stacked layout. */
data class ImportPreviewRowSummary(
    val title: String,
    val detail: String,
    val status: ImportPreviewRowStatus,
    val statusLabel: String,
)

/**
 * Builds the readable labels for one import preview row. The screen shows
 * these as stacked lines so wide rows never need a horizontally scrolling
 * table on narrow phones.
 */
fun importPreviewRowSummary(row: ImportRowDto, fallbackCurrency: String): ImportPreviewRowSummary {
    val counterparty = row.counterparty?.trim().orEmpty()
    val description = row.description?.trim().orEmpty()
    val title = counterparty.ifEmpty { description }.ifEmpty { "Row ${row.rowIndex}" }
    val currency = row.currency?.trim().orEmpty().ifEmpty { fallbackCurrency.trim() }
    val parts = mutableListOf<String>()
    row.date?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
    val amountMinor = row.amountMinor
    if (amountMinor != null && currency.isNotEmpty()) {
        parts.add(Money.format(amountMinor, currency))
    }
    row.error?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
    val detail = parts.joinToString(" · ")
    val status = when {
        !row.error.isNullOrBlank() -> ImportPreviewRowStatus.Error
        row.duplicate -> ImportPreviewRowStatus.Duplicate
        else -> ImportPreviewRowStatus.Ok
    }
    val statusLabel = when (status) {
        ImportPreviewRowStatus.Error -> "Error"
        ImportPreviewRowStatus.Duplicate -> "Duplicate"
        ImportPreviewRowStatus.Ok -> "OK"
    }
    return ImportPreviewRowSummary(
        title = title,
        detail = detail,
        status = status,
        statusLabel = statusLabel,
    )
}

fun providerStatusLabel(enabled: Boolean): String = if (enabled) "Enabled" else "Disabled"

fun providerTestFailed(result: String): Boolean = result.startsWith("Failed")

fun frameworkToggleLabel(label: String, enabled: Boolean): String =
    label + ": " + if (enabled) "ON" else "OFF"

fun formatRunwayMonthsCovered(months: Double?): String =
    months?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
