package com.artur282.fin.data.local

import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.data.api.FrameworkDraftDto
import com.artur282.fin.data.api.TransactionDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.TransactionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull
import java.math.BigInteger
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

// --- shared value helpers --------------------------------------------------

private val CURRENCY_PATTERN = Regex("^[A-Z0-9]{3,10}$")
private val DATE_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}$")
private val INTEGER_PATTERN = Regex("^-?\\d+$")

internal fun normalizeAiCurrency(raw: String): String = raw.trim().uppercase(Locale.ROOT)

internal fun isValidAiCurrency(code: String): Boolean = CURRENCY_PATTERN.matches(code)

internal fun validIsoDate(value: String?): String? {
    if (value == null || !DATE_PATTERN.matches(value)) return null
    return try {
        if (LocalDate.parse(value).toString() == value) value else null
    } catch (_: Exception) {
        null
    }
}

/** Mirrors apps/fin-api/src/fin_api/services/amount_format.py. */
internal fun formatMinor(amountMinor: Long, currency: String): String {
    val code = normalizeAiCurrency(currency)
    val digits = minorUnitDigits(code)
    val sign = if (amountMinor < 0) "-" else ""
    val magnitude = BigInteger.valueOf(amountMinor).abs()
    val scale = BigInteger.TEN.pow(digits)
    val whole = magnitude.divide(scale)
    val fraction = magnitude.remainder(scale)
    val grouped = groupDigits(whole.toString())
    return if (digits == 0) {
        "$sign$grouped $code"
    } else {
        "$sign$grouped.${fraction.toString().padStart(digits, '0')} $code"
    }
}

private fun minorUnitDigits(currency: String): Int = when (currency) {
    in ZERO_DECIMAL_CURRENCIES -> 0
    in THREE_DECIMAL_CURRENCIES -> 3
    else -> 2
}

private fun groupDigits(digits: String): String {
    val out = StringBuilder(digits.length + digits.length / 3)
    for (index in digits.indices) {
        if (index > 0 && (digits.length - index) % 3 == 0) out.append(',')
        out.append(digits[index])
    }
    return out.toString()
}

private val ZERO_DECIMAL_CURRENCIES = setOf(
    "BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF",
    "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF",
)

private val THREE_DECIMAL_CURRENCIES = setOf(
    "BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND",
)

/** Mirrors formatRateMicros in apps/fin-web/src/lib/fx.ts. */
internal fun formatRateMicros(rateMicros: Long): String {
    if (rateMicros <= 0L) return "0"
    val whole = rateMicros / 1_000_000L
    val fraction = (rateMicros % 1_000_000L).toString().padStart(6, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
}

// --- JSON helpers ----------------------------------------------------------

private fun JsonElement?.stringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.string(key: String): String? = this[key].stringOrNull()

private fun optionalText(element: JsonElement?, maxLength: Int): String? {
    val text = element.stringOrNull()?.trim() ?: return null
    if (text.isEmpty()) return null
    return text.take(maxLength)
}

private fun stringArray(element: JsonElement?): List<String> {
    val array = element as? JsonArray ?: return emptyList()
    return array.mapNotNull { item ->
        (item as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/**
 * Parses a JSON object from model output: tries the whole text first and, only
 * when that is not valid JSON, slices the first `{` to the last `}`.
 */
internal fun parseJsonObjectLoose(text: String): JsonObject? {
    try {
        val parsed = Json.parseToJsonElement(text)
        return parsed as? JsonObject
    } catch (_: Exception) {
        // Fall through to the fenced/prose slice below.
    }
    val start = text.indexOf('{')
    val end = text.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return try {
        Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject
    } catch (_: Exception) {
        null
    }
}

private fun parseJsonObjectStrict(text: String): JsonObject? = try {
    Json.parseToJsonElement(text) as? JsonObject
} catch (_: Exception) {
    null
}

// --- Ask answer ------------------------------------------------------------

internal data class RawAskStep(
    val answer: String,
    val insufficientData: Boolean,
    val transactionIds: List<String>,
    val aggregateIds: List<String>,
    val proposedActions: List<JsonObject>,
)

internal fun parseAskStep(text: String, finishReason: String?): RawAskStep {
    val parsed = parseJsonObjectLoose(text)
    if (parsed == null) {
        throw IllegalArgumentException(invalidAnswerMessage(finishReason))
    }
    val answer = parsed.string("answer") ?: ""
    val citations = parsed["citations"] as? JsonObject
    val proposed = (parsed["proposed_actions"] as? JsonArray)
        ?.mapNotNull { it as? JsonObject }
        ?: emptyList()
    if (answer.trim().isEmpty() && proposed.isEmpty()) {
        throw IllegalArgumentException(invalidAnswerMessage(finishReason))
    }
    return RawAskStep(
        answer = answer,
        insufficientData = (parsed["insufficient_data"] as? JsonPrimitive)?.booleanOrNull == true,
        transactionIds = stringArray(citations?.get("transaction_ids")),
        aggregateIds = stringArray(citations?.get("aggregate_ids")),
        proposedActions = proposed,
    )
}

private fun invalidAnswerMessage(finishReason: String?): String =
    if (finishReason == "length") {
        "The AI provider ran out of output tokens before answering."
    } else {
        "The AI provider returned an invalid answer."
    }

// --- proposed actions ------------------------------------------------------

private val PROPOSED_ACTION_KINDS = setOf(
    "create_transaction",
    "create_planned_event",
    "create_subscription",
    "create_goal",
    "create_budget",
    "create_account",
    "create_category",
)
private val SUBSCRIPTION_CADENCES = setOf("weekly", "monthly", "quarterly", "yearly")
private val PLANNED_EVENT_RECURRENCES = setOf("none", "weekly", "monthly", "quarterly", "yearly")
private val BUDGET_PERIODS = setOf("week", "month", "quarter", "year")
private val ACCOUNT_TYPES = setOf("checking", "savings", "cash", "credit_card", "loan", "other")
private val CATEGORY_BUCKETS = setOf("needs", "wants", "savings")

private fun positiveAmount(element: JsonElement?): Long? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    primitive.longOrNull?.let { return if (it > 0L) it else null }
    val number = primitive.content.toDoubleOrNull() ?: return null
    if (!number.isFinite() || number <= 0.0 || number != Math.rint(number)) return null
    if (number > Long.MAX_VALUE.toDouble()) return null
    val value = number.toLong()
    return if (value > 0L) value else null
}

private fun nonNegativeAmount(element: JsonElement?): Long? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    primitive.longOrNull?.let { return if (it >= 0L) it else null }
    val number = primitive.content.toDoubleOrNull() ?: return null
    if (!number.isFinite() || number < 0.0 || number != Math.rint(number)) return null
    if (number > Long.MAX_VALUE.toDouble()) return null
    return number.toLong().takeIf { it >= 0L }
}

internal fun finalizeProposedActions(
    rawActions: List<JsonObject>,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    allTransactions: List<TransactionEntity>,
): List<AIProposedActionDto> {
    val activeAccounts = accounts.filter { it.archivedAt == null }
    val categoryById = categories.associateBy { it.id }
    val finalized = mutableListOf<AIProposedActionDto>()
    for (raw in rawActions) {
        if (finalized.size >= MAX_PROPOSED_ACTIONS) break
        val kind = raw.string("kind") ?: continue
        if (kind !in PROPOSED_ACTION_KINDS) continue
        val direction = raw.string("direction") ?: continue
        if (direction != "income" && direction != "expense") continue
        val amount = if (kind == "create_account" || kind == "create_category") {
            nonNegativeAmount(raw["amount_minor"]) ?: continue
        } else {
            positiveAmount(raw["amount_minor"]) ?: continue
        }
        val currencyRaw = raw.string("currency") ?: continue
        val currency = normalizeAiCurrency(currencyRaw)
        if (!isValidAiCurrency(currency)) continue
        val signedMinor = if (direction == "income") amount else -amount
        when (kind) {
            "create_account" -> {
                val name = (
                    optionalText(raw["name"], 120)
                        ?: optionalText(raw["counterparty"], 160)
                        ?: ""
                    ).trim()
                if (name.isEmpty()) continue
                val accountType = optionalText(raw["account_type"], 20)
                    ?.lowercase(Locale.ROOT)
                    ?.takeIf { it in ACCOUNT_TYPES }
                    ?: "other"
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = direction,
                    amountMinor = signedMinor,
                    amountFormatted = formatMinor(signedMinor, currency),
                    currency = currency,
                    accountType = accountType,
                    name = name,
                    description = optionalText(raw["description"], 2000),
                    notes = optionalText(raw["notes"], 2000),
                )
            }
            "create_category" -> {
                val name = (optionalText(raw["name"], 120) ?: "").trim().take(80).trim()
                if (name.isEmpty()) continue
                val bucket = optionalText(raw["bucket"], 20)
                    ?.lowercase(Locale.ROOT)
                    ?.takeIf { it in CATEGORY_BUCKETS }
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = if (direction == "income") "income" else "expense",
                    amountMinor = 0L,
                    amountFormatted = formatMinor(0L, currency),
                    currency = currency,
                    bucket = bucket,
                    name = name,
                    description = optionalText(raw["description"], 2000),
                    notes = optionalText(raw["notes"], 2000),
                )
            }
            "create_subscription" -> {
                val name = (
                    optionalText(raw["name"], 120)
                        ?: optionalText(raw["counterparty"], 160)
                        ?: ""
                    ).trim()
                val date = validIsoDate(raw.string("date")) ?: continue
                if (name.isEmpty()) continue
                val cadence = raw.string("recurrence")
                    ?.takeIf { it in SUBSCRIPTION_CADENCES }
                    ?: "monthly"
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = direction,
                    amountMinor = signedMinor,
                    amountFormatted = formatMinor(signedMinor, currency),
                    currency = currency,
                    accountId = null,
                    accountName = null,
                    date = date,
                    counterparty = optionalText(raw["counterparty"], 160),
                    description = optionalText(raw["description"], 2000),
                    categoryId = null,
                    categoryName = null,
                    name = name,
                    recurrence = cadence,
                    notes = optionalText(raw["notes"], 2000),
                    duplicateTransactions = emptyList(),
                )
            }
            "create_goal" -> {
                val name = (
                    optionalText(raw["name"], 120)
                        ?: optionalText(raw["counterparty"], 120)
                        ?: ""
                    ).trim()
                val date = validIsoDate(raw.string("date")) ?: continue
                if (name.isEmpty()) continue
                val account = raw.string("account_id")?.let { accountId ->
                    activeAccounts.firstOrNull {
                        it.id == accountId && normalizeAiCurrency(it.currency) == currency
                    }
                }
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = direction,
                    amountMinor = amount,
                    amountFormatted = formatMinor(amount, currency),
                    currency = currency,
                    accountId = account?.id,
                    accountName = account?.name,
                    date = date,
                    counterparty = null,
                    description = optionalText(raw["description"], 2000),
                    categoryId = null,
                    categoryName = null,
                    name = name,
                    recurrence = "none",
                    notes = optionalText(raw["notes"], 2000),
                    duplicateTransactions = emptyList(),
                )
            }
            "create_budget" -> {
                val category = raw.string("category_id")
                    ?.let { categoryById[it] }
                    ?.takeIf { it.kind == "expense" }
                val period = raw.string("period")
                    ?.takeIf { it in BUDGET_PERIODS }
                    ?: "month"
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = "expense",
                    amountMinor = amount,
                    amountFormatted = formatMinor(amount, currency),
                    currency = currency,
                    accountId = null,
                    accountName = null,
                    date = null,
                    counterparty = null,
                    description = optionalText(raw["description"], 2000),
                    categoryId = category?.id,
                    categoryName = category?.name,
                    name = optionalText(raw["name"], 120),
                    recurrence = "none",
                    period = period,
                    notes = optionalText(raw["notes"], 2000),
                    duplicateTransactions = emptyList(),
                )
            }
            "create_planned_event" -> {
                val name = (
                    optionalText(raw["name"], 120)
                        ?: optionalText(raw["counterparty"], 160)
                        ?: ""
                    ).trim()
                val date = validIsoDate(raw.string("date")) ?: continue
                if (name.isEmpty()) continue
                val recurrence = plannedEventRecurrence(raw["recurrence"]) ?: continue
                val account = resolveAccount(raw.string("account_id"), currency, activeAccounts)
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = direction,
                    amountMinor = signedMinor,
                    amountFormatted = formatMinor(signedMinor, currency),
                    currency = currency,
                    accountId = account?.id,
                    accountName = account?.name,
                    date = date,
                    counterparty = optionalText(raw["counterparty"], 160),
                    description = optionalText(raw["description"], 2000),
                    categoryId = null,
                    categoryName = null,
                    name = name,
                    recurrence = recurrence,
                    notes = optionalText(raw["notes"], 2000),
                    duplicateTransactions = emptyList(),
                )
            }
            else -> {
                val date = validIsoDate(raw.string("date")) ?: continue
                var account = raw.string("account_id")?.let { accountId ->
                    activeAccounts.firstOrNull {
                        it.id == accountId && normalizeAiCurrency(it.currency) == currency
                    }
                }
                if (account == null) {
                    val matches = activeAccounts.filter {
                        normalizeAiCurrency(it.currency) == currency
                    }
                    if (matches.size == 1) account = matches.single()
                }
                if (account == null) continue
                val expectedKind = if (direction == "income") "income" else "expense"
                val category = raw.string("category_id")
                    ?.let { categoryById[it] }
                    ?.takeIf { it.kind == expectedKind }
                val duplicates = allTransactions
                    .filter { row ->
                        row.transferId == null &&
                            row.date == date &&
                            normalizeAiCurrency(row.currency) == currency &&
                            abs(row.amountMinor) == amount
                    }
                    .take(MAX_DUPLICATE_WARNINGS)
                    .map { it.toTransactionDto() }
                finalized += AIProposedActionDto(
                    kind = kind,
                    direction = direction,
                    amountMinor = signedMinor,
                    amountFormatted = formatMinor(signedMinor, currency),
                    currency = currency,
                    accountId = account.id,
                    accountName = account.name,
                    date = date,
                    counterparty = optionalText(raw["counterparty"], 160),
                    description = optionalText(raw["description"], 2000),
                    categoryId = category?.id,
                    categoryName = category?.name,
                    name = optionalText(raw["name"], 120),
                    recurrence = "none",
                    notes = optionalText(raw["notes"], 2000),
                    duplicateTransactions = duplicates,
                )
            }
        }
    }
    return finalized
}

private fun plannedEventRecurrence(element: JsonElement?): String? {
    if (element == null || element is JsonNull) return "none"
    val value = element.stringOrNull() ?: return null
    return if (value in PLANNED_EVENT_RECURRENCES) value else null
}

private fun resolveAccount(
    explicitId: String?,
    currency: String,
    activeAccounts: List<AccountEntity>,
): AccountEntity? {
    if (explicitId != null) {
        activeAccounts.firstOrNull {
            it.id == explicitId && normalizeAiCurrency(it.currency) == currency
        }?.let { return it }
    }
    val matches = activeAccounts.filter { normalizeAiCurrency(it.currency) == currency }
    return if (matches.size == 1) matches.single() else null
}

internal fun TransactionEntity.toTransactionDto(): TransactionDto = TransactionDto(
    id = id,
    accountId = accountId,
    date = date,
    amountMinor = amountMinor,
    currency = currency,
    counterparty = counterparty,
    description = description,
    categoryId = categoryId,
    notes = notes,
    source = source,
    externalId = externalId,
    transferId = transferId,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private const val MAX_PROPOSED_ACTIONS = 3
private const val MAX_DUPLICATE_WARNINGS = 5

// --- OCR receipt -----------------------------------------------------------

internal data class ParsedReceipt(
    val merchant: String,
    val date: String,
    val amountMinor: Long,
    val currency: String,
    val direction: String,
)

private val RECEIPT_FIELDS = setOf("merchant", "date", "amount_minor", "currency", "direction")

internal fun parseReceipt(text: String): ParsedReceipt {
    val obj = parseJsonObjectLoose(text) ?: throw invalidReceipt()
    if (obj.keys.any { it !in RECEIPT_FIELDS }) throw invalidReceipt()
    val merchant = obj["merchant"].stringOrNull()?.trim() ?: throw invalidReceipt()
    if (merchant.isEmpty() || merchant.length > 160) throw invalidReceipt()
    val date = validIsoDate(obj["date"].stringOrNull()) ?: throw invalidReceipt()
    val amountPrimitive = obj["amount_minor"] as? JsonPrimitive ?: throw invalidReceipt()
    if (amountPrimitive.isString || !INTEGER_PATTERN.matches(amountPrimitive.content)) {
        throw invalidReceipt()
    }
    val amount = amountPrimitive.content.toLongOrNull() ?: throw invalidReceipt()
    if (amount <= 0L) throw invalidReceipt()
    val currency = obj["currency"].stringOrNull() ?: throw invalidReceipt()
    if (!isValidAiCurrency(currency)) throw invalidReceipt()
    val direction = if (!obj.containsKey("direction")) {
        "expense"
    } else {
        when (val value = obj["direction"].stringOrNull()) {
            "expense", "income" -> value
            else -> throw invalidReceipt()
        }
    }
    return ParsedReceipt(
        merchant = merchant,
        date = date,
        amountMinor = amount,
        currency = currency,
        direction = direction,
    )
}

private fun invalidReceipt(): IllegalArgumentException =
    IllegalArgumentException("the AI provider returned an invalid receipt")

// --- summary and anomalies -------------------------------------------------

internal fun parseSummaryNarrative(text: String): String? {
    val obj = parseJsonObjectStrict(text) ?: return null
    val narrative = obj.string("narrative") ?: return null
    if (narrative.length !in 1..1200) return null
    return narrative
}

internal fun parseAnomalySummary(text: String): String? {
    val obj = parseJsonObjectStrict(text) ?: return null
    val summary = obj.string("summary") ?: return null
    if (summary.length !in 1..1200) return null
    return summary
}

// --- framework draft -------------------------------------------------------

private val STRICT_FRAMEWORK_JSON = Json {
    ignoreUnknownKeys = false
    explicitNulls = true
}

private val ALLOWED_BUCKETS = setOf("needs", "wants", "savings")
private val ALLOWED_DIRECTIONS = setOf("income", "expense")
private val ALLOWED_RECURRENCES = setOf("none", "weekly", "monthly", "quarterly", "yearly")
private val ALLOWED_ASSET_CLASSES = setOf("fund", "etf", "stock", "crypto", "cash", "other")

internal fun parseFrameworkDraft(text: String): FrameworkDraftDto? {
    val root = parseJsonObjectStrict(text) ?: return null
    val payload = (root["draft"] as? JsonObject) ?: root
    val draft = try {
        STRICT_FRAMEWORK_JSON.decodeFromJsonElement(FrameworkDraftDto.serializer(), payload)
    } catch (_: Exception) {
        return null
    }
    if (!validateFrameworkDraft(payload, draft)) return null
    return draft
}

private fun validateFrameworkDraft(payload: JsonObject, draft: FrameworkDraftDto): Boolean {
    val rawEvents = payload["planned_events"] as? JsonArray
    if (rawEvents != null) {
        for (item in rawEvents) {
            val event = item as? JsonObject ?: return false
            if (!event.containsKey("direction")) return false
        }
    }
    if (draft.categories.any { it.bucket != null && it.bucket !in ALLOWED_BUCKETS }) return false
    draft.goal?.let { goal ->
        if (goal.targetMinor <= 0L) return false
        if (goal.targetDate != null && validIsoDate(goal.targetDate) == null) return false
    }
    if (draft.milestones.any { milestone ->
            milestone.targetMinor <= 0L ||
                (milestone.targetDate != null && validIsoDate(milestone.targetDate) == null)
        }
    ) {
        return false
    }
    if (draft.plannedEvents.any { event ->
            event.direction !in ALLOWED_DIRECTIONS ||
                event.amountMinor <= 0L ||
                validIsoDate(event.date) == null ||
                event.recurrence !in ALLOWED_RECURRENCES
        }
    ) {
        return false
    }
    if (draft.investments.any { investment ->
            investment.assetClass !in ALLOWED_ASSET_CLASSES ||
                investment.investedMinor < 0L ||
                investment.currentValueMinor < 0L
        }
    ) {
        return false
    }
    if (draft.reminders.any { reminder ->
            validIsoDate(reminder.dueDate) == null || reminder.cadence !in ALLOWED_RECURRENCES
        }
    ) {
        return false
    }
    draft.conversion?.let { conversion ->
        if (conversion.rateMicros <= 0L) return false
        if (conversion.date != null && validIsoDate(conversion.date) == null) return false
    }
    return true
}
