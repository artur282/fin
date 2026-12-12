package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * The on-device ledger, schema v1.
 *
 * Six synced mirrors plus the outbox and the sync cursor. The database file is
 * `fin.db`; it is not encrypted (A2: the device sandbox is the boundary) and
 * it never stores tokens.
 */
@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        SubscriptionEntity::class,
        BudgetEntity::class,
        GoalEntity::class,
        OutboxMutationEntity::class,
        SyncStateEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class FinDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun budgetDao(): BudgetDao
    abstract fun goalDao(): GoalDao
    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao

    companion object {
        const val NAME = "fin.db"

        fun build(context: Context): FinDatabase =
            Room.databaseBuilder(context.applicationContext, FinDatabase::class.java, NAME)
                .build()
    }
}
