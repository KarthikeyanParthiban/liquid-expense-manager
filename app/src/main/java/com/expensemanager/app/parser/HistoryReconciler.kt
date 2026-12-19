package com.expensemanager.app.parser

import com.expensemanager.app.core.model.AccountType
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.Transaction
import kotlin.math.abs

/**
 * Plans a re-classification of stored history with the current parsers and reconciliation
 * rules. Pure: returns what to rewrite and delete; the repository applies it.
 *
 * Transactions the user edited keep their category, merchant, note and budget flag; only their
 * amount/currency/type are corrected, and they are never deleted as junk.
 */
object HistoryReconciler {

    data class Summary(
        val reparsed: Int = 0,
        val removedJunk: Int = 0,
        val removedDuplicates: Int = 0,
        val convertedForeign: Int = 0,
        val selfTransfers: Int = 0,
        val categoryChanges: Int = 0
    )

    data class Plan(val changed: List<Transaction>, val deletes: Set<String>, val summary: Summary, val result: List<Transaction>)

    fun plan(
        stored: List<Transaction>,
        rules: List<MerchantRule>,
        isSample: (Transaction) -> Boolean = { false }
    ): Plan {
        val all = stored.sortedBy { it.timestamp }
        val toDelete = mutableSetOf<String>()
        var junk = 0
        var dups = 0
        var reparsedCount = 0
        var categoryChanges = 0
        var foreign = 0
        var selfTransfers = 0

        // 1. Demo rows and exact repeats of the same message (same text within two minutes)
        val seen = HashMap<Pair<String, Long>, Transaction>()
        for (t in all) {
            if (isSample(t)) { toDelete += t.id; junk++; continue }
            val body = t.rawBody ?: continue
            val key = body to (t.timestamp / 120_000L)
            val first = seen[key]
            if (first == null) {
                seen[key] = t
            } else {
                val drop = if (t.isUserEdited && !first.isUserEdited) first.also { seen[key] = t } else t
                toDelete += drop.id
                dups++
            }
        }

        // 2. Re-parse with the current parsers
        val reparsed = mutableListOf<Transaction>()
        for (t in all) {
            if (t.id in toDelete) continue
            val body = t.rawBody
            if (body.isNullOrBlank()) { reparsed += t; continue }
            val p = TransactionReparser.reparse(t.sender, body, t.timestamp, rules)
            if (p == null) {
                if (t.isUserEdited) reparsed += t else { toDelete += t.id; junk++ }
                continue
            }
            val updated = if (t.isUserEdited) {
                t.copy(amount = p.amount, currency = p.currency, type = p.type)
            } else {
                t.copy(
                    amount = p.amount, currency = p.currency, type = p.type, category = p.category,
                    merchantName = p.merchant, isExcludedFromBudget = p.isExcludedFromBudget,
                    confidence = p.confidence, classificationReason = p.classificationReason
                )
            }
            if (updated.category != t.category) categoryChanges++
            reparsed += updated
            reparsedCount++
        }

        // 3. Foreign currency → INR from the card's limit change since its previous transaction
        val lastOnAccount = HashMap<String, Transaction>()
        val converted = reparsed.map { t ->
            val previous = lastOnAccount[t.accountId]
            lastOnAccount[t.accountId] = t
            if (t.currency != "INR" && t.accountType == AccountType.CREDIT_CARD) {
                ReconciliationEngine.convertForeign(t, previous)?.also { foreign++ } ?: t
            } else t
        }

        // 4. Cross-message reconciliation, in time order against what has been kept so far
        val byId = LinkedHashMap<String, Transaction>()
        val kept = ArrayList<Transaction>()
        for (t in converted) {
            val window = kept.filter { it.id in byId && abs(it.timestamp - t.timestamp) <= ReconciliationEngine.WINDOW_MILLIS }
                .map { byId.getValue(it.id) }
            val d = ReconciliationEngine.reconcile(t, window)
            d.deletes.forEach { id -> byId.remove(id); toDelete += id; dups++ }
            d.updates.forEach { u -> byId[u.id] = u }
            if (d.updates.isNotEmpty()) selfTransfers++
            val keep = d.keep
            if (keep == null) {
                toDelete += t.id
                dups++
            } else {
                byId[keep.id] = keep
                kept += keep
            }
        }

        val result = byId.values.filter { it.id !in toDelete }
        val original = all.associateBy { it.id }
        val changed = result.filter { it != original[it.id] }
        return Plan(
            changed = changed,
            deletes = toDelete,
            summary = Summary(reparsedCount, junk, dups, foreign, selfTransfers, categoryChanges),
            result = result
        )
    }
}
