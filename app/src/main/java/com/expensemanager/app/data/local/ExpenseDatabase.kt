package com.expensemanager.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.expensemanager.app.data.local.security.DatabaseEncryptionMigrator
import com.expensemanager.app.data.local.security.DatabaseKeyProvider
import com.expensemanager.app.data.local.security.EncryptingOpenHelperFactory
import java.io.File
import com.expensemanager.app.data.local.dao.AccountDao
import com.expensemanager.app.data.local.dao.BudgetDao
import com.expensemanager.app.data.local.dao.TransactionSplitDao
import com.expensemanager.app.data.local.entity.BudgetEntity
import com.expensemanager.app.data.local.entity.TransactionSplitEntity
import com.expensemanager.app.data.local.dao.MerchantRuleDao
import com.expensemanager.app.data.local.dao.TransactionDao
import com.expensemanager.app.data.local.entity.AccountEntity
import com.expensemanager.app.data.local.entity.MerchantRuleEntity
import com.expensemanager.app.data.local.entity.TransactionEntity

@Database(
    entities = [
        TransactionEntity::class,
        AccountEntity::class,
        MerchantRuleEntity::class,
        BudgetEntity::class,
        TransactionSplitEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class ExpenseDatabase : RoomDatabase() {

    abstract fun transactionDao(): TransactionDao
    abstract fun accountDao(): AccountDao
    abstract fun merchantRuleDao(): MerchantRuleDao
    abstract fun budgetDao(): BudgetDao
    abstract fun transactionSplitDao(): TransactionSplitDao

    companion object {
        @Volatile
        private var INSTANCE: ExpenseDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN status TEXT NOT NULL DEFAULT 'COMPLETED'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN originalTransactionId TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN relatedTransactionId TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN confidence REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN classificationReason TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_status ON transactions(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_originalTransactionId ON transactions(originalTransactionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_relatedTransactionId ON transactions(relatedTransactionId)")
            }
        }

        // Adds separate credit-card limit / outstanding columns and a decoupled balance timestamp.
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN availableLimit REAL")
                db.execSQL("ALTER TABLE accounts ADD COLUMN outstandingAmount REAL")
                db.execSQL("ALTER TABLE accounts ADD COLUMN balanceTimestamp INTEGER NOT NULL DEFAULT 0")
                // Seed balanceTimestamp from lastUpdated so existing balances aren't treated as unset
                db.execSQL("UPDATE accounts SET balanceTimestamp = lastUpdated")
            }
        }

        // Adds monthly category budgets and split-transaction portions.
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `budgets` (`category` TEXT NOT NULL, `monthlyLimit` REAL NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`category`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `transaction_splits` (`id` TEXT NOT NULL, `transactionId` TEXT NOT NULL, `category` TEXT NOT NULL, `amount` REAL NOT NULL, `note` TEXT, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_splits_transactionId` ON `transaction_splits` (`transactionId`)")
            }
        }

        const val DATABASE_NAME = "expense_manager.db"
        private const val TAG = "ExpenseDatabase"

        fun getDatabase(context: Context): ExpenseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(appContext: Context): ExpenseDatabase {
            System.loadLibrary("sqlcipher")
            val dbFile = appContext.getDatabasePath(DATABASE_NAME)
            val keyProvider = DatabaseKeyProvider(appContext)

            val passphrase: String? = try {
                keyProvider.getOrCreatePassphrase()
            } catch (e: DatabaseKeyProvider.KeyUnavailableException) {
                // Keystore key was lost (e.g. device credential reset). The encrypted DB can never
                // be opened again, so start fresh and force a full SMS re-sync to rebuild it.
                Log.e(TAG, "Database key unavailable; recreating database", e)
                deleteDatabaseFiles(dbFile)
                appContext.getSharedPreferences("sms_sync_prefs", Context.MODE_PRIVATE).edit().clear().apply()
                keyProvider.reset()
                runCatching { keyProvider.getOrCreatePassphrase() }.getOrNull()
            }

            // The plaintext → encrypted migration runs lazily inside the open helper, on Room's
            // background thread, the first time the database is actually opened.
            val builder = Room.databaseBuilder(appContext, ExpenseDatabase::class.java, DATABASE_NAME)
                .addMigrations(*ALL_MIGRATIONS)
                .openHelperFactory(EncryptingOpenHelperFactory(dbFile, passphrase))
            return builder.build()
        }

        private fun deleteDatabaseFiles(dbFile: File) {
            listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        }

        val ALL_MIGRATIONS: Array<Migration> get() = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
    }
}
