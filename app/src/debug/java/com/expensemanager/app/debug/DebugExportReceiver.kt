package com.expensemanager.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.expensemanager.app.ExpenseApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug builds only. Writes every stored transaction, including the raw SMS body and the
 * classification reason, to `files/debug/classified_export.csv` (same columns as
 * scripts/export_classified_sms_csv.py), so it can be pulled with:
 *
 *   adb shell am broadcast -a com.expensemanager.app.DEBUG_EXPORT -n com.expensemanager.app/.debug.DebugExportReceiver
 *   adb exec-out run-as com.expensemanager.app cat files/debug/classified_export.csv > export.csv
 *
 * Needed because the database file itself is now encrypted.
 */
class DebugExportReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? ExpenseApplication ?: return
        val pending = goAsync()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                val rows = app.database.transactionDao().getAllTransactionsList()
                val dir = File(context.filesDir, "debug").apply { mkdirs() }
                val out = File(dir, "classified_export.csv")
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                out.bufferedWriter().use { w ->
                    w.write("Transaction_ID,Date_Time,Sender,Amount,Currency,Transaction_Type,Status,Classified_Category,Merchant_Name,Bank_Name,Account_Mask,Reference_UTR_ID,Balance_After,Classification_Reason,Confidence_Score,Raw_SMS_Body,Timestamp_Ms,Account_Id,Account_Type,Is_Excluded,Is_User_Edited,Original_Txn_Id,Related_Txn_Id\n")
                    for (t in rows.sortedBy { it.timestamp }) {
                        val fields = listOf(
                            t.id, fmt.format(Date(t.timestamp)), t.sender, "%.2f".format(Locale.US, t.amount), t.currency,
                            t.type, t.status, t.category, t.merchantName.orEmpty(), t.bankName, t.accountMask.orEmpty(),
                            t.referenceId.orEmpty(), t.balanceAfter?.let { "%.2f".format(Locale.US, it) }.orEmpty(),
                            t.classificationReason.orEmpty(), "%.2f".format(Locale.US, t.confidence), t.rawBody.orEmpty(),
                            t.timestamp.toString(), t.accountId, t.accountType, t.isExcludedFromBudget.toString(),
                            t.isUserEdited.toString(), t.originalTransactionId.orEmpty(), t.relatedTransactionId.orEmpty()
                        )
                        w.write(fields.joinToString(",") { csv(it) })
                        w.write("\n")
                    }
                }
                File(dir, "rules.csv").bufferedWriter().use { w ->
                    w.write("Merchant_Pattern,Category\n")
                    app.database.merchantRuleDao().getAllRulesSnapshot().forEach { r ->
                        w.write(csv(r.merchantPattern) + "," + csv(r.category) + "\n")
                    }
                }
                Log.i(TAG, "Exported ${rows.size} transactions to ${out.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "Debug export failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun csv(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""

    private companion object {
        const val TAG = "DebugExport"
    }
}
