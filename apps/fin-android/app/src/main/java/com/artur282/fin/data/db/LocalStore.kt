package com.artur282.fin.data.db

import androidx.room.withTransaction
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.CategoryDto
import com.artur282.fin.data.api.ChangeDto
import com.artur282.fin.data.api.FxRateDto
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.TransactionDto
import com.artur282.fin.data.sync.PendingMutation
import com.artur282.fin.data.sync.SyncStore
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * The Room implementation of local storage: the seven sync mirrors, the outbox
 * and the cursor. Every mutation of more than one row runs in one Room
 * transaction, so a crash cannot leave a half-applied page or batch.
 */
class LocalStore(private val db: FinDatabase) : SyncStore {

    private val accounts = db.accountDao()
    private val categories = db.categoryDao()
    private val transactions = db.transactionDao()
    private val subscriptions = db.subscriptionDao()
    private val budgets = db.budgetDao()
    private val goals = db.goalDao()
    private val fxRates = db.fxRateDao()
    private val outbox = db.outboxDao()
    private val syncState = db.syncStateDao()
    private val planningSettings = db.planningSettingsDao()
    private val plannedEvents = db.plannedEventDao()
    private val reminders = db.reminderDao()
    private val investments = db.investmentDao()
    private val milestones = db.goalMilestoneDao()
    private val frameworkDocuments = db.frameworkDocumentDao()
    private val localAiProviders = db.localAiProviderDao()
    private val localImports = db.localImportDao()
    private val categoryRules = db.categoryRuleDao()
    private val uploadMarkers = db.localUploadMarkerDao()

    // --- SyncStore --------------------------------------------------------

    override suspend fun bootstrapDone(): Boolean = syncState.get()?.bootstrapDone ?: false

    override suspend fun lastSeq(): Long = syncState.get()?.lastSeq ?: 0

    override suspend fun replaceFromBootstrap(snapshot: BootstrapDto) {
        db.withTransaction {
            ensureState()
            // Bootstrap happens before any local write is possible (the form
            // needs server accounts), so a clean replace is safe.
            outbox.deleteAll()
            accounts.deleteAll()
            categories.deleteAll()
            transactions.deleteAll()
            subscriptions.deleteAll()
            budgets.deleteAll()
            goals.deleteAll()
            fxRates.deleteAll()

            accounts.upsertAll(snapshot.accounts.map { it.toEntity() })
            categories.upsertAll(snapshot.categories.map { it.toEntity() })
            transactions.upsertAll(snapshot.transactions.map { it.toEntity() })
            subscriptions.upsertAll(snapshot.subscriptions.map { it.toEntity() })
            budgets.upsertAll(snapshot.budgets.map { it.toEntity() })
            goals.upsertAll(snapshot.goals.map { it.toEntity() })
            fxRates.upsertAll(snapshot.fxRates.map { it.toEntity() })
            syncState.markBootstrapDone(snapshot.lastSeq)
        }
    }

    override suspend fun pendingMutations(limit: Int): List<PendingMutation> =
        outbox.pending(limit).map {
            PendingMutation(
                mutationId = it.mutationId,
                clientId = it.clientId,
                entity = it.entity,
                entityId = it.entityId,
                op = it.op,
                baseVersion = it.baseVersion,
                payloadJson = it.payloadJson,
            )
        }

    override suspend fun applyPushResult(response: PushResponseDto) {
        db.withTransaction {
            response.applied.forEach { applied ->
                val row = outbox.get(applied.mutationId) ?: return@forEach
                setVersion(row.entity, row.entityId, applied.version)
                outbox.delete(applied.mutationId)
            }
            response.conflicts.forEach { conflict ->
                val row = outbox.get(conflict.mutationId) ?: return@forEach
                outbox.upsert(
                    row.copy(
                        state = OutboxMutationEntity.STATE_CONFLICT,
                        serverVersion = conflict.serverVersion,
                        serverPayloadJson = conflict.serverPayload?.toString(),
                        conflictReason = conflict.reason,
                        lastError = conflict.reason,
                    ),
                )
            }
        }
    }

    override suspend fun applyPullPage(changes: List<ChangeDto>, nextSeq: Long) {
        db.withTransaction {
            ensureState()
            changes.forEach { change -> PayloadMapping.apply(change.entity, change.payload, db) }
            // The cursor moves last, inside the same transaction: a failure
            // above rolls it back with the page.
            syncState.setLastSeq(nextSeq)
        }
    }

    override suspend fun markSyncCompleted(at: String) {
        db.withTransaction {
            ensureState()
            syncState.setLastSyncAt(at)
        }
    }

    // --- flows for the UI -------------------------------------------------

    fun observeSyncState(): Flow<SyncStateEntity?> = syncState.observe()

    /** Persists the last failure message (null clears it). Creates the cursor row if needed. */
    suspend fun setLastSyncError(message: String?) {
        ensureState()
        syncState.setLastError(message)
    }
    fun observePendingCount(): Flow<Int> = outbox.observePendingCount()
    fun observeConflicts(): Flow<List<OutboxMutationEntity>> = outbox.observeConflicts()
    fun observeTransactionOutbox(): Flow<List<OutboxMutationEntity>> =
        outbox.observeForTransactions()
    fun observeAccountOutbox(): Flow<List<OutboxMutationEntity>> = outbox.observeForAccounts()
    fun observeFxRateOutbox(): Flow<List<OutboxMutationEntity>> = outbox.observeForFxRates()

    fun observeAccounts(): Flow<List<AccountEntity>> = accounts.observeActive()
    fun observeFxRates(): Flow<List<FxRateEntity>> = fxRates.observeActive()
    fun observeCategories(): Flow<List<CategoryEntity>> = categories.observeActive()
    fun observeTransactions(): Flow<List<TransactionEntity>> = transactions.observeActive()

    // --- local-mode reads (S4-S6) ----------------------------------------

    suspend fun allAccounts(): List<AccountEntity> = accounts.listActive()

    suspend fun activeCategories(): List<CategoryEntity> = categories.listActive()

    /** Every category row, tombstones included, for report name lookups. */
    suspend fun allCategories(): List<CategoryEntity> = categories.listAll()

    suspend fun allTransactions(): List<TransactionEntity> = transactions.listActive()

    suspend fun allSubscriptions(): List<SubscriptionEntity> = subscriptions.listActive()

    suspend fun allBudgets(): List<BudgetEntity> = budgets.listActive()

    suspend fun allGoals(): List<GoalEntity> = goals.listActive()

    suspend fun allFxRates(): List<FxRateEntity> = fxRates.listActive()

    suspend fun category(id: String): CategoryEntity? = categories.get(id)

    suspend fun budget(id: String): BudgetEntity? = budgets.get(id)

    suspend fun goal(id: String): GoalEntity? = goals.get(id)

    suspend fun subscription(id: String): SubscriptionEntity? = subscriptions.get(id)

    suspend fun putBudget(row: BudgetEntity) = budgets.upsert(row)

    suspend fun putGoal(row: GoalEntity) = goals.upsert(row)

    suspend fun putSubscription(row: SubscriptionEntity) = subscriptions.upsert(row)

    suspend fun deleteCategory(id: String) = categories.delete(id)

    suspend fun deleteBudget(id: String) = budgets.delete(id)

    suspend fun deleteGoal(id: String) = goals.delete(id)

    suspend fun deleteSubscription(id: String) = subscriptions.delete(id)

    // --- local-only reads/writes (device profile, never synced) --------------

    suspend fun planningSettings(): PlanningSettingsEntity =
        planningSettings.get() ?: PlanningSettingsEntity()

    suspend fun putPlanningSettings(row: PlanningSettingsEntity) = planningSettings.upsert(row)

    suspend fun allPlannedEvents(): List<PlannedEventEntity> = plannedEvents.listAll()

    suspend fun plannedEvent(id: String): PlannedEventEntity? = plannedEvents.get(id)

    suspend fun putPlannedEvent(row: PlannedEventEntity) = plannedEvents.upsert(row)

    suspend fun deletePlannedEvent(id: String) = plannedEvents.delete(id)

    suspend fun allReminders(): List<ReminderEntity> = reminders.listAll()

    suspend fun reminder(id: String): ReminderEntity? = reminders.get(id)

    suspend fun putReminder(row: ReminderEntity) = reminders.upsert(row)

    suspend fun deleteReminder(id: String) = reminders.delete(id)

    suspend fun allInvestments(): List<InvestmentEntity> = investments.listAll()

    suspend fun investment(id: String): InvestmentEntity? = investments.get(id)

    suspend fun putInvestment(row: InvestmentEntity) = investments.upsert(row)

    suspend fun deleteInvestment(id: String) = investments.delete(id)

    suspend fun allMilestones(): List<GoalMilestoneEntity> = milestones.listAll()

    suspend fun milestonesForGoal(goalId: String): List<GoalMilestoneEntity> =
        milestones.listForGoal(goalId)

    suspend fun milestone(id: String): GoalMilestoneEntity? = milestones.get(id)

    suspend fun deleteMilestone(id: String) = milestones.delete(id)

    suspend fun putMilestones(rows: List<GoalMilestoneEntity>) = milestones.upsertAll(rows)

    suspend fun allCategoryRules(): List<CategoryRuleEntity> = categoryRules.listActive()

    suspend fun categoryRuleByPattern(pattern: String): CategoryRuleEntity? =
        categoryRules.activeByPattern(pattern)

    suspend fun categoryRule(id: String): CategoryRuleEntity? = categoryRules.get(id)

    suspend fun putCategoryRule(row: CategoryRuleEntity) = categoryRules.upsert(row)

    suspend fun uploadMarker(key: String): String? = uploadMarkers.get(key)

    suspend fun uploadMarkerKeys(): Set<String> = uploadMarkers.keys().toSet()

    suspend fun putUploadMarker(key: String, at: String) =
        uploadMarkers.upsert(LocalUploadMarkerEntity(key, at))

    /** Clears device-local feature tables after a successful upload on connect. */
    suspend fun clearDeviceLocalData() {
        db.withTransaction {
            planningSettings.deleteAll()
            plannedEvents.deleteAll()
            reminders.deleteAll()
            investments.deleteAll()
            milestones.deleteAll()
            frameworkDocuments.deleteAll()
            localAiProviders.deleteAll()
            localImports.deleteAll()
            categoryRules.deleteAll()
            uploadMarkers.deleteAll()
        }
    }

    suspend fun latestFrameworkDocument(): FrameworkDocumentEntity? = frameworkDocuments.latest()

    suspend fun frameworkDocument(id: String): FrameworkDocumentEntity? = frameworkDocuments.get(id)

    suspend fun putFrameworkDocument(row: FrameworkDocumentEntity) = frameworkDocuments.upsert(row)

    suspend fun allLocalAiProviders(): List<LocalAiProviderEntity> = localAiProviders.listAll()

    suspend fun localAiProvider(id: String): LocalAiProviderEntity? = localAiProviders.get(id)

    suspend fun putLocalAiProvider(row: LocalAiProviderEntity) = localAiProviders.upsert(row)

    suspend fun deleteLocalAiProvider(id: String) = localAiProviders.delete(id)

    suspend fun localImport(id: String): LocalImportEntity? = localImports.get(id)

    suspend fun putLocalImport(row: LocalImportEntity) = localImports.upsert(row)

    /**
     * True when none of the seven mirrors has a row, tombstones included. Local
     * seeding (S3) only ever runs on an empty ledger.
     */
    suspend fun ledgerIsEmpty(): Boolean =
        accounts.count() == 0 &&
            categories.count() == 0 &&
            transactions.count() == 0 &&
            subscriptions.count() == 0 &&
            budgets.count() == 0 &&
            goals.count() == 0 &&
            fxRates.count() == 0

    // --- backup restore (S4) ---------------------------------------------

    /**
     * Replaces all seven mirrors, the outbox and the cursor in one transaction.
     *
     * The caller validated the document; the identity guard stays here because
     * an upsert of a repeated id would silently REPLACE a row and lose one
     * entity instead of failing loudly. Any failure rolls the whole replace
     * back, so the previous ledger, outbox and cursor survive.
     */
    suspend fun replaceLedger(replacement: LedgerReplacement) {
        db.withTransaction {
            ensureState()

            // Children first: the tables carry no foreign keys today, but a
            // later constraint must not block the destructive delete.
            fxRates.deleteAll()
            goals.deleteAll()
            budgets.deleteAll()
            subscriptions.deleteAll()
            transactions.deleteAll()
            categories.deleteAll()
            accounts.deleteAll()
            outbox.deleteAll()
            syncState.resetCursor()

            // Identity is checked as each row is written: an upsert of a
            // repeated id would silently REPLACE a row and lose one entity.
            // The transaction turns that refusal into a full rollback.
            val seen = HashSet<String>()
            replacement.accounts.forEach { row ->
                claim(seen, row.id)
                accounts.upsert(row)
            }
            replacement.categories.forEach { row ->
                claim(seen, row.id)
                categories.upsert(row)
            }
            replacement.transactions.forEach { row ->
                claim(seen, row.id)
                transactions.upsert(row)
            }
            replacement.subscriptions.forEach { row ->
                claim(seen, row.id)
                subscriptions.upsert(row)
            }
            replacement.budgets.forEach { row ->
                claim(seen, row.id)
                budgets.upsert(row)
            }
            replacement.goals.forEach { row ->
                claim(seen, row.id)
                goals.upsert(row)
            }
            replacement.fxRates.forEach { row ->
                claim(seen, row.id)
                fxRates.upsert(row)
            }
            outbox.upsertAll(replacement.outbox)
        }
    }

    private fun claim(seen: MutableSet<String>, id: String) {
        require(seen.add(id)) { "The backup repeats the id $id" }
    }

    // --- write primitives used by MovesRepository ------------------------

    suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    suspend fun clientId(): String = ensureState().clientId

    suspend fun account(id: String): AccountEntity? = accounts.get(id)

    suspend fun transaction(id: String): TransactionEntity? = transactions.get(id)

    suspend fun upsertTransaction(row: TransactionEntity) = transactions.upsert(row)

    suspend fun putAccount(row: AccountEntity) = accounts.upsert(row)

    suspend fun putCategory(row: CategoryEntity) = categories.upsert(row)

    suspend fun fxRate(id: String): FxRateEntity? = fxRates.get(id)

    suspend fun upsertFxRate(row: FxRateEntity) = fxRates.upsert(row)

    suspend fun deleteFxRate(id: String) = fxRates.delete(id)

    suspend fun deleteTransaction(id: String) = transactions.delete(id)

    suspend fun outboxForEntity(entityId: String): List<OutboxMutationEntity> =
        outbox.forEntity(entityId)

    suspend fun putOutbox(row: OutboxMutationEntity) = outbox.upsert(row)

    suspend fun deleteOutbox(mutationId: String) = outbox.delete(mutationId)

    suspend fun deleteOutboxForEntity(entityId: String) = outbox.deleteForEntity(entityId)

    /**
     * Marks the mirror as matching the server after a local upload (S10), so
     * the next [com.artur282.fin.data.sync.SyncEngine] run pulls instead of
     * replacing the rows with a bootstrap snapshot.
     */
    suspend fun markBootstrapComplete(seq: Long) {
        db.withTransaction {
            ensureState()
            syncState.markBootstrapDone(seq)
        }
    }

    // --- conflict resolution ---------------------------------------------

    /** Use server: replace the local row with server_payload, or drop it, then remove the mutation. */
    suspend fun useServer(mutationId: String) {
        db.withTransaction {
            val row = outbox.get(mutationId) ?: return@withTransaction
            val payload = row.serverPayloadJson
            if (payload != null) {
                PayloadMapping.apply(
                    row.entity,
                    Json.parseToJsonElement(payload).jsonObject,
                    db,
                )
            } else {
                deleteRow(row.entity, row.entityId)
            }
            outbox.delete(mutationId)
        }
    }

    /**
     * Retry: rebase on the server version, keep the local payload and put the
     * mutation back in the pending queue. Nothing is merged.
     */
    suspend fun retryConflict(mutationId: String) {
        db.withTransaction {
            val row = outbox.get(mutationId) ?: return@withTransaction
            // A create whose id already exists cannot be retried as a create:
            // re-apply the local payload as an update of the server row. The
            // transaction update schema forbids `source`, so drop it.
            val rebasedOp =
                if (row.op == "create" && row.serverVersion != null) "update" else row.op
            val payload =
                if (rebasedOp != row.op) withoutSource(row.payloadJson) else row.payloadJson
            outbox.upsert(
                row.copy(
                    op = rebasedOp,
                    payloadJson = payload,
                    state = OutboxMutationEntity.STATE_PENDING,
                    baseVersion = row.serverVersion ?: row.baseVersion,
                    serverVersion = null,
                    serverPayloadJson = null,
                    conflictReason = null,
                    attempts = row.attempts + 1,
                    lastError = null,
                ),
            )
        }
    }

    /** Drops every local row and the cursor; called when the session ends. */
    suspend fun clearAll() {
        db.withTransaction {
            outbox.deleteAll()
            accounts.deleteAll()
            categories.deleteAll()
            transactions.deleteAll()
            subscriptions.deleteAll()
            budgets.deleteAll()
            goals.deleteAll()
            fxRates.deleteAll()
            planningSettings.deleteAll()
            plannedEvents.deleteAll()
            reminders.deleteAll()
            investments.deleteAll()
            milestones.deleteAll()
            frameworkDocuments.deleteAll()
            localAiProviders.deleteAll()
            localImports.deleteAll()
            categoryRules.deleteAll()
            uploadMarkers.deleteAll()
            syncState.deleteAll()
        }
    }

    private suspend fun ensureState(): SyncStateEntity {
        syncState.get()?.let { return it }
        syncState.insertIfMissing(SyncStateEntity(clientId = UUID.randomUUID().toString()))
        return syncState.get() ?: error("sync_state row missing")
    }

    private fun withoutSource(payloadJson: String): String {
        val payload = Json.parseToJsonElement(payloadJson).jsonObject
        return JsonObject(payload.filterKeys { it != "source" }).toString()
    }

    private suspend fun setVersion(entity: String, id: String, version: Int) {
        when (entity) {
            "account" -> accounts.setVersion(id, version)
            "category" -> categories.setVersion(id, version)
            "transaction" -> transactions.setVersion(id, version)
            "subscription" -> subscriptions.setVersion(id, version)
            "budget" -> budgets.setVersion(id, version)
            "goal" -> goals.setVersion(id, version)
            "fx_rate" -> fxRates.setVersion(id, version)
            else -> error("unknown entity: $entity")
        }
    }

    private suspend fun deleteRow(entity: String, id: String) {
        when (entity) {
            "account" -> accounts.delete(id)
            "category" -> categories.delete(id)
            "transaction" -> transactions.delete(id)
            "subscription" -> subscriptions.delete(id)
            "budget" -> budgets.delete(id)
            "goal" -> goals.delete(id)
            "fx_rate" -> fxRates.delete(id)
            else -> error("unknown entity: $entity")
        }
    }
}

/**
 * Everything a backup restore writes, in one transaction: the seven mirrors plus
 * the creates that upload them to a later empty server.
 */
class LedgerReplacement(
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val transactions: List<TransactionEntity>,
    val subscriptions: List<SubscriptionEntity>,
    val budgets: List<BudgetEntity>,
    val goals: List<GoalEntity>,
    val outbox: List<OutboxMutationEntity>,
    val fxRates: List<FxRateEntity> = emptyList(),
)

private fun AccountDto.toEntity() = AccountEntity(
    id = id,
    name = name,
    type = type,
    currency = currency,
    institution = institution,
    openingBalanceMinor = openingBalanceMinor,
    archivedAt = archivedAt,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun CategoryDto.toEntity() = CategoryEntity(
    id = id,
    parentId = parentId,
    name = name,
    kind = kind,
    color = color,
    bucket = bucket,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun TransactionDto.toEntity() = TransactionEntity(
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

private fun SubscriptionDto.toEntity() = SubscriptionEntity(
    id = id,
    merchant = merchant,
    amountMinor = amountMinor,
    currency = currency,
    cadence = cadence,
    nextRenewal = nextRenewal,
    status = status,
    confidence = confidence,
    direction = direction,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun BudgetDto.toEntity() = BudgetEntity(
    id = id,
    categoryId = categoryId,
    period = period,
    amountMinor = amountMinor,
    currency = currency,
    rollover = rollover,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun GoalDto.toEntity() = GoalEntity(
    id = id,
    name = name,
    targetMinor = targetMinor,
    currency = currency,
    targetDate = targetDate,
    accountId = accountId,
    priority = priority,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun FxRateDto.toEntity() = FxRateEntity(
    id = id,
    fromCurrency = fromCurrency,
    toCurrency = toCurrency,
    rateDate = rateDate,
    rateMicros = rateMicros,
    source = source,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)
