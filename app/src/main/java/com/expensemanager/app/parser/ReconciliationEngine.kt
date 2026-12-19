package com.expensemanager.app.parser

import com.expensemanager.app.core.model.AccountType
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionType
import java.util.Locale
import kotlin.math.abs

/**
 * Reconciles a transaction against others recorded around the same time. Pure logic shared by
 * live ingestion (TransactionRepository.processAndSaveSms) and the history re-classification pass.
 *
 * Handles three situations the per-message deduplicator cannot see:
 *  1. **Card + bank alert for one UPI payment.** A credit-card UPI spend ("spent on YES BANK Card
 *     @UPI_LALITHA") and a bank "Sent Rs.600 To lalitha" alert for the same payment. The card
 *     charge is kept and the bank alert dropped.
 *  2. **Self-transfers.** Money moved between the user's own accounts (PayZapp wallet → HDFC
 *     account) shows up as a debit on one and a credit on the other. Both legs are marked as a
 *     TRANSFER and excluded from spending and income.
 *  3. **App notification + bank SMS** for the same payment. The bank SMS is kept.
 *
 * It also converts foreign-currency card spends to rupees from the drop in available limit.
 */
object ReconciliationEngine {

    data class Decision(
        /** The incoming transaction, possibly modified. Null when it must not be stored. */
        val keep: Transaction?,
        /** Existing transactions to rewrite. */
        val updates: List<Transaction> = emptyList(),
        /** Existing transaction ids to delete. */
        val deletes: List<String> = emptyList(),
        val reason: String? = null
    )

    private const val MINUTE = 60_000L
    const val WINDOW_MILLIS = 15 * MINUTE
    private const val CARD_BANK_WINDOW = 5 * MINUTE
    private const val CARD_BANK_EXACT_WINDOW = 2 * MINUTE
    private const val SELF_TRANSFER_WINDOW = 5 * MINUTE

    private val SPEND_TYPES = setOf(TransactionType.DEBIT, TransactionType.CARD_PAYMENT, TransactionType.PAYMENT)
    private val CARD_UPI = Regex("""(?i)@UPI_|\bspent\b.{0,60}\bcard\b""")
    private val BANK_SENT = Regex("""(?i)\b(?:sent|debited|paid|transferred)\b""")
    private val SELF_TRANSFER_EVIDENCE =
        Regex("""(?i)payzapp\s+wallet|@pzw\b|\bself\s+transfer\b|\bown\s+(?:a/c|account)\b|transfer\s+to\s+own""")
    private val NAME_NOISE = Regex("""(?i)^(?:mr|mrs|ms|dr|shri|smt)\.?\s+""")

    fun reconcile(new: Transaction, nearby: List<Transaction>): Decision {
        val others = nearby.filter { it.id != new.id && abs(it.timestamp - new.timestamp) <= WINDOW_MILLIS }

        // 1. Card + bank alert for the same UPI payment: keep the card charge.
        others.firstOrNull { isCardBankPair(new, it) }?.let { other ->
            return if (isCardUpiSpend(new)) {
                Decision(new, deletes = listOf(other.id), reason = "Bank alert duplicates card UPI spend")
            } else {
                Decision(null, reason = "Same payment already recorded as card UPI spend")
            }
        }

        // 2. App notification + bank SMS for the same payment: keep the SMS.
        others.firstOrNull { isCrossChannelDuplicate(new, it) }?.let { other ->
            return if (channelOf(new) == TransactionReparser.Channel.SMS) {
                Decision(new, deletes = listOf(other.id), reason = "App notification duplicates bank SMS")
            } else {
                Decision(null, reason = "Bank SMS already recorded this payment")
            }
        }

        // 3. Self-transfer: mark both legs.
        others.firstOrNull { isSelfTransferPair(new, it) }?.let { other ->
            return Decision(
                keep = asTransferLeg(new, other.id),
                updates = listOf(asTransferLeg(other, new.id)),
                reason = "Transfer between own accounts"
            )
        }

        return Decision(new)
    }

    // ── Card + bank pair ──

    private fun isCardUpiSpend(t: Transaction) =
        t.accountType == AccountType.CREDIT_CARD && t.type in SPEND_TYPES && CARD_UPI.containsMatchIn(t.rawBody.orEmpty())

    private fun isBankDebit(t: Transaction) =
        t.accountType != AccountType.CREDIT_CARD && t.type in SPEND_TYPES && BANK_SENT.containsMatchIn(t.rawBody.orEmpty())

    internal fun isCardBankPair(a: Transaction, b: Transaction): Boolean {
        val (card, bank) = when {
            isCardUpiSpend(a) && isBankDebit(b) -> a to b
            isCardUpiSpend(b) && isBankDebit(a) -> b to a
            else -> return false
        }
        if (abs(card.amount - bank.amount) >= 0.01) return false
        val dt = abs(card.timestamp - bank.timestamp)
        if (dt > CARD_BANK_WINDOW) return false
        // A payee match is strong evidence; an exact amount with paise within two minutes is too.
        val hasPaise = abs(card.amount - Math.round(card.amount)) >= 0.005
        return payeesMatch(card.merchantName, bank.merchantName) || (hasPaise && dt <= CARD_BANK_EXACT_WINDOW)
    }

    internal fun payeesMatch(a: String?, b: String?): Boolean {
        val x = normalizeName(a) ?: return false
        val y = normalizeName(b) ?: return false
        if (x.contains(y) || y.contains(x)) return true
        val firstX = x.substringBefore(' ')
        val firstY = y.substringBefore(' ')
        return firstX.length >= 4 && firstX == firstY
    }

    private fun normalizeName(name: String?): String? {
        val n = name?.trim()?.replace(NAME_NOISE, "")?.lowercase(Locale.ROOT)
            ?.replace(Regex("""[^a-z ]"""), " ")?.replace(Regex("""\s+"""), " ")?.trim()
        return n?.takeIf { it.length >= 3 }
    }

    // ── Cross-channel duplicate ──

    private fun channelOf(t: Transaction) = TransactionReparser.channelOf(t.sender)

    private fun direction(t: Transaction): Int = when (t.type) {
        in SPEND_TYPES, TransactionType.TRANSFER, TransactionType.CASH_WITHDRAWAL -> -1
        TransactionType.CREDIT, TransactionType.REFUND, TransactionType.REVERSAL -> 1
        else -> 0
    }

    internal fun isCrossChannelDuplicate(a: Transaction, b: Transaction): Boolean {
        val channels = setOf(channelOf(a), channelOf(b))
        if (TransactionReparser.Channel.SMS !in channels || channels.size != 2) return false
        return direction(a) != 0 && direction(a) == direction(b) && abs(a.amount - b.amount) < 0.01
    }

    // ── Self-transfer ──

    internal fun isSelfTransferPair(a: Transaction, b: Transaction): Boolean {
        if (direction(a) == 0 || direction(b) == 0 || direction(a) == direction(b)) return false
        if (a.accountId == b.accountId) return false
        if (abs(a.amount - b.amount) >= 0.01 || abs(a.timestamp - b.timestamp) > SELF_TRANSFER_WINDOW) return false
        return SELF_TRANSFER_EVIDENCE.containsMatchIn(a.rawBody.orEmpty()) ||
            SELF_TRANSFER_EVIDENCE.containsMatchIn(b.rawBody.orEmpty())
    }

    private fun asTransferLeg(t: Transaction, otherId: String) = t.copy(
        type = TransactionType.TRANSFER,
        category = if (t.isUserEdited) t.category else Category.TRANSFERS,
        isExcludedFromBudget = true,
        relatedTransactionId = otherId,
        classificationReason = "Transfer between own accounts"
    )

    // ── Foreign currency ──

    private const val CONVERSION_SUFFIX = "(from card limit change)"

    /** INR per unit, wide enough for normal movement and card markup, narrow enough to catch contamination. */
    private val RATE_BANDS = mapOf(
        "USD" to 75.0..110.0, "EUR" to 80.0..120.0, "GBP" to 95.0..140.0, "SGD" to 55.0..85.0,
        "AED" to 20.0..31.0, "CAD" to 55.0..82.0, "AUD" to 48.0..75.0, "JPY" to 0.45..0.8
    )

    /**
     * Converts a foreign-currency card transaction to rupees using the change in the card's
     * available limit since [previousOnCard] (the transaction immediately before it on the same
     * card). Returns null when that can't be done reliably; the caller keeps the original currency.
     */
    fun convertForeign(t: Transaction, previousOnCard: Transaction?): Transaction? {
        if (t.currency == "INR" || previousOnCard == null) return null
        if (t.timestamp - previousOnCard.timestamp > 45L * 24 * 60 * MINUTE) return null
        val now = BankPatterns.extractAvailableLimit(t.rawBody.orEmpty()) ?: return null
        val before = BankPatterns.extractAvailableLimit(previousOnCard.rawBody.orEmpty()) ?: return null
        val inr = when (direction(t)) {
            -1 -> before - now
            1 -> now - before
            else -> return null
        }
        // Sanity band per currency. The limit can also drop for charges that sent no SMS, which
        // would inflate the result; anything outside the band stays unconverted for review.
        val rate = inr / t.amount
        if (inr <= 0.0 || rate !in (RATE_BANDS[t.currency] ?: 0.3..300.0)) return null
        val original = "%s %.2f".format(Locale.US, t.currency, t.amount)
        val noteLine = "$original ≈ ₹%.2f $CONVERSION_SUFFIX".format(Locale.US, inr)
        return t.copy(
            amount = Math.round(inr * 100) / 100.0,
            currency = "INR",
            // Replace any earlier conversion line so re-running the history pass stays idempotent
            note = (t.note.orEmpty().lines().filter { it.isNotBlank() && !it.endsWith(CONVERSION_SUFFIX) } + noteLine)
                .joinToString("\n")
        )
    }
}
