package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionStatus
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.parser.MerchantNormalizer
import kotlin.math.abs

enum class Cadence(val label: String, val days: Int, val toleranceDays: Int) {
    WEEKLY("Weekly", 7, 2),
    MONTHLY("Monthly", 30, 5),
    QUARTERLY("Quarterly", 91, 10),
    YEARLY("Yearly", 365, 20)
}

data class RecurringPayment(
    val merchant: String,
    val category: Category,
    val cadence: Cadence,
    /** Typical (median) charge. */
    val typicalAmount: Double,
    val occurrences: Int,
    val lastCharged: Long,
    val nextExpected: Long,
    /** Same amount every time (within 5%): looks like a fixed subscription. */
    val isFixedAmount: Boolean,
    /** Seen within the expected window; false means it may have been cancelled. */
    val isActive: Boolean
) {
    /** Cost normalised to one month, for comparing cadences. */
    val monthlyCost: Double get() = typicalAmount * 30.0 / cadence.days
}

/**
 * Finds repeating debits (subscriptions, EMIs, SIPs, rent) from transaction history.
 *
 * A merchant counts as recurring when it was charged at least [MIN_OCCURRENCES] times, the gaps
 * between charges match one cadence, and the amounts are similar.
 */
object RecurringDetector {

    private const val MIN_OCCURRENCES = 3
    private const val DAY_MS = 24L * 60 * 60 * 1000
    /** Share of gaps / amounts that must fit the pattern. */
    private const val CONSISTENCY = 0.7
    private const val AMOUNT_TOLERANCE = 0.25
    private const val FIXED_AMOUNT_TOLERANCE = 0.05

    private val DIGITS = Regex("""\d+""")
    private val NON_WORD = Regex("""[^a-z ]""")
    private val SPACES = Regex("""\s+""")

    fun detect(transactions: List<Transaction>, now: Long = System.currentTimeMillis()): List<RecurringPayment> {
        return transactions
            .asSequence()
            .filter { it.type == TransactionType.DEBIT || it.type == TransactionType.CARD_PAYMENT }
            .filter { it.status != TransactionStatus.FAILED && it.amount > 0 }
            .filter { !it.merchantName.isNullOrBlank() }
            .groupBy { merchantKey(it.merchantName!!) }
            .filterKeys { it.length >= 3 }
            .mapNotNull { (_, txns) -> analyse(txns, now) }
            .sortedWith(compareByDescending<RecurringPayment> { it.isActive }.thenBy { it.nextExpected })
    }

    /** Groups "NETFLIX 4829" and "Netflix.com" together. */
    internal fun merchantKey(merchant: String): String {
        val base = MerchantNormalizer.normalize(merchant) ?: merchant
        return base.lowercase()
            .replace(DIGITS, " ")
            .replace(NON_WORD, " ")
            .replace(SPACES, " ")
            .trim()
    }

    private fun analyse(group: List<Transaction>, now: Long): RecurringPayment? {
        // One charge per day at most (duplicate alerts for the same payment are not repeats)
        val charges = group.sortedBy { it.timestamp }
            .distinctBy { it.timestamp / DAY_MS }
        if (charges.size < MIN_OCCURRENCES) return null

        val gaps = charges.zipWithNext { a, b -> (b.timestamp - a.timestamp).toDouble() / DAY_MS }
        val medianGap = median(gaps)
        val cadence = Cadence.entries.firstOrNull { abs(medianGap - it.days) <= it.toleranceDays } ?: return null
        val gapsInPattern = gaps.count { abs(it - cadence.days) <= cadence.toleranceDays }
        if (gapsInPattern < CONSISTENCY * gaps.size) return null

        val amounts = charges.map { it.amount }
        val typical = median(amounts)
        val similar = amounts.count { abs(it - typical) <= AMOUNT_TOLERANCE * typical }
        if (similar < CONSISTENCY * amounts.size) return null

        val last = charges.last()
        val nextExpected = last.timestamp + cadence.days * DAY_MS
        val graceMs = (cadence.days + 2 * cadence.toleranceDays) * DAY_MS
        val category = charges.groupingBy { it.category }.eachCount().maxByOrNull { it.value }!!.key

        return RecurringPayment(
            merchant = last.merchantName!!.trim(),
            category = category,
            cadence = cadence,
            typicalAmount = typical,
            occurrences = charges.size,
            lastCharged = last.timestamp,
            nextExpected = nextExpected,
            isFixedAmount = amounts.all { abs(it - typical) <= FIXED_AMOUNT_TOLERANCE * typical },
            isActive = now - last.timestamp <= graceMs
        )
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }
}
