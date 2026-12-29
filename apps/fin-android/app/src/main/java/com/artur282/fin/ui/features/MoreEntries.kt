package com.artur282.fin.ui.features

import java.util.Locale

/** Special More entry id that routes to the Settings detail screen. */
const val MORE_SETTINGS_ID = "settings"

/** A single destination in the More hub. [monogram] is a short square badge label. */
data class MoreEntry(
    val id: String,
    val title: String,
    val detail: String,
    val monogram: String,
)

/** A titled group of More destinations. */
data class MoreSection(
    val title: String,
    val entries: List<MoreEntry>,
)

internal val moreSections: List<MoreSection> = listOf(
    MoreSection(
        title = "Planning",
        entries = listOf(
            MoreEntry(
                id = FeatureIds.BUDGETS,
                title = "Budgets",
                detail = "Limits, status and monthly suggestions",
                monogram = "BU",
            ),
            MoreEntry(
                id = FeatureIds.GOALS,
                title = "Goals · Savings plans",
                detail = "Targets linked to an account balance",
                monogram = "GO",
            ),
            MoreEntry(
                id = FeatureIds.SUBSCRIPTIONS,
                title = "Subscriptions",
                detail = "Detected charges, confirm or ignore",
                monogram = "SU",
            ),
            MoreEntry(
                id = FeatureIds.FORECAST,
                title = "Forecast",
                detail = "Expected income and expenses",
                monogram = "FO",
            ),
            MoreEntry(
                id = FeatureIds.PLAN,
                title = "Plan",
                detail = "Allocation, projection, plan vs real, runway, reminders and investments",
                monogram = "PL",
            ),
        ),
    ),
    MoreSection(
        title = "AI",
        entries = listOf(
            MoreEntry(
                id = FeatureIds.AI_PROVIDERS,
                title = "AI providers",
                detail = "Keys, models and connection tests",
                monogram = "PR",
            ),
            MoreEntry(
                id = FeatureIds.RECEIPTS,
                title = "Receipts · OCR",
                detail = "Turn a receipt photo into a transaction",
                monogram = "RE",
            ),
        ),
    ),
    MoreSection(
        title = "Data",
        entries = listOf(
            MoreEntry(
                id = FeatureIds.IMPORTS,
                title = "Imports",
                detail = "CSV mapping, preview and commit",
                monogram = "IM",
            ),
            MoreEntry(
                id = FeatureIds.FRAMEWORK,
                title = "Framework",
                detail = "Parse a financial framework .md and apply it to the ledger",
                monogram = "FW",
            ),
            MoreEntry(
                id = FeatureIds.CATEGORIES,
                title = "Categories",
                detail = "Create, rename, bucket or delete categories",
                monogram = "CA",
            ),
        ),
    ),
    MoreSection(
        title = "App",
        entries = listOf(
            MoreEntry(
                id = MORE_SETTINGS_ID,
                title = "Settings",
                detail = "Profile, language, backup, sync, updates and server",
                monogram = "SE",
            ),
        ),
    ),
)

/**
 * Filters the More hub by entry title or detail, case-insensitively. Sections
 * without matches are dropped; a blank query returns every section unchanged.
 */
internal fun filterMoreSections(query: String): List<MoreSection> {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return moreSections
    return moreSections.mapNotNull { section ->
        val matches = section.entries.filter { entry ->
            entry.title.lowercase(Locale.ROOT).contains(needle) ||
                entry.detail.lowercase(Locale.ROOT).contains(needle)
        }
        if (matches.isEmpty()) null else section.copy(entries = matches)
    }
}
