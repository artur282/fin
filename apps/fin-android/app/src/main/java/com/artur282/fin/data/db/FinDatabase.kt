package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * The on-device ledger, schema v3.
 *
 * Seven synced mirrors plus the outbox and the sync cursor. The database file
 * is `fin.db`; it is encrypted at rest with SQLCipher using a random 32-byte
 * passphrase wrapped by the Android Keystore (see [DatabaseKeyStore] and
 * [DatabaseEncryption]). It never stores tokens.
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
        PlanningSettingsEntity::class,
        PlannedEventEntity::class,
        ReminderEntity::class,
        InvestmentEntity::class,
        GoalMilestoneEntity::class,
        FrameworkDocumentEntity::class,
        LocalAiProviderEntity::class,
        LocalImportEntity::class,
        CategoryRuleEntity::class,
        LocalUploadMarkerEntity::class,
    ],
    version = 5,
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
    abstract fun planningSettingsDao(): PlanningSettingsDao
    abstract fun plannedEventDao(): PlannedEventDao
    abstract fun reminderDao(): ReminderDao
    abstract fun investmentDao(): InvestmentDao
    abstract fun goalMilestoneDao(): GoalMilestoneDao
    abstract fun frameworkDocumentDao(): FrameworkDocumentDao
    abstract fun localAiProviderDao(): LocalAiProviderDao
    abstract fun localImportDao(): LocalImportDao
    abstract fun categoryRuleDao(): CategoryRuleDao
    abstract fun localUploadMarkerDao(): LocalUploadMarkerDao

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

        /**
         * v3 -> v4: current API mirror fields (category bucket, subscription
         * direction, goal priority, transaction transfer_id, FX rate source)
         * plus the device-only planning, framework, AI provider and import
         * tables. Existing rows keep their data and take the API defaults.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE categories ADD COLUMN bucket TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN transferId TEXT")
                db.execSQL(
                    "ALTER TABLE subscriptions ADD COLUMN direction TEXT NOT NULL DEFAULT 'expense'",
                )
                db.execSQL("ALTER TABLE goals ADD COLUMN priority INTEGER NOT NULL DEFAULT 100")
                db.execSQL("ALTER TABLE fx_rates ADD COLUMN source TEXT NOT NULL DEFAULT 'manual'")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `planning_settings` (" +
                        "`id` INTEGER NOT NULL, `needsPct` INTEGER NOT NULL, " +
                        "`wantsPct` INTEGER NOT NULL, `savingsPct` INTEGER NOT NULL, " +
                        "`expectedMonthlyIncomeMinor` INTEGER, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `planned_events` (" +
                        "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `date` TEXT NOT NULL, " +
                        "`direction` TEXT NOT NULL, `amountMinor` INTEGER NOT NULL, " +
                        "`currency` TEXT NOT NULL, `scenario` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, `includeInProjection` INTEGER NOT NULL, " +
                        "`recurrence` TEXT NOT NULL, `accountId` TEXT, `categoryId` TEXT, " +
                        "`counterparty` TEXT, `notes` TEXT, `createdAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_planned_events_date` " +
                        "ON `planned_events` (`date`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_planned_events_scenario` " +
                        "ON `planned_events` (`scenario`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `reminders` (" +
                        "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `dueDate` TEXT NOT NULL, " +
                        "`cadence` TEXT NOT NULL, `notes` TEXT, `completedAt` TEXT, " +
                        "`createdAt` TEXT, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reminders_dueDate` " +
                        "ON `reminders` (`dueDate`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `investments` (" +
                        "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `symbol` TEXT, " +
                        "`assetClass` TEXT NOT NULL, `investedMinor` INTEGER NOT NULL, " +
                        "`currentValueMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, " +
                        "`notes` TEXT, `createdAt` TEXT, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `goal_milestones` (" +
                        "`id` TEXT NOT NULL, `goalId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`targetMinor` INTEGER NOT NULL, `targetDate` TEXT, `createdAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_goal_milestones_goalId` " +
                        "ON `goal_milestones` (`goalId`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `framework_documents` (" +
                        "`id` TEXT NOT NULL, `filename` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                        "`draftJson` TEXT NOT NULL, `warningsJson` TEXT NOT NULL, " +
                        "`provider` TEXT, `model` TEXT, `createdAt` TEXT, `updatedAt` TEXT, " +
                        "`appliedAt` TEXT, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `local_ai_providers` (" +
                        "`id` TEXT NOT NULL, `provider` TEXT NOT NULL, `model` TEXT NOT NULL, " +
                        "`baseUrl` TEXT, `enabled` INTEGER NOT NULL, `lastUsedAt` TEXT, " +
                        "`lastError` TEXT, `createdAt` TEXT, `updatedAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `local_imports` (" +
                        "`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `filename` TEXT NOT NULL, " +
                        "`mappingJson` TEXT NOT NULL, `rowsJson` TEXT NOT NULL, " +
                        "`rowsOk` INTEGER NOT NULL, `rowsError` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, `createdAt` TEXT, `committedAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
            }
        }

        /** v4 -> v5: device-local learned categorization rules. */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `category_rules` (" +
                        "`id` TEXT NOT NULL, `matchPattern` TEXT NOT NULL, " +
                        "`categoryId` TEXT NOT NULL, `version` INTEGER NOT NULL, " +
                        "`createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_category_rules_categoryId` " +
                        "ON `category_rules` (`categoryId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_category_rules_matchPattern` " +
                        "ON `category_rules` (`matchPattern`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `local_upload_markers` (" +
                        "`markerKey` TEXT NOT NULL, `uploadedAt` TEXT NOT NULL, " +
                        "PRIMARY KEY(`markerKey`))",
                )
            }
        }

        fun build(context: Context): FinDatabase =
            build(context, DatabaseKeyStore(context))

        /**
         * Same production path with an injected key store, so the instrumented
         * migration test can run with a deterministic wrapped key.
         */
        fun build(context: Context, keyStore: DatabaseKeyStore): FinDatabase {
            val appContext = context.applicationContext
            val passphraseBytes = DatabaseEncryption.prepare(appContext, keyStore)
            return Room.databaseBuilder(appContext, FinDatabase::class.java, NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphraseBytes))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
        }
    }
}
