package com.artur282.fin.data.db

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

// Maps the server's canonical change payloads into Room rows. The payload is
// authoritative: id, version, deleted_at and every stored field come from it.
// Unknown extra fields are ignored so a server addition does not break the app.

internal object PayloadMapping {

    suspend fun apply(entity: String, payload: JsonObject, db: FinDatabase) = when (entity) {
        "account" -> db.accountDao().upsert(account(payload))
        "category" -> db.categoryDao().upsert(category(payload))
        "transaction" -> db.transactionDao().upsert(transaction(payload))
        "subscription" -> db.subscriptionDao().upsert(subscription(payload))
        "budget" -> db.budgetDao().upsert(budget(payload))
        "goal" -> db.goalDao().upsert(goal(payload))
        "fx_rate" -> db.fxRateDao().upsert(fxRate(payload))
        else -> error("unknown entity: $entity")
    }

    fun account(p: JsonObject) = AccountEntity(
        id = p.required("id"),
        name = p.required("name"),
        type = p.required("type"),
        currency = p.required("currency"),
        institution = p.optional("institution"),
        openingBalanceMinor = p.optionalLong("opening_balance_minor") ?: 0,
        archivedAt = p.optional("archived_at"),
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun category(p: JsonObject) = CategoryEntity(
        id = p.required("id"),
        parentId = p.optional("parent_id"),
        name = p.required("name"),
        kind = p.optional("kind") ?: "expense",
        color = p.optional("color"),
        bucket = p.optional("bucket"),
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun transaction(p: JsonObject) = TransactionEntity(
        id = p.required("id"),
        accountId = p.required("account_id"),
        date = p.required("date"),
        amountMinor = p.requiredLong("amount_minor"),
        currency = p.required("currency"),
        counterparty = p.optional("counterparty"),
        description = p.optional("description"),
        categoryId = p.optional("category_id"),
        notes = p.optional("notes"),
        source = p.optional("source") ?: "manual",
        externalId = p.optional("external_id"),
        transferId = p.optional("transfer_id"),
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun subscription(p: JsonObject) = SubscriptionEntity(
        id = p.required("id"),
        merchant = p.required("merchant"),
        amountMinor = p.requiredLong("amount_minor"),
        currency = p.required("currency"),
        cadence = p.optional("cadence") ?: "monthly",
        nextRenewal = p.required("next_renewal"),
        status = p.optional("status") ?: "detected",
        confidence = p.optionalInt("confidence") ?: 50,
        direction = p.optional("direction") ?: "expense",
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun budget(p: JsonObject) = BudgetEntity(
        id = p.required("id"),
        categoryId = p.optional("category_id"),
        period = p.optional("period") ?: "month",
        amountMinor = p.requiredLong("amount_minor"),
        currency = p.required("currency"),
        rollover = p.optionalBoolean("rollover") ?: false,
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun goal(p: JsonObject) = GoalEntity(
        id = p.required("id"),
        name = p.required("name"),
        targetMinor = p.requiredLong("target_minor"),
        currency = p.required("currency"),
        targetDate = p.required("target_date"),
        accountId = p.optional("account_id"),
        priority = p.optionalInt("priority") ?: 100,
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )

    fun fxRate(p: JsonObject) = FxRateEntity(
        id = p.required("id"),
        fromCurrency = p.required("from_currency"),
        toCurrency = p.required("to_currency"),
        rateDate = p.required("rate_date"),
        rateMicros = p.requiredLong("rate_micros"),
        source = p.optional("source") ?: "manual",
        version = p.optionalInt("version") ?: 1,
        createdAt = p.optional("created_at"),
        updatedAt = p.optional("updated_at"),
        deletedAt = p.optional("deleted_at"),
    )
}

private fun JsonObject.primitive(name: String): JsonPrimitive? = this[name] as? JsonPrimitive

internal fun JsonObject.required(name: String): String =
    primitive(name)?.contentOrNull?.takeIf { it.isNotEmpty() }
        ?: error("payload missing $name")

internal fun JsonObject.optional(name: String): String? =
    primitive(name)?.contentOrNull

internal fun JsonObject.requiredLong(name: String): Long =
    primitive(name)?.longOrNull ?: error("payload missing $name")

internal fun JsonObject.optionalLong(name: String): Long? = primitive(name)?.longOrNull

internal fun JsonObject.optionalInt(name: String): Int? = primitive(name)?.intOrNull

internal fun JsonObject.optionalBoolean(name: String): Boolean? = primitive(name)?.booleanOrNull
