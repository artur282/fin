package com.artur282.fin.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// Room mirrors of the seven synced entities. Every row keeps the server fields:
// the UUID string id, the optimistic version, deleted_at for soft deletes and
// the payload fields the UI reads. Money is Long minor units; every date and
// timestamp is an ISO-8601 string, so SQLite text ordering is chronological.
// Tokens never enter Room.

@Entity(tableName = "accounts", indices = [Index("deletedAt")])
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String,
    val currency: String,
    val institution: String? = null,
    val openingBalanceMinor: Long = 0,
    val archivedAt: String? = null,
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

@Entity(tableName = "categories", indices = [Index("deletedAt"), Index("kind")])
data class CategoryEntity(
    @PrimaryKey val id: String,
    val parentId: String? = null,
    val name: String,
    val kind: String = "expense",
    val color: String? = null,
    val bucket: String? = null,
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

@Entity(tableName = "transactions", indices = [Index("deletedAt"), Index("date"), Index("accountId")])
data class TransactionEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val date: String,
    val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    val categoryId: String? = null,
    val notes: String? = null,
    val source: String = "android",
    val externalId: String? = null,
    val transferId: String? = null,
    val version: Int = 0,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

@Entity(tableName = "subscriptions", indices = [Index("deletedAt"), Index("nextRenewal")])
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    val merchant: String,
    val amountMinor: Long,
    val currency: String,
    val cadence: String = "monthly",
    val nextRenewal: String,
    val status: String = "detected",
    val confidence: Int = 50,
    @ColumnInfo(defaultValue = "'expense'") val direction: String = "expense",
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

@Entity(tableName = "budgets", indices = [Index("deletedAt"), Index("period")])
data class BudgetEntity(
    @PrimaryKey val id: String,
    val categoryId: String? = null,
    val period: String = "month",
    val amountMinor: Long,
    val currency: String,
    val rollover: Boolean = false,
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

@Entity(tableName = "goals", indices = [Index("deletedAt")])
data class GoalEntity(
    @PrimaryKey val id: String,
    val name: String,
    val targetMinor: Long,
    val currency: String,
    val targetDate: String,
    val accountId: String? = null,
    @ColumnInfo(defaultValue = "100") val priority: Int = 100,
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

/**
 * S4: one FX quote: 1 fromCurrency = rateMicros / 1_000_000 toCurrency on
 * rateDate. The active (user, from, to, date) pair is unique on the server;
 * soft-deleted rows stay on disk so a pull can keep the same id and version.
 */
@Entity(
    tableName = "fx_rates",
    indices = [
        Index("deletedAt"),
        Index("fromCurrency", "toCurrency", "rateDate"),
    ],
)
data class FxRateEntity(
    @PrimaryKey val id: String,
    val fromCurrency: String,
    val toCurrency: String,
    val rateDate: String,
    val rateMicros: Long,
    @ColumnInfo(defaultValue = "'manual'") val source: String = "manual",
    val version: Int = 1,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

/** One queued local write. A row is only removed after the server applied it. */
@Entity(
    tableName = "outbox_mutations",
    indices = [Index("entityId"), Index("state"), Index("createdAt")],
)
data class OutboxMutationEntity(
    @PrimaryKey val mutationId: String,
    val clientId: String,
    val entity: String,
    val entityId: String,
    /** create, update or delete. */
    val op: String,
    val baseVersion: Int,
    /** Canonical API payload, encoded with explicit nulls so a cleared field stays cleared. */
    val payloadJson: String,
    val createdAt: Long,
    /** pending or conflict. */
    val state: String = STATE_PENDING,
    val serverVersion: Int? = null,
    val serverPayloadJson: String? = null,
    val conflictReason: String? = null,
    val attempts: Int = 0,
    val lastError: String? = null,
) {
    companion object {
        const val STATE_PENDING = "pending"
        const val STATE_CONFLICT = "conflict"
    }
}

/** The single sync cursor row (id = 1). */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val id: Int = 1,
    val lastSeq: Long = 0,
    val lastSyncAt: String? = null,
    val bootstrapDone: Boolean = false,
    /** Stable per-install client UUID sent with every mutation. */
    val clientId: String,
    /** Message of the last failed or offline run; null after a successful sync. */
    val lastError: String? = null,
)

// --- local-only tables (never sent through /v1/sync) -----------------------

/** One row (id = 1) with the 50/30/20 allocation settings of the local profile. */
@Entity(tableName = "planning_settings")
data class PlanningSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val needsPct: Int = 50,
    val wantsPct: Int = 30,
    val savingsPct: Int = 20,
    val expectedMonthlyIncomeMinor: Long? = null,
)

@Entity(tableName = "planned_events", indices = [Index("date"), Index("scenario")])
data class PlannedEventEntity(
    @PrimaryKey val id: String,
    val name: String,
    val date: String,
    val direction: String,
    val amountMinor: Long,
    val currency: String,
    val scenario: String = "base",
    val status: String = "planned",
    val includeInProjection: Boolean = true,
    val recurrence: String = "none",
    val accountId: String? = null,
    val categoryId: String? = null,
    val counterparty: String? = null,
    val notes: String? = null,
    val createdAt: String? = null,
)

@Entity(tableName = "reminders", indices = [Index("dueDate")])
data class ReminderEntity(
    @PrimaryKey val id: String,
    val title: String,
    val dueDate: String,
    val cadence: String = "none",
    val notes: String? = null,
    val completedAt: String? = null,
    val createdAt: String? = null,
)

@Entity(tableName = "investments")
data class InvestmentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val symbol: String? = null,
    val assetClass: String = "fund",
    val investedMinor: Long = 0,
    val currentValueMinor: Long = 0,
    val currency: String,
    val notes: String? = null,
    val createdAt: String? = null,
)

@Entity(tableName = "goal_milestones", indices = [Index("goalId")])
data class GoalMilestoneEntity(
    @PrimaryKey val id: String,
    val goalId: String,
    val name: String,
    val targetMinor: Long,
    val targetDate: String? = null,
    val createdAt: String? = null,
)

@Entity(tableName = "framework_documents")
data class FrameworkDocumentEntity(
    @PrimaryKey val id: String,
    val filename: String,
    val status: String,
    val draftJson: String,
    val warningsJson: String = "[]",
    val provider: String? = null,
    val model: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val appliedAt: String? = null,
)

@Entity(tableName = "local_ai_providers")
data class LocalAiProviderEntity(
    @PrimaryKey val id: String,
    val provider: String,
    val model: String,
    val baseUrl: String? = null,
    val enabled: Boolean = true,
    val lastUsedAt: String? = null,
    val lastError: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Entity(tableName = "local_imports")
data class LocalImportEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val filename: String,
    val mappingJson: String,
    val rowsJson: String,
    val rowsOk: Int = 0,
    val rowsError: Int = 0,
    val status: String = "previewed",
    val createdAt: String? = null,
    val committedAt: String? = null,
)

/** Learned counterparty -> category rule (local mirror of server categorization rules). */
@Entity(tableName = "category_rules", indices = [Index("categoryId"), Index("matchPattern")])
data class CategoryRuleEntity(
    @PrimaryKey val id: String,
    val matchPattern: String,
    val categoryId: String,
    val version: Int = 0,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val deletedAt: String? = null,
)

/** Marker for device-local rows already uploaded to an empty server during connect. */
@Entity(tableName = "local_upload_markers")
data class LocalUploadMarkerEntity(
    @PrimaryKey val markerKey: String,
    val uploadedAt: String,
)
