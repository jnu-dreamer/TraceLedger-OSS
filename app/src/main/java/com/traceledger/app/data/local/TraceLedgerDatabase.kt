package com.traceledger.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransactionEntity::class,
        CaptureTraceEntity::class,
        AccountEntity::class,
        CategoryEntity::class,
        BudgetEntity::class,
        PrivacyAuditEntity::class,
        MerchantRuleEntity::class,
        RecurringBillEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class TraceLedgerDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun captureTraceDao(): CaptureTraceDao
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun budgetDao(): BudgetDao
    abstract fun privacyAuditDao(): PrivacyAuditDao
    abstract fun merchantRuleDao(): MerchantRuleDao
    abstract fun recurringBillDao(): RecurringBillDao

    companion object {
        @Volatile
        private var INSTANCE: TraceLedgerDatabase? = null

        /**
         * 无损平滑迁移 v1 -> v2：新增本地隐私脱敏审计表，完整保留用户既有账单数据。
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `privacy_audit_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        `mode` TEXT NOT NULL,
                        `ratio_perturbed` INTEGER NOT NULL,
                        `provider` TEXT NOT NULL,
                        `sanitized_payload` TEXT NOT NULL,
                        `stripped_field_count` INTEGER NOT NULL,
                        `status` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_privacy_created_at` ON `privacy_audit_logs` (`created_at`)"
                )
            }
        }

        /**
         * 无损平滑迁移 v2 -> v3：新增商户自动归类规则表与周期固定订阅表。
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `merchant_category_rules` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `merchant_keyword` TEXT NOT NULL,
                        `category_id` INTEGER NOT NULL,
                        `hit_count` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `idx_rule_merchant_keyword` ON `merchant_category_rules` (`merchant_keyword`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recurring_bills` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `amount_cents` INTEGER NOT NULL,
                        `type` TEXT NOT NULL,
                        `category_id` INTEGER NOT NULL,
                        `account_id` INTEGER NOT NULL,
                        `day_of_month` INTEGER NOT NULL,
                        `last_posted_ym` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * 无损平滑迁移 v3 -> v4：为账单记录增加余额影响标记 affects_balance，为溯源记录增加本机原文证据 raw_evidence。
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `affects_balance` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `capture_traces` ADD COLUMN `raw_evidence` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): TraceLedgerDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TraceLedgerDatabase::class.java,
                    "traceledger.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
