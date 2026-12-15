package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The on-device ledger, schema v3.
 *
 * Seven synced mirrors plus the outbox and the sync cursor. The database file
 * is `fin.db`; it is not encrypted (A2: the device sandbox is the boundary)
 * and it never stores tokens.
 */
@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        SubscriptionEntity::class,
        BudgetEntity::class,
        GoalEntity::class,
        FxRateEntity::class,
        OutboxMutationEntity::class,
        SyncStateEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class FinDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun budgetDao(): BudgetDao
    abstract fun goalDao(): GoalDao
    abstract fun fxRateDao(): FxRateDao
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

        /** v2 -> v3: add the FX rate mirror; every existing table is untouched. */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fx_rates` (" +
                        "`id` TEXT NOT NULL, `fromCurrency` TEXT NOT NULL, " +
                        "`toCurrency` TEXT NOT NULL, `rateDate` TEXT NOT NULL, " +
                        "`rateMicros` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                        "`createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_fx_rates_deletedAt` " +
                        "ON `fx_rates` (`deletedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_fx_rates_fromCurrency_toCurrency_rateDate` " +
                        "ON `fx_rates` (`fromCurrency`, `toCurrency`, `rateDate`)",
                )
            }
        }

        fun build(context: Context): FinDatabase =
            Room.databaseBuilder(context.applicationContext, FinDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
