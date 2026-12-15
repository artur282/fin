package com.artur282.fin.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// Reads expose Flows so the UI follows the database, not the network. Every
// list query filters soft-deleted rows; the tombstone stays on disk so a pull
// can keep the same id and version without resurrecting it.

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE, id")
    fun observeActive(): Flow<List<AccountEntity>>

    /** Local balances order (S4): created_at, id. */
    @Query("SELECT * FROM accounts WHERE deletedAt IS NULL ORDER BY createdAt, id")
    suspend fun listActive(): List<AccountEntity>

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun count(): Int

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<AccountEntity>)

    @Query("UPDATE accounts SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM accounts")
    suspend fun deleteAll()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE, id")
    fun observeActive(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE, id")
    suspend fun listActive(): List<CategoryEntity>

    /** Tombstones included: the report names a category the transaction still points at. */
    @Query("SELECT * FROM categories")
    suspend fun listAll(): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun count(): Int

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun get(id: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: CategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<CategoryEntity>)

    @Query("UPDATE categories SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()
}

@Dao
interface TransactionDao {
    @Query(
        "SELECT * FROM transactions WHERE deletedAt IS NULL " +
            "ORDER BY date DESC, createdAt DESC, id DESC",
    )
    fun observeActive(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL")
    suspend fun listActive(): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun count(): Int

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun get(id: String): TransactionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<TransactionEntity>)

    @Query("UPDATE transactions SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()
}

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions WHERE deletedAt IS NULL ORDER BY nextRenewal, id")
    fun observeActive(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions WHERE deletedAt IS NULL ORDER BY nextRenewal, id")
    suspend fun listActive(): List<SubscriptionEntity>

    @Query("SELECT COUNT(*) FROM subscriptions")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: SubscriptionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<SubscriptionEntity>)

    @Query("UPDATE subscriptions SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM subscriptions")
    suspend fun deleteAll()
}

@Dao
interface BudgetDao {
    @Query("SELECT * FROM budgets WHERE deletedAt IS NULL ORDER BY period, id")
    fun observeActive(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets WHERE deletedAt IS NULL ORDER BY createdAt, id")
    suspend fun listActive(): List<BudgetEntity>

    @Query("SELECT COUNT(*) FROM budgets")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: BudgetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<BudgetEntity>)

    @Query("UPDATE budgets SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM budgets WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM budgets")
    suspend fun deleteAll()
}

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals WHERE deletedAt IS NULL ORDER BY targetDate, id")
    fun observeActive(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals WHERE deletedAt IS NULL")
    suspend fun listActive(): List<GoalEntity>

    @Query("SELECT COUNT(*) FROM goals")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: GoalEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<GoalEntity>)

    @Query("UPDATE goals SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM goals WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM goals")
    suspend fun deleteAll()
}

@Dao
interface FxRateDao {
    @Query("SELECT * FROM fx_rates WHERE deletedAt IS NULL ORDER BY createdAt, id")
    fun observeActive(): Flow<List<FxRateEntity>>

    @Query("SELECT * FROM fx_rates WHERE deletedAt IS NULL ORDER BY createdAt, id")
    suspend fun listActive(): List<FxRateEntity>

    @Query("SELECT COUNT(*) FROM fx_rates")
    suspend fun count(): Int

    @Query("SELECT * FROM fx_rates WHERE id = :id")
    suspend fun get(id: String): FxRateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: FxRateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<FxRateEntity>)

    @Query("UPDATE fx_rates SET version = :version WHERE id = :id")
    suspend fun setVersion(id: String, version: Int)

    @Query("DELETE FROM fx_rates WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM fx_rates")
    suspend fun deleteAll()
}

@Dao
interface OutboxDao {
    @Query(
        "SELECT * FROM outbox_mutations WHERE state = 'pending' " +
            "ORDER BY createdAt ASC, mutationId ASC LIMIT :limit",
    )
    suspend fun pending(limit: Int): List<OutboxMutationEntity>

    @Query("SELECT * FROM outbox_mutations WHERE entityId = :entityId ORDER BY createdAt ASC")
    suspend fun forEntity(entityId: String): List<OutboxMutationEntity>

    @Query("SELECT * FROM outbox_mutations WHERE entityId = :entityId AND state = 'pending' ORDER BY createdAt ASC")
    suspend fun pendingForEntity(entityId: String): List<OutboxMutationEntity>

    @Query("SELECT * FROM outbox_mutations WHERE mutationId = :mutationId")
    suspend fun get(mutationId: String): OutboxMutationEntity?

    @Query("SELECT * FROM outbox_mutations WHERE entity = 'transaction' ORDER BY createdAt ASC")
    fun observeForTransactions(): Flow<List<OutboxMutationEntity>>

    @Query("SELECT * FROM outbox_mutations WHERE entity = 'account' ORDER BY createdAt ASC")
    fun observeForAccounts(): Flow<List<OutboxMutationEntity>>

    @Query("SELECT * FROM outbox_mutations WHERE entity = 'fx_rate' ORDER BY createdAt ASC")
    fun observeForFxRates(): Flow<List<OutboxMutationEntity>>

    @Query("SELECT * FROM outbox_mutations WHERE state = 'conflict' ORDER BY createdAt ASC")
    fun observeConflicts(): Flow<List<OutboxMutationEntity>>

    @Query("SELECT COUNT(*) FROM outbox_mutations WHERE state = 'pending'")
    fun observePendingCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: OutboxMutationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<OutboxMutationEntity>)

    @Query("DELETE FROM outbox_mutations WHERE mutationId = :mutationId")
    suspend fun delete(mutationId: String)

    @Query("DELETE FROM outbox_mutations WHERE entityId = :entityId")
    suspend fun deleteForEntity(entityId: String)

    @Query("DELETE FROM outbox_mutations")
    suspend fun deleteAll()
}

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE id = 1")
    fun observe(): Flow<SyncStateEntity?>

    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun get(): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfMissing(row: SyncStateEntity)

    @Query("UPDATE sync_state SET lastSeq = :seq WHERE id = 1")
    suspend fun setLastSeq(seq: Long)

    @Query("UPDATE sync_state SET bootstrapDone = 1, lastSeq = :seq WHERE id = 1")
    suspend fun markBootstrapDone(seq: Long)

    @Query("UPDATE sync_state SET lastSyncAt = :at WHERE id = 1")
    suspend fun setLastSyncAt(at: String)

    @Query("UPDATE sync_state SET lastError = :message WHERE id = 1")
    suspend fun setLastError(message: String?)

    /**
     * A restored ledger has no server origin: the next sync must bootstrap and
     * pull from the beginning. The client UUID stays, because it identifies the
     * install, not the data.
     */
    @Query(
        "UPDATE sync_state SET lastSeq = 0, lastSyncAt = NULL, bootstrapDone = 0, " +
            "lastError = NULL WHERE id = 1",
    )
    suspend fun resetCursor()

    @Query("DELETE FROM sync_state")
    suspend fun deleteAll()
}
