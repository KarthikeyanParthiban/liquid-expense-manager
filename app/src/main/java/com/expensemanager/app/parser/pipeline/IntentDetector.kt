package com.expensemanager.app.parser.pipeline

import com.expensemanager.app.core.model.AccountType
import com.expensemanager.app.core.model.TransactionType

object IntentDetector {

    private val REVERSAL_PATTERNS = listOf(
        Regex("""(?i)\b(?:reversal\s+of|reversed|txn\s+reversed|chargeback|reversal\s+txn)\b"""),
        Regex("""(?i)\b(?:has\s+been\s+reversed|amount\s+reversed)\b""")
    )

    private val OWN_ACCOUNT_MOVE_PATTERN =
        Regex("""(?i)(?:excess\s+balance\s+refunded|from\s+your\s+[\w\s]{0,30}credit\s+card[\w\s]{0,20}\s+to\s+your\s+(?:bank\s+)?a/c|\bredemption\s+of\s+(?:rs|inr|₹))""")

    private val REFUND_PATTERNS = listOf(
        Regex("""(?i)\b(?:refund|refunded|refund\s+of|credit\s+for\s+cancelled|money\s+refunded)\b""")
    )

    private val CASH_WITHDRAWAL_PATTERNS = listOf(
        Regex("""(?i)\b(?:cash\s*wdl|atm\s*wdl|withdrawn\s+at\s+atm|atm\s+cash|cash\s+withdrawal|withdrawn\s+from\s+atm)\b"""),
        Regex("""(?i)\b(?:nfs\s*atm|matm|atw\b)\b"""),
        // HDFC debit-card ATM format: "Withdrawn Rs.1500 From HDFC Bank Card x2129 At +WEST MAMBALAM"
        Regex("""(?i)\bwithdrawn\s+(?:rs\.?|inr)\s*[\d,.]+\s+from\s+.{0,40}?\bcard\b""")
    )

    private val CARD_SETTLEMENT_PATTERNS = listOf(
        Regex("""(?i)\b(?:payment\s+of\s+(?:inr|rs\.?|₹|usd)\s*[0-9,.]+\s+(?:has\s+been\s+)?received\s+towards)\b"""),
        Regex("""(?i)\b(?:received|credited|processed|successful)\s+towards\s+(?:your\s+)?(?:[A-Za-z0-9\s]+\s+)?credit\s+card\b"""),
        Regex("""(?i)\b(?:payment\s+towards\s+(?:your\s+)?(?:[A-Za-z0-9\s]+\s+)?credit\s+card|thank\s+you\s+for\s+payment\s+towards\s+(?:your\s+)?credit\s+card)\b"""),
        Regex("""(?i)\b(?:payment\s+of\s+(?:inr|rs\.?|₹)\s*[0-9,.]+\s+towards\s+card|payment\s+received\s+for\s+your\s+card)\b"""),
        Regex("""(?i)\b(?:credited\s+to\s+your\s+card\s+ending|towards\s+card\s+ending|towards\s+your\s+card\s+ending)\b"""),
        Regex("""(?i)\b(?:payment\s+for\s+your\s+credit\s+card\s+has\s+been\s+received|bill\s+payment\s+for\s+card\s+ending)\b""")
    )

    private val BILL_PAYMENT_PATTERNS = listOf(
        Regex("""(?i)\b(?:billdesk|cred\s+club|cred\.club|paid\s+to\s+cred|bbps\s+bill\s+pay|auto-debit\s+towards\s+card)\b""")
    )

    private val TRANSFER_PATTERNS = listOf(
        Regex("""(?i)\b(?:sent\s+to\s+vpa|transferred\s+to|transferred\s+from|transfer\s+to|transfer\s+from|self\s+transfer|imps\s+outward|neft\s+outward|rtgs\s+outward|p2p\s+debit)\b""")
    )

    private val DEBIT_PATTERNS = listOf(
        Regex("""(?i)\b(?:debited|debit|spent|paid|purchase|deducted|sent|charged?|withdrawn|withdrew|withdrawal|wdl)\b"""),
        Regex("""(?i)\b(?:dr|dr\.)\b""")
    )

    private val CREDIT_PATTERNS = listOf(
        Regex("""(?i)\b(?:credited|received|deposited|cashback)\b"""),
        Regex("""(?i)\b(?:cr|cr\.)\b"""),
        Regex("""(?i)\b(?:added\s+to|credit\s+of|payment\s+received)\b""")
    )

    fun detectIntent(body: String, accountType: AccountType = AccountType.BANK_ACCOUNT): TransactionType {
        val lower = body.lowercase()

        // 0. Money moved between the user's own card and bank account
        //    ("Excess Balance Refunded: Rs.25712 has been credited from your HDFC Bank Credit Card ... to your Bank A/c")
        if (OWN_ACCOUNT_MOVE_PATTERN.containsMatchIn(body)) {
            return TransactionType.TRANSFER
        }

        // 1. Reversals
        if (REVERSAL_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.REVERSAL
        }

        // 2. Refunds
        if (REFUND_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.REFUND
        }

        // 3. ATM Cash Withdrawal
        if (CASH_WITHDRAWAL_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.CASH_WITHDRAWAL
        }

        // 4. Credit Card Bill Settlement (Credit side of CC bill payment)
        if (CARD_SETTLEMENT_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.CARD_SETTLEMENT
        }

        // 5. Bill Payment / Transfers
        if (BILL_PAYMENT_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.TRANSFER
        }

        // 6. Inter-account / P2P Outbound Transfers (Must not be a credit/deposit into the account)
        val cleanBodyForCredit = body.replace(Regex("""(?i)\bcredit\s+(?:card|limit|score|line|facility|bureau|rating)\b"""), "card_token")
        val isCredit = CREDIT_PATTERNS.any { it.containsMatchIn(cleanBodyForCredit) }

        if (!isCredit && TRANSFER_PATTERNS.any { it.containsMatchIn(body) }) {
            return TransactionType.TRANSFER
        }

        // 7. General Debit vs Credit classification
        val isDebit = DEBIT_PATTERNS.any { it.containsMatchIn(body) }

        return when {
            isDebit && !isCredit -> TransactionType.DEBIT
            isCredit && !isDebit -> TransactionType.CREDIT
            isDebit && isCredit -> {
                val debitPos = DEBIT_PATTERNS.mapNotNull { it.find(body)?.range?.first }.minOrNull() ?: Int.MAX_VALUE
                val creditPos = CREDIT_PATTERNS.mapNotNull { it.find(cleanBodyForCredit)?.range?.first }.minOrNull() ?: Int.MAX_VALUE
                if (debitPos < creditPos) TransactionType.DEBIT else TransactionType.CREDIT
            }
            else -> TransactionType.DEBIT
        }
    }
}
