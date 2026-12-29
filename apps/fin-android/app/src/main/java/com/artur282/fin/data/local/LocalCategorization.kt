package com.artur282.fin.data.local

import com.artur282.fin.data.api.AICategorizeBulkDto
import com.artur282.fin.data.api.AICategorizeDto
import com.artur282.fin.data.api.BulkCategorizeDto
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.CategoryRuleEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.TransactionEntity
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Learned category rules and deterministic/AI categorization for local
 * profiles, mirroring `apps/fin-api/src/fin_api/services/ai_gateway.py`
 * (`learn_category_rule`, `suggest_category`, `categorize`,
 * `categorize_uncategorized`) and `routes/transactions.py` (`bulk_categorize`).
 */
object LocalCategorization {

    data class Suggestion(
        val categoryId: String?,
        val categoryName: String?,
        val confidence: Int,
        val source: String,
    )

    /**
     * Rule -> history -> deterministic name match -> enabled local AI provider.
     * Transfer legs are excluded from categorization suggestions, and history
     * counts never include transfer rows. Confidence values match the server:
     * 95 for rules, rounded share capped at 99 for history, 60 for name
     * matches (source `history`, like the server) and provider-defined for AI.
     */
    suspend fun suggest(
        store: LocalStore,
        ai: LocalAiRepository,
        transaction: TransactionEntity,
    ): Suggestion {
        if (transaction.transferId != null || transaction.deletedAt != null) return NONE
        ruleSuggestion(store, transaction)?.let { return it }
        historySuggestion(store, transaction)?.let { return it }
        nameSuggestion(store, transaction)?.let { return it }
        aiSuggestion(store, ai, transaction)?.let { return it }
        return NONE
    }

    /** Mirrors `categorize`: suggestion only unless [apply] persists and learns the rule. */
    suspend fun categorize(
        store: LocalStore,
        ai: LocalAiRepository,
        transactionId: String,
        apply: Boolean,
        now: () -> String = { Instant.now().toString() },
    ): AICategorizeDto {
        val row = store.transaction(transactionId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("transaction not found")
        val suggestion = suggest(store, ai, row)
        return applySuggestion(store, row, suggestion, apply, now)
    }

    /** Mirrors `categorize_uncategorized`: uncategorized live non-transfer rows, date/id desc. */
    suspend fun categorizeBulk(
        store: LocalStore,
        ai: LocalAiRepository,
        apply: Boolean,
        limit: Int = 20,
        now: () -> String = { Instant.now().toString() },
    ): AICategorizeBulkDto {
        if (limit !in 1..100) throw IllegalArgumentException("request validation failed")
        val uncategorized = store.allTransactions().filter {
            it.deletedAt == null && it.transferId == null && it.categoryId == null
        }
        val total = uncategorized.size
        val pending = uncategorized
            .sortedWith(
                compareByDescending<TransactionEntity> { it.date }
                    .thenByDescending { it.id },
            )
            .take(limit)
        val items = ArrayList<AICategorizeDto>(pending.size)
        var applied = 0
        for (transaction in pending) {
            val suggestion = suggest(store, ai, transaction)
            val response = applySuggestion(store, transaction, suggestion, apply, now)
            if (response.applied) applied += 1
            items += response
        }
        return AICategorizeBulkDto(
            items = items,
            applied = applied,
            remainingUncategorized = maxOf(0, total - if (apply) applied else 0),
        )
    }

    /**
     * Mirrors `POST /transactions/bulk-categorize`: unknown/deleted ids are
     * skipped in request order, the category must be active and kind-compatible
     * with each updated transaction, and a non-null category learns a rule.
     */
    suspend fun bulkCategorize(
        store: LocalStore,
        transactionIds: List<String>,
        categoryId: String?,
        now: () -> String = { Instant.now().toString() },
    ): BulkCategorizeDto {
        if (transactionIds.size !in 1..500) {
            throw IllegalArgumentException("request validation failed")
        }
        val category = if (categoryId != null) {
            store.category(categoryId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("category not found")
        } else {
            null
        }
        val byId = store.allTransactions()
            .filter { it.deletedAt == null }
            .associateBy { it.id }
        if (category != null) {
            for (id in transactionIds) {
                val row = byId[id] ?: continue
                validateKind(category, row.amountMinor)
            }
        }
        var updated = 0
        val skipped = ArrayList<String>()
        for (id in transactionIds) {
            val row = byId[id]
            if (row == null) {
                skipped += id
                continue
            }
            setCategory(store, id, categoryId, now)
            if (categoryId != null) learnManualRule(store, row, categoryId, now)
            updated += 1
        }
        return BulkCategorizeDto(updated = updated, skipped = skipped)
    }

    /**
     * Upserts the learned counterparty -> category rule, normalized exactly
     * like the server's `learn_category_rule`. No-op when the counterparty
     * normalizes to empty or the category is missing/deleted.
     */
    suspend fun learnManualRule(
        store: LocalStore,
        transaction: TransactionEntity,
        categoryId: String,
        now: () -> String = { Instant.now().toString() },
    ) {
        val pattern = normalizeCounterparty(transaction.counterparty)
        if (pattern.isEmpty()) return
        store.inTransaction {
            store.category(categoryId)?.takeIf { it.deletedAt == null } ?: return@inTransaction
            val existing = store.categoryRuleByPattern(pattern)
            if (existing != null) {
                if (existing.categoryId != categoryId) {
                    store.putCategoryRule(
                        existing.copy(
                            categoryId = categoryId,
                            version = existing.version + 1,
                            updatedAt = now(),
                        ),
                    )
                }
                return@inTransaction
            }
            val stamp = now()
            store.putCategoryRule(
                CategoryRuleEntity(
                    id = UUID.randomUUID().toString(),
                    matchPattern = pattern,
                    categoryId = categoryId,
                    version = 1,
                    createdAt = stamp,
                    updatedAt = stamp,
                    deletedAt = null,
                ),
            )
        }
    }

    /**
     * Updates the transaction category and coalesces one outbox mutation in a
     * single Room transaction, with the same rules as [MovesRepository.update]:
     * a pending create keeps its create-shaped payload, a pending update is
     * rewritten, and no pending mutation queues an update against
     * `row.version` with every mutable transaction field.
     */
    suspend fun setCategory(
        store: LocalStore,
        transactionId: String,
        categoryId: String?,
        now: () -> String = { Instant.now().toString() },
    ) {
        store.inTransaction {
            val row = store.transaction(transactionId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("transaction not found")
            if (categoryId != null) {
                val category = store.category(categoryId)?.takeIf { it.deletedAt == null }
                    ?: throw IllegalArgumentException("category not found")
                validateKind(category, row.amountMinor)
            }
            val open = store.outboxForEntity(transactionId)
            if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                throw IllegalStateException("Resolve the conflict on this move first")
            }
            val latest = open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
                .maxByOrNull { it.createdAt }
            val updated = row.copy(categoryId = categoryId, updatedAt = now())
            store.upsertTransaction(updated)
            val createPayload = PayloadJson.encodeToString(updated.toCreatePayload())
            val updatePayload = PayloadJson.encodeToString(updated.toUpdatePayload())
            when {
                latest == null -> store.putOutbox(
                    newOutbox(store, transactionId, OP_UPDATE, row.version, updatePayload),
                )
                // Keep the create-shaped payload (it carries source); only the values change.
                latest.op == OP_CREATE ->
                    store.putOutbox(latest.copy(payloadJson = createPayload))
                latest.op == OP_UPDATE ->
                    store.putOutbox(latest.copy(payloadJson = updatePayload))
                else -> throw IllegalStateException("This move was deleted")
            }
        }
    }

    // --- deterministic/AI suggestion layers --------------------------------

    private val NONE = Suggestion(categoryId = null, categoryName = null, confidence = 0, source = "none")

    private suspend fun ruleSuggestion(
        store: LocalStore,
        transaction: TransactionEntity,
    ): Suggestion? {
        val pattern = normalizeCounterparty(transaction.counterparty)
        if (pattern.isEmpty()) return null
        val kind = if (transaction.amountMinor < 0) "expense" else "income"
        val rule = store.categoryRuleByPattern(pattern) ?: return null
        val category = store.category(rule.categoryId)?.takeIf { it.deletedAt == null } ?: return null
        if (category.kind != kind) return null
        return Suggestion(category.id, category.name, 95, "rule")
    }

    private suspend fun historySuggestion(
        store: LocalStore,
        transaction: TransactionEntity,
    ): Suggestion? {
        val counterparty = transaction.counterparty
        if (counterparty.isNullOrBlank()) return null
        val counts = LinkedHashMap<String, Int>()
        for (row in store.allTransactions()) {
            if (row.deletedAt != null || row.transferId != null) continue
            if (row.id == transaction.id || row.counterparty != counterparty) continue
            val categoryId = row.categoryId ?: continue
            counts[categoryId] = (counts[categoryId] ?: 0) + 1
        }
        if (counts.isEmpty()) return null
        val total = counts.values.sum()
        val top = counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { it.key },
            )
            .first()
        val category = store.category(top.key)?.takeIf { it.deletedAt == null } ?: return null
        val confidence = minOf(99, Math.rint(top.value * 100.0 / total).toInt())
        return Suggestion(category.id, category.name, confidence, "history")
    }

    private suspend fun nameSuggestion(
        store: LocalStore,
        transaction: TransactionEntity,
    ): Suggestion? {
        val text = "${transaction.description.orEmpty()} ${transaction.counterparty.orEmpty()}"
            .lowercase(Locale.ROOT)
        if (text.isBlank()) return null
        val matches = store.activeCategories().filter { category ->
            category.name.length >= 3 && text.contains(category.name.lowercase(Locale.ROOT))
        }
        if (matches.isEmpty()) return null
        val best = matches.maxByOrNull { it.name.length } ?: return null
        return Suggestion(best.id, best.name, 60, "history")
    }

    private suspend fun aiSuggestion(
        store: LocalStore,
        ai: LocalAiRepository,
        transaction: TransactionEntity,
    ): Suggestion? {
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled } ?: return null
        val kind = if (transaction.amountMinor < 0) "expense" else "income"
        val categories = store.activeCategories()
            .filter { it.kind == kind }
            .sortedWith(compareBy<CategoryEntity> { it.name }.thenBy { it.id })
        if (categories.isEmpty()) return null
        val payload = buildJsonObject {
            val counterparty = transaction.counterparty
            if (counterparty == null) {
                put("counterparty", kotlinx.serialization.json.JsonNull)
            } else {
                put("counterparty", counterparty)
            }
            val description = transaction.description
            if (description == null) {
                put("description", kotlinx.serialization.json.JsonNull)
            } else {
                put("description", description)
            }
            put("amount_minor", transaction.amountMinor)
            put("currency", transaction.currency)
            put(
                "categories",
                buildJsonArray {
                    categories.forEach { category ->
                        add(
                            buildJsonObject {
                                put("id", category.id)
                                put("name", category.name)
                            },
                        )
                    }
                },
            )
        }
        val completion = try {
            ai.complete(systemPrompt = CATEGORIZE_SYSTEM, userPrompt = payload.toString())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } ?: return null
        // Server mock behavior: first active category of the transaction's kind,
        // sorted by name, with confidence 50 and source "ai".
        if (provider.provider == "mock") {
            val first = categories.first()
            return Suggestion(first.id, first.name, 50, "ai")
        }
        val obj = try {
            Json.parseToJsonElement(completion.text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val categoryId = when (val element = obj["category_id"]) {
            null -> null
            is kotlinx.serialization.json.JsonNull -> null
            is JsonPrimitive -> if (element.isString) element.content else return null
            else -> return null
        } ?: return null
        val confidenceElement = obj["confidence"]
        val confidence = if (confidenceElement == null) {
            0
        } else {
            val primitive = confidenceElement as? JsonPrimitive ?: return null
            if (primitive is kotlinx.serialization.json.JsonNull || primitive.isString) return null
            primitive.content.toIntOrNull() ?: return null
        }
        if (confidence !in 0..100) return null
        val category = categories.firstOrNull { it.id == categoryId } ?: return null
        return Suggestion(category.id, category.name, confidence, "ai")
    }

    private suspend fun applySuggestion(
        store: LocalStore,
        transaction: TransactionEntity,
        suggestion: Suggestion,
        apply: Boolean,
        now: () -> String,
    ): AICategorizeDto {
        val categoryId = suggestion.categoryId
        if (categoryId == null) {
            return AICategorizeDto(
                transactionId = transaction.id,
                categoryId = null,
                categoryName = null,
                confidence = 0,
                source = "none",
                applied = false,
            )
        }
        var applied = false
        if (apply) {
            if (transaction.categoryId != categoryId) {
                setCategory(store, transaction.id, categoryId, now)
            }
            learnManualRule(store, transaction, categoryId, now)
            applied = true
        }
        return AICategorizeDto(
            transactionId = transaction.id,
            categoryId = categoryId,
            categoryName = suggestion.categoryName,
            confidence = suggestion.confidence,
            source = suggestion.source,
            applied = applied,
        )
    }

    private fun validateKind(category: CategoryEntity, amountMinor: Long) {
        if (category.kind == "income" && amountMinor <= 0L) {
            throw IllegalArgumentException("income categories require a positive amount")
        }
        if (category.kind == "expense" && amountMinor >= 0L) {
            throw IllegalArgumentException("expense categories require a negative amount")
        }
    }

    private suspend fun newOutbox(
        store: LocalStore,
        entityId: String,
        op: String,
        baseVersion: Int,
        payloadJson: String,
    ) = OutboxMutationEntity(
        mutationId = UUID.randomUUID().toString(),
        clientId = store.clientId(),
        entity = ENTITY_TRANSACTION,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payloadJson = payloadJson,
        createdAt = System.currentTimeMillis(),
    )

    // --- counterparty normalization (mirrors services/normalization.py) ----

    private val WHITESPACE = Regex("\\s+")

    private val PAYMENT_PREFIXES = listOf(
        "mercado pago",
        "card payment",
        "transferencia",
        "merpago",
        "paypal",
        "purchase",
        "payment to",
        "transfer",
        "mastercard",
        "compra",
        "payment",
        "visa",
        "debit",
        "sepa",
        "pos",
        "dd",
    )

    private const val EDGE_PUNCTUATION = " -*.,;:_#"

    private fun collapseWhitespace(value: String): String =
        value.trim().replace(WHITESPACE, " ")

    private fun stripPaymentPrefixes(input: String): String {
        var current = input
        var changed = true
        while (changed) {
            changed = false
            val lowered = current.lowercase(Locale.ROOT)
            for (prefix in PAYMENT_PREFIXES) {
                if (!lowered.startsWith(prefix)) continue
                val rest = current.substring(prefix.length)
                val first = rest.firstOrNull()
                if (first == null || (first != '*' && first != ' ' && first != '-' && first != ':')) {
                    continue
                }
                val candidate = rest
                    .trimStart { it == ' ' || it == '*' || it == '-' || it == ':' }
                    .trim()
                if (candidate.isEmpty() || candidate.lowercase(Locale.ROOT) == lowered) continue
                current = candidate
                changed = true
                break
            }
        }
        return current.trim { it in EDGE_PUNCTUATION }
    }

    private fun normalizeCounterparty(value: String?): String {
        if (value == null) return ""
        val collapsed = collapseWhitespace(value)
        val stripped = stripPaymentPrefixes(collapsed)
        return collapseWhitespace(stripped.lowercase(Locale.ROOT))
    }

    // --- outbox payloads (same shape as MovesRepository) -------------------

    private const val ENTITY_TRANSACTION = "transaction"
    private const val OP_CREATE = "create"
    private const val OP_UPDATE = "update"

    private const val CATEGORIZE_SYSTEM =
        "You suggest one expense category for a transaction. Choose only from the\n" +
            "provided categories. Return JSON only. If none fits, return category_id null and confidence 0."

    private val PayloadJson = Json {
        explicitNulls = true
        encodeDefaults = true
    }

    @Serializable
    private data class CategorizationCreatePayload(
        @SerialName("account_id") val accountId: String,
        val date: String,
        @SerialName("amount_minor") val amountMinor: Long,
        val currency: String,
        val counterparty: String? = null,
        val description: String? = null,
        @SerialName("category_id") val categoryId: String? = null,
        val notes: String? = null,
        val source: String = "android",
        @SerialName("external_id") val externalId: String? = null,
    )

    @Serializable
    private data class CategorizationUpdatePayload(
        @SerialName("account_id") val accountId: String,
        val date: String,
        @SerialName("amount_minor") val amountMinor: Long,
        val currency: String,
        val counterparty: String? = null,
        val description: String? = null,
        @SerialName("category_id") val categoryId: String? = null,
        val notes: String? = null,
        @SerialName("external_id") val externalId: String? = null,
    )

    private fun TransactionEntity.toCreatePayload() = CategorizationCreatePayload(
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
    )

    private fun TransactionEntity.toUpdatePayload() = CategorizationUpdatePayload(
        accountId = accountId,
        date = date,
        amountMinor = amountMinor,
        currency = currency,
        counterparty = counterparty,
        description = description,
        categoryId = categoryId,
        notes = notes,
        externalId = null,
    )
}
