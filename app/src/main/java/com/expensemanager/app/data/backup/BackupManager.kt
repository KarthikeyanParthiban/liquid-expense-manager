package com.expensemanager.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.expensemanager.app.data.local.ExpenseDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Writes and restores encrypted backups through Storage Access Framework URIs. */
class BackupManager(
    private val context: Context,
    private val database: ExpenseDatabase
) {

    data class Summary(val transactions: Int, val accounts: Int, val rules: Int, val budgets: Int)

    suspend fun export(target: Uri, passphrase: CharArray): Summary = withContext(Dispatchers.IO) {
        val data = database.withTransaction {
            BackupData(
                createdAt = System.currentTimeMillis(),
                transactions = database.transactionDao().getAllTransactionsList(),
                accounts = database.accountDao().getAllRawAccounts(),
                merchantRules = database.merchantRuleDao().getAllRulesSnapshot(),
                budgets = database.budgetDao().getAllSnapshot(),
                splits = database.transactionSplitDao().getAllSnapshot()
            )
        }
        val bytes = BackupCodec.encrypt(data, passphrase)
        context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
            ?: throw BackupException("Could not open the chosen file for writing")
        data.summary()
    }

    /** Replaces all current data with the backup's contents. */
    suspend fun restore(source: Uri, passphrase: CharArray): Summary = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() }
            ?: throw BackupException("Could not open the chosen file")
        val data = BackupCodec.decrypt(bytes, passphrase)

        database.withTransaction {
            database.transactionSplitDao().clearAll()
            database.transactionDao().clearAll()
            database.accountDao().clearAll()
            database.merchantRuleDao().clearAll()
            database.budgetDao().clearAll()

            database.transactionDao().insertAll(data.transactions)
            database.accountDao().insertAll(data.accounts)
            data.merchantRules.forEach { database.merchantRuleDao().insert(it) }
            database.budgetDao().insertAll(data.budgets)
            database.transactionSplitDao().insertAll(data.splits)
        }
        data.summary()
    }

    private fun BackupData.summary() = Summary(transactions.size, accounts.size, merchantRules.size, budgets.size)
}
