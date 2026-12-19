package com.expensemanager.app.replay

import com.expensemanager.app.ml.OnDeviceMerchantClassifier
import com.expensemanager.app.parser.TransactionReparser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Opt-in replay of real exported messages through the current parsers. Skipped unless
 * LQD_REPLAY_CSV points to a file from the debug export (DebugExportReceiver). Real SMS data
 * never belongs in the repository; keep the CSV outside it.
 *
 *   LQD_REPLAY_CSV=/path/export.csv LQD_REPLAY_OUT=/path/replay.csv ./gradlew testDebugUnitTest --tests '*RealSmsReplayTest*'
 */
class RealSmsReplayTest {

    @Test
    fun replay() {
        val input = System.getenv("LQD_REPLAY_CSV")?.let(::File)
        assumeTrue("LQD_REPLAY_CSV not set", input != null && input.exists())
        val output = File(System.getenv("LQD_REPLAY_OUT") ?: (input!!.path + ".replay.csv"))

        val weights = listOf("src/main/assets/models/merchant_classifier_weights.json", "app/src/main/assets/models/merchant_classifier_weights.json")
            .map(::File).first { it.exists() }
        OnDeviceMerchantClassifier.loadFromStream(FileInputStream(weights))

        val rows = Csv.read(input!!)
        output.bufferedWriter().use { w ->
            w.write("Transaction_ID,Parsed,Type,Amount,Currency,Category,Merchant,Excluded,Bank,Account_Mask,Reason,Available_Limit\n")
            for (r in rows) {
                val p = TransactionReparser.reparse(r["Sender"]!!, r["Raw_SMS_Body"]!!, r["Timestamp_Ms"]!!.toLong(), emptyList())
                val f = if (p == null) listOf(r["Transaction_ID"]!!, "false", "", "", "", "", "", "", "", "", "", "")
                else listOf(
                    r["Transaction_ID"]!!, "true", p.type.name, "%.2f".format(Locale.US, p.amount), p.currency, p.category.name,
                    p.merchant.orEmpty(), p.isExcludedFromBudget.toString(), p.bankName, p.accountMask.orEmpty(), p.classificationReason.orEmpty(),
                    p.availableLimit?.let { "%.2f".format(Locale.US, it) }.orEmpty()
                )
                w.write(f.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" })
                w.write("\n")
            }
        }
        println("Replayed ${rows.size} messages -> $output")
    }
}

/** Runs the full history re-classification plan (HistoryReconciler) over the exported rows. */
class RealHistoryReplayTest {

    @Test
    fun history() {
        val input = System.getenv("LQD_REPLAY_CSV")?.let(::File)
        assumeTrue("LQD_REPLAY_CSV not set", input != null && input.exists())
        val output = File((System.getenv("LQD_REPLAY_OUT") ?: (input!!.path + ".replay.csv")).replace(".csv", "") + ".history.csv")
        val weights = listOf("src/main/assets/models/merchant_classifier_weights.json", "app/src/main/assets/models/merchant_classifier_weights.json")
            .map(::File).first { it.exists() }
        OnDeviceMerchantClassifier.loadFromStream(FileInputStream(weights))

        val stored = Csv.read(input!!).map { r ->
            com.expensemanager.app.core.model.Transaction(
                id = r["Transaction_ID"]!!, rawSmsId = null, sender = r["Sender"]!!, amount = r["Amount"]!!.toDouble(),
                currency = r["Currency"]!!, type = com.expensemanager.app.core.model.TransactionType.valueOf(r["Transaction_Type"]!!),
                status = com.expensemanager.app.core.model.TransactionStatus.valueOf(r["Status"]!!),
                category = com.expensemanager.app.core.model.Category.fromString(r["Classified_Category"]),
                merchantName = r["Merchant_Name"]!!.ifBlank { null }, accountId = r["Account_Id"]!!, bankName = r["Bank_Name"]!!,
                accountType = com.expensemanager.app.core.model.AccountType.valueOf(r["Account_Type"]!!),
                accountMask = r["Account_Mask"]!!.ifBlank { null }, referenceId = r["Reference_UTR_ID"]!!.ifBlank { null },
                balanceAfter = r["Balance_After"]!!.toDoubleOrNull(), timestamp = r["Timestamp_Ms"]!!.toLong(),
                isUserEdited = r["Is_User_Edited"] == "true", isExcludedFromBudget = r["Is_Excluded"] == "true",
                classificationReason = r["Classification_Reason"], rawBody = r["Raw_SMS_Body"]
            )
        }
        val rules = System.getenv("LQD_REPLAY_RULES")?.let(::File)?.takeIf { it.exists() }?.let { f ->
            Csv.read(f).map { com.expensemanager.app.core.model.MerchantRule(it["Merchant_Pattern"]!!, com.expensemanager.app.core.model.Category.fromString(it["Category"])) }
        } ?: emptyList()
        val plan = com.expensemanager.app.parser.HistoryReconciler.plan(stored, rules) {
            com.expensemanager.app.email.EmailSyncManager.isSample(it.rawBody)
        }
        val final = plan.result.associateBy { it.id }
        output.bufferedWriter().use { w ->
            w.write("Transaction_ID,Outcome,Type,Amount,Currency,Category,Merchant,Excluded,Reason,Note\n")
            for (t in stored) {
                val f = final[t.id]
                val outcome = if (f == null) "deleted" else if (f != t) "changed" else "same"
                val cols = if (f == null) listOf(t.id, outcome, "", "", "", "", "", "", "", "")
                else listOf(t.id, outcome, f.type.name, "%.2f".format(Locale.US, f.amount), f.currency, f.category.name,
                    f.merchantName.orEmpty(), f.isExcludedFromBudget.toString(), f.classificationReason.orEmpty(), f.note.orEmpty())
                w.write(cols.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" })
                w.write("\n")
            }
        }
        println("History plan: ${plan.summary} -> $output")
    }
}

/** Minimal RFC-4180 reader (quoted fields may contain commas, quotes and newlines). */
internal object Csv {
    fun read(file: File): List<Map<String, String>> {
        val text = file.readText()
        val records = mutableListOf<List<String>>()
        var field = StringBuilder()
        var record = mutableListOf<String>()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false
                } else field.append(c)
            } else when (c) {
                '"' -> inQuotes = true
                ',' -> { record.add(field.toString()); field = StringBuilder() }
                '\n' -> { record.add(field.toString()); records.add(record); record = mutableListOf(); field = StringBuilder() }
                '\r' -> {}
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || record.isNotEmpty()) { record.add(field.toString()); records.add(record) }
        val header = records.first()
        return records.drop(1).filter { it.size == header.size }.map { header.zip(it).toMap() }
    }
}
