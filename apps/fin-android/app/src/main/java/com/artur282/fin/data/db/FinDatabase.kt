package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The on-device ledger, schema v2.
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
    version = 2,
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

        /** v1 -> v2: persist the last sync failure for the Settings screen. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sync_state ADD COLUMN lastError TEXT")
            }
        }

        fun build(context: Context): FinDatabase =
            Room.databaseBuilder(context.applicationContext, FinDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
