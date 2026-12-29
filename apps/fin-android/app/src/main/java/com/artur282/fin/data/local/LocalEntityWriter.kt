package com.artur282.fin.data.local

import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/**
 * Local-first writes for the synced feature entities (categories, budgets,
 * goals and subscriptions). Every write updates the Room mirror and coalesces
 * one outbox mutation in a single transaction, exactly like MovesRepository
 * and AccountsRepository, so connecting an empty server later uploads them.
 */
class LocalEntityWriter(
    private val store: LocalStore,
    private val gate: SyncGate,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val now: () -> String = { Instant.now().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    // --- categories --------------------------------------------------------

    suspend fun createCategory(name: String, kind: String, bucket: String?): CategoryEntity =
        gate.run {
            store.inTransaction {
                val cleanName = validateCategoryName(name)
                val cleanKind = validateCategoryKind(kind)
                val cleanBucket = validateBucket(bucket)
                val id = UUID.randomUUID().toString()
                val stamp = now()
                val row = CategoryEntity(
                    id = id,
                    parentId = null,
                    name = cleanName,
                    kind = cleanKind,
                    color = null,
                    bucket = cleanBucket,
                    version = 0,
                    createdAt = stamp,
                    updatedAt = stamp,
                    deletedAt = null,
                )
                store.putCategory(row)
                store.putOutbox(
                    newOutbox(
                        ENTITY_CATEGORY,
                        id,
                        OP_CREATE,
                        0,
                        PayloadJson.encodeToString(
                            WriterCategoryCreatePayload(name = cleanName, kind = cleanKind, bucket = cleanBucket),
                        ),
                    ),
                )
                row
            }
        }

    suspend fun updateCategory(id: String, name: String, kind: String, bucket: String?): CategoryEntity =
        gate.run {
            store.inTransaction {
                val row = activeCategory(id)
                val cleanName = validateCategoryName(name)
                val cleanKind = validateCategoryKind(kind)
                val cleanBucket = validateBucket(bucket)
                if (cleanKind != row.kind) {
                    val children = store.activeCategories().filter { it.parentId == id }
                    if (children.any { it.kind != cleanKind }) {
                        throw IllegalArgumentException(
                            "cannot change the kind while child categories have another kind",
                        )
                    }
                }
                coalesceUpdate(
                    ENTITY_CATEGORY,
                    id,
                    row.version,
                    PayloadJson.encodeToString(WriterCategoryUpdatePayload(cleanName, cleanKind, cleanBucket)),
                )
                val updated = row.copy(
                    name = cleanName,
                    kind = cleanKind,
                    bucket = cleanBucket,
                    updatedAt = now(),
                )
                store.putCategory(updated)
                updated
            }
        }

    suspend fun deleteCategory(id: String) {
        gate.run {
            store.inTransaction {
                val row = activeCategory(id)
                val inUse = store.activeCategories().any { it.parentId == id } ||
                    store.allTransactions().any { it.categoryId == id }
                if (inUse) throw IllegalArgumentException("category is in use")
                coalesceDelete(ENTITY_CATEGORY, id, row.version) {
                    store.putCategory(row.copy(deletedAt = now(), updatedAt = now()))
                }
            }
        }
    }

    // --- budgets -----------------------------------------------------------

    suspend fun createBudget(
        categoryId: String?,
        period: String,
        amountMinor: Long,
        currency: String,
        rollover: Boolean,
    ): BudgetEntity = gate.run {
        store.inTransaction {
            val cleanCurrency = validateCurrency(currency)
            val cleanPeriod = validatePeriod(period)
            if (amountMinor <= 0L) throw IllegalArgumentException("Amount must be greater than zero")
            validateBudgetCategory(categoryId)
            val id = UUID.randomUUID().toString()
            val stamp = now()
            val row = BudgetEntity(
                id = id,
                categoryId = categoryId,
                period = cleanPeriod,
                amountMinor = amountMinor,
                currency = cleanCurrency,
                rollover = rollover,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            store.putBudget(row)
            store.putOutbox(
                newOutbox(
                    ENTITY_BUDGET,
                    id,
                    OP_CREATE,
                    0,
                    PayloadJson.encodeToString(
                        WriterBudgetPayload(categoryId, cleanPeriod, amountMinor, cleanCurrency, rollover),
                    ),
                ),
            )
            row
        }
    }

    suspend fun updateBudget(
        id: String,
        categoryId: String?,
        period: String,
        amountMinor: Long,
        currency: String,
        rollover: Boolean,
    ): BudgetEntity = gate.run {
        store.inTransaction {
            val row = activeBudget(id)
            val cleanCurrency = validateCurrency(currency)
            val cleanPeriod = validatePeriod(period)
            if (amountMinor <= 0L) throw IllegalArgumentException("Amount must be greater than zero")
            validateBudgetCategory(categoryId)
            coalesceUpdate(
                ENTITY_BUDGET,
                id,
                row.version,
                PayloadJson.encodeToString(
                    WriterBudgetPayload(categoryId, cleanPeriod, amountMinor, cleanCurrency, rollover),
                ),
            )
            val updated = row.copy(
                categoryId = categoryId,
                period = cleanPeriod,
                amountMinor = amountMinor,
                currency = cleanCurrency,
                rollover = rollover,
                updatedAt = now(),
            )
            store.putBudget(updated)
            updated
        }
    }

    suspend fun deleteBudget(id: String) {
        gate.run {
            store.inTransaction {
                val row = activeBudget(id)
                coalesceDelete(ENTITY_BUDGET, id, row.version) {
                    store.putBudget(row.copy(deletedAt = now(), updatedAt = now()))
                }
            }
        }
    }

    // --- goals -------------------------------------------------------------

    suspend fun createGoal(
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int = 100,
    ): GoalEntity = gate.run {
        store.inTransaction {
            val clean = validateGoal(name, targetMinor, currency, targetDate, accountId, priority, null)
            val id = UUID.randomUUID().toString()
            val stamp = now()
            val row = GoalEntity(
                id = id,
                name = clean.name,
                targetMinor = clean.targetMinor,
                currency = clean.currency,
                targetDate = clean.targetDate,
                accountId = clean.accountId,
                priority = clean.priority,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            store.putGoal(row)
            store.putOutbox(
                newOutbox(
                    ENTITY_GOAL,
                    id,
                    OP_CREATE,
                    0,
                    PayloadJson.encodeToString(clean.toPayload()),
                ),
            )
            row
        }
    }

    suspend fun updateGoal(
        id: String,
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int? = null,
    ): GoalEntity = gate.run {
        store.inTransaction {
            val row = activeGoal(id)
            val clean = validateGoal(
                name = name,
                targetMinor = targetMinor,
                currency = currency,
                targetDate = targetDate,
                accountId = accountId,
                priority = priority ?: row.priority,
                current = row,
            )
            coalesceUpdate(ENTITY_GOAL, id, row.version, PayloadJson.encodeToString(clean.toPayload()))
            val updated = row.copy(
                name = clean.name,
                targetMinor = clean.targetMinor,
                currency = clean.currency,
                targetDate = clean.targetDate,
                accountId = clean.accountId,
                priority = clean.priority,
                updatedAt = now(),
            )
            store.putGoal(updated)
            updated
        }
    }

    suspend fun deleteGoal(id: String) {
        gate.run {
            store.inTransaction {
                val row = activeGoal(id)
                coalesceDelete(ENTITY_GOAL, id, row.version) {
                    store.putGoal(row.copy(deletedAt = now(), updatedAt = now()))
                }
            }
        }
    }

    // --- subscriptions -----------------------------------------------------

    suspend fun createSubscription(
        merchant: String,
        amountMinor: Long,
        currency: String,
        cadence: String,
        nextRenewal: String,
        status: String = "detected",
        confidence: Int = 50,
        direction: String = "expense",
    ): SubscriptionEntity = gate.run {
        store.inTransaction {
            val clean = validateSubscription(
                merchant, amountMinor, currency, cadence, nextRenewal, status, confidence, direction,
            )
            val id = UUID.randomUUID().toString()
            val stamp = now()
            val row = SubscriptionEntity(
                id = id,
                merchant = clean.merchant,
                amountMinor = clean.amountMinor,
                currency = clean.currency,
                cadence = clean.cadence,
                nextRenewal = clean.nextRenewal,
                status = clean.status,
                confidence = clean.confidence,
                direction = clean.direction,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            store.putSubscription(row)
            store.putOutbox(
                newOutbox(
                    ENTITY_SUBSCRIPTION,
                    id,
                    OP_CREATE,
                    0,
                    PayloadJson.encodeToString(clean.toPayload()),
                ),
            )
            row
        }
    }

    suspend fun updateSubscription(
        id: String,
        merchant: String? = null,
        amountMinor: Long? = null,
        currency: String? = null,
        cadence: String? = null,
        nextRenewal: String? = null,
        status: String? = null,
        confidence: Int? = null,
        direction: String? = null,
    ): SubscriptionEntity = gate.run {
        store.inTransaction {
            val row = activeSubscription(id)
            val clean = validateSubscription(
                merchant = merchant ?: row.merchant,
                amountMinor = amountMinor ?: row.amountMinor,
                currency = currency ?: row.currency,
                cadence = cadence ?: row.cadence,
                nextRenewal = nextRenewal ?: row.nextRenewal,
                status = status ?: row.status,
                confidence = confidence ?: row.confidence,
                direction = direction ?: row.direction,
            )
            coalesceUpdate(
                ENTITY_SUBSCRIPTION,
                id,
                row.version,
                PayloadJson.encodeToString(clean.toPayload()),
            )
            val updated = row.copy(
                merchant = clean.merchant,
                amountMinor = clean.amountMinor,
                currency = clean.currency,
                cadence = clean.cadence,
                nextRenewal = clean.nextRenewal,
                status = clean.status,
                confidence = clean.confidence,
                direction = clean.direction,
                updatedAt = now(),
            )
            store.putSubscription(updated)
            updated
        }
    }

    suspend fun deleteSubscription(id: String) {
        gate.run {
            store.inTransaction {
                val row = activeSubscription(id)
                coalesceDelete(ENTITY_SUBSCRIPTION, id, row.version) {
                    store.putSubscription(row.copy(deletedAt = now(), updatedAt = now()))
                }
            }
        }
    }

    // --- outbox helpers ----------------------------------------------------

    private suspend fun activeCategory(id: String): CategoryEntity {
        val row = store.category(id) ?: throw IllegalArgumentException("category not found")
        if (row.deletedAt != null) throw IllegalArgumentException("category not found")
        return row
    }

    private suspend fun activeBudget(id: String): BudgetEntity {
        val row = store.budget(id) ?: throw IllegalArgumentException("budget not found")
        if (row.deletedAt != null) throw IllegalArgumentException("budget not found")
        return row
    }

    private suspend fun activeGoal(id: String): GoalEntity {
        val row = store.goal(id) ?: throw IllegalArgumentException("goal not found")
        if (row.deletedAt != null) throw IllegalArgumentException("goal not found")
        return row
    }

    private suspend fun activeSubscription(id: String): SubscriptionEntity {
        val row = store.subscription(id) ?: throw IllegalArgumentException("subscription not found")
        if (row.deletedAt != null) throw IllegalArgumentException("subscription not found")
        return row
    }

    private suspend fun validateBudgetCategory(categoryId: String?) {
        if (categoryId == null) return
        val category = store.category(categoryId)
        if (category == null || category.deletedAt != null) {
            throw IllegalArgumentException("category not found")
        }
    }

    private suspend fun coalesceUpdate(
        entity: String,
        entityId: String,
        version: Int,
        encoded: String,
    ) {
        val open = store.outboxForEntity(entityId)
        if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
            throw IllegalStateException("Resolve the conflict on this row first")
        }
        val pending = open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
            .maxByOrNull { it.createdAt }
        when {
            pending == null -> store.putOutbox(newOutbox(entity, entityId, OP_UPDATE, version, encoded))
            pending.op == OP_CREATE || pending.op == OP_UPDATE ->
                store.putOutbox(pending.copy(payloadJson = encoded))
            else -> throw IllegalStateException("This row was deleted")
        }
    }

    private suspend fun coalesceDelete(entity: String, entityId: String, version: Int, markDeleted: suspend () -> Unit) {
        val open = store.outboxForEntity(entityId)
        if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
            throw IllegalStateException("Resolve the conflict on this row first")
        }
        val pending = open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
            .maxByOrNull { it.createdAt }
        if (pending?.op == OP_CREATE) {
            // The server never saw it: drop both sides of the draft.
            store.deleteOutboxForEntity(entityId)
            when (entity) {
                ENTITY_CATEGORY -> store.deleteCategory(entityId)
                ENTITY_BUDGET -> store.deleteBudget(entityId)
                ENTITY_GOAL -> store.deleteGoal(entityId)
                ENTITY_SUBSCRIPTION -> store.deleteSubscription(entityId)
            }
            return
        }
        markDeleted()
        if (pending?.op == OP_UPDATE) {
            store.putOutbox(pending.copy(op = OP_DELETE, payloadJson = "{}"))
        } else {
            store.putOutbox(newOutbox(entity, entityId, OP_DELETE, version, "{}"))
        }
    }

    private suspend fun newOutbox(
        entity: String,
        entityId: String,
        op: String,
        baseVersion: Int,
        payloadJson: String,
    ) = OutboxMutationEntity(
        mutationId = UUID.randomUUID().toString(),
        clientId = store.clientId(),
        entity = entity,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payloadJson = payloadJson,
        createdAt = nowMillis(),
    )

    // --- validation --------------------------------------------------------

    private fun validateCategoryName(name: String): String {
        val value = name.trim()
        if (value.isEmpty() || value.length > 80) {
            throw IllegalArgumentException("Name must be 1 to 80 characters")
        }
        return value
    }

    private fun validateCategoryKind(kind: String): String {
        if (kind !in CATEGORY_KINDS) {
            throw IllegalArgumentException("kind must be income, expense or transfer")
        }
        return kind
    }

    private fun validateBucket(bucket: String?): String? {
        val value = bucket?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value !in BUCKETS) throw IllegalArgumentException("bucket must be needs, wants or savings")
        return value
    }

    private fun validateCurrency(raw: String): String {
        val value = raw.trim().uppercase(Locale.ROOT)
        if (!CURRENCY.matches(value)) {
            throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
        }
        return value
    }

    private fun validatePeriod(period: String): String {
        if (period !in PERIODS) {
            throw IllegalArgumentException("period must be week, month, quarter or year")
        }
        return period
    }

    private fun validateDate(raw: String, label: String): String {
        val value = raw.trim()
        try {
            LocalDate.parse(value)
        } catch (_: Exception) {
            throw IllegalArgumentException("$label must be YYYY-MM-DD")
        }
        return value
    }

    private data class CleanGoal(
        val name: String,
        val targetMinor: Long,
        val currency: String,
        val targetDate: String,
        val accountId: String?,
        val priority: Int,
    ) {
        fun toPayload() = WriterGoalPayload(name, targetMinor, currency, targetDate, accountId, priority)
    }

    private suspend fun validateGoal(
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int,
        current: GoalEntity?,
    ): CleanGoal {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 120) {
            throw IllegalArgumentException("Name must be 1 to 120 characters")
        }
        if (targetMinor <= 0L) {
            throw IllegalArgumentException("Target must be greater than zero")
        }
        val cleanCurrency = validateCurrency(currency)
        val cleanDate = validateDate(targetDate, "Target date")
        if (current == null || cleanDate != current.targetDate) {
            if (LocalDate.parse(cleanDate).isBefore(today())) {
                throw IllegalArgumentException("Target date must not be in the past")
            }
        }
        if (priority !in 0..10_000) {
            throw IllegalArgumentException("priority must be between 0 and 10000")
        }
        if (accountId != null) {
            val account = store.account(accountId)
            if (account == null || account.deletedAt != null) {
                throw IllegalArgumentException("account not found")
            }
            if (account.currency != cleanCurrency) {
                throw IllegalArgumentException("goal currency must match the linked account currency")
            }
        }
        return CleanGoal(cleanName, targetMinor, cleanCurrency, cleanDate, accountId, priority)
    }

    private data class CleanSubscription(
        val merchant: String,
        val amountMinor: Long,
        val currency: String,
        val cadence: String,
        val nextRenewal: String,
        val status: String,
        val confidence: Int,
        val direction: String,
    ) {
        fun toPayload() = WriterSubscriptionPayload(
            merchant, amountMinor, currency, cadence, nextRenewal, status, confidence, direction,
        )
    }

    private fun validateSubscription(
        merchant: String,
        amountMinor: Long,
        currency: String,
        cadence: String,
        nextRenewal: String,
        status: String,
        confidence: Int,
        direction: String,
    ): CleanSubscription {
        val cleanMerchant = merchant.trim()
        if (cleanMerchant.isEmpty() || cleanMerchant.length > 160) {
            throw IllegalArgumentException("Merchant must be 1 to 160 characters")
        }
        if (amountMinor <= 0L) throw IllegalArgumentException("Amount must be greater than zero")
        val cleanCurrency = validateCurrency(currency)
        if (cadence !in CADENCES) {
            throw IllegalArgumentException("cadence must be weekly, monthly, quarterly or yearly")
        }
        val cleanRenewal = validateDate(nextRenewal, "Next renewal")
        if (status !in SUBSCRIPTION_STATUSES) {
            throw IllegalArgumentException("status must be detected, confirmed, ignored or cancelled")
        }
        if (confidence !in 0..100) {
            throw IllegalArgumentException("confidence must be between 0 and 100")
        }
        if (direction !in DIRECTIONS) {
            throw IllegalArgumentException("direction must be expense or income")
        }
        return CleanSubscription(
            cleanMerchant, amountMinor, cleanCurrency, cadence, cleanRenewal, status, confidence, direction,
        )
    }

    private companion object {
        const val ENTITY_CATEGORY = "category"
        const val ENTITY_BUDGET = "budget"
        const val ENTITY_GOAL = "goal"
        const val ENTITY_SUBSCRIPTION = "subscription"
        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"
        const val OP_DELETE = "delete"
        val CURRENCY = Regex("[A-Z0-9]{3,10}")
        val CATEGORY_KINDS = setOf("income", "expense", "transfer")
        val BUCKETS = setOf("needs", "wants", "savings")
        val PERIODS = setOf("week", "month", "quarter", "year")
        val CADENCES = setOf("weekly", "monthly", "quarterly", "yearly")
        val SUBSCRIPTION_STATUSES = setOf("detected", "confirmed", "ignored", "cancelled")
        val DIRECTIONS = setOf("expense", "income")
        val PayloadJson = Json {
            explicitNulls = true
            encodeDefaults = true
        }
    }
}

@Serializable
private data class WriterCategoryCreatePayload(
    val name: String,
    val kind: String = "expense",
    @SerialName("parent_id") val parentId: String? = null,
    val color: String? = null,
    val bucket: String? = null,
)

@Serializable
private data class WriterCategoryUpdatePayload(
    val name: String,
    val kind: String,
    val bucket: String? = null,
)

@Serializable
private data class WriterBudgetPayload(
    @SerialName("category_id") val categoryId: String? = null,
    val period: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val rollover: Boolean,
)

@Serializable
private data class WriterGoalPayload(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    val currency: String,
    @SerialName("target_date") val targetDate: String,
    @SerialName("account_id") val accountId: String? = null,
    val priority: Int = 100,
)

@Serializable
private data class WriterSubscriptionPayload(
    val merchant: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val cadence: String,
    @SerialName("next_renewal") val nextRenewal: String,
    val status: String,
    val confidence: Int,
    val direction: String,
)
