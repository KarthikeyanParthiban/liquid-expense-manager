package com.expensemanager.app.parser

import com.expensemanager.app.core.model.AccountType
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Message formats taken from real alerts (names and numbers changed). */
class ReconciliationEngineTest {

    private val t0 = 1_760_000_000_000L
    private val min = 60_000L

    private fun txn(
        id: String, amount: Double, at: Long, body: String, sender: String = "AD-HDFCBK-S",
        type: TransactionType = TransactionType.DEBIT, accountType: AccountType = AccountType.BANK_ACCOUNT,
        accountId: String = "HDFC_Bank_XX7011", merchant: String? = null, currency: String = "INR"
    ) = Transaction(
        id = id, rawSmsId = null, sender = sender, amount = amount, currency = currency, type = type,
        category = Category.OTHERS, merchantName = merchant, accountId = accountId, bankName = "HDFC Bank",
        accountType = accountType, accountMask = null, referenceId = null, balanceAfter = null,
        timestamp = at, rawBody = body
    )

    private fun cardSpend(id: String, amount: Double, at: Long, payee: String) = txn(
        id, amount, at, "INR $amount spent on YES BANK Card X1006 @UPI_$payee 12-10-2025. Avl Lmt INR 121,323.74.",
        sender = "CP-YESBNK-S", accountType = AccountType.CREDIT_CARD, accountId = "Yes_Bank_XX1006", merchant = payee
    )

    private fun bankSent(id: String, amount: Double, at: Long, payee: String) = txn(
        id, amount, at, "Sent Rs.$amount From HDFC Bank A/C *7011 To $payee On 12/10/25 Ref 112530988777", merchant = payee
    )

    @Test
    fun `bank alert for a card UPI payment is dropped and the card charge kept`() {
        val card = cardSpend("card", 600.0, t0, "LALITHA")
        val bank = bankSent("bank", 600.0, t0 + 30_000, "lalitha")

        val incomingBank = ReconciliationEngine.reconcile(bank, listOf(card))
        assertNull(incomingBank.keep)

        val incomingCard = ReconciliationEngine.reconcile(card, listOf(bank))
        assertEquals(card, incomingCard.keep)
        assertEquals(listOf("bank"), incomingCard.deletes)
    }

    @Test
    fun `different payees with a round amount are two payments`() {
        val card = cardSpend("card", 1000.0, t0, "SRI MOOKAMBIKA ENT")
        val bank = bankSent("bank", 1000.0, t0 + 60_000, "KARISHMA")
        assertFalse(ReconciliationEngine.isCardBankPair(card, bank))
    }

    @Test
    fun `exact amount with paise within two minutes pairs even when names differ`() {
        val card = cardSpend("card", 3176.30, t0, "IRCTC ETICKETING")
        val bank = bankSent("bank", 3176.30, t0 + 40_000, "WEB UPI")
        assertTrue(ReconciliationEngine.isCardBankPair(card, bank))
        assertFalse(ReconciliationEngine.isCardBankPair(card, bank.copy(timestamp = t0 + 4 * min)))
    }

    @Test
    fun `wallet to bank move is marked as a transfer on both legs`() {
        val wallet = txn("w", 30000.0, t0, "Rs.30000 Deducted From PayZapp Wallet On 06-10-2026 Bal: Rs.0.9",
            sender = "BP-HDFCBN-S", accountId = "HDFC_Bank_PRIMARY")
        val credit = txn("c", 30000.0, t0 + 20_000, "Credit Alert! Rs.30000.00 credited to HDFC Bank A/c XX7011 from VPA 9000000000@pzw",
            type = TransactionType.CREDIT)

        val d = ReconciliationEngine.reconcile(credit, listOf(wallet))
        assertEquals(TransactionType.TRANSFER, d.keep!!.type)
        assertTrue(d.keep!!.isExcludedFromBudget)
        assertEquals(TransactionType.TRANSFER, d.updates.single().type)
        assertTrue(d.updates.single().isExcludedFromBudget)
    }

    @Test
    fun `same amount in and out without self-transfer evidence is left alone`() {
        val out = bankSent("o", 500.0, t0, "RAVI")
        val inn = txn("i", 500.0, t0 + min, "Rs.500 credited to HDFC Bank A/c XX7011 from VPA ravi@okaxis",
            type = TransactionType.CREDIT, accountId = "HDFC_Bank_XX4589")
        assertFalse(ReconciliationEngine.isSelfTransferPair(out, inn))
    }

    @Test
    fun `payment app notification is dropped in favour of the bank SMS`() {
        val sms = txn("s", 340.0, t0, "Credit Alert! Rs.340.00 credited to HDFC Bank A/c XX7011", type = TransactionType.CREDIT)
        val notif = txn("n", 340.0, t0 + 30_000, "VARUN has paid you ₹340.00", sender = "Google Pay",
            type = TransactionType.CREDIT, accountId = "Google_Pay_PRIMARY")
        assertNull(ReconciliationEngine.reconcile(notif, listOf(sms)).keep)
        assertEquals(listOf("n"), ReconciliationEngine.reconcile(sms, listOf(notif)).deletes)
    }

    @Test
    fun `foreign spend is converted from the drop in available limit`() {
        val before = txn("p", 299.0, t0, "Spent INR 299\nAxis Bank Card no. XX9117\n28-10-26 15:32:30 IST\nYOUTUBE\nAvl Limit: INR 91317.76",
            accountType = AccountType.CREDIT_CARD, accountId = "Axis_XX9117")
        val usd = txn("u", 23.60, t0 + 3_600_000, "Spent USD 23.6\nAxis Bank Card no. XX9117\n29-10-26 10:00:00 IST\nANTHROPIC\nAvl Limit: INR 89057.98",
            accountType = AccountType.CREDIT_CARD, accountId = "Axis_XX9117", currency = "USD")
        val converted = ReconciliationEngine.convertForeign(usd, before)
        assertNotNull(converted)
        assertEquals("INR", converted!!.currency)
        assertEquals(2259.78, converted.amount, 0.01)
        assertTrue(converted.note!!.contains("USD 23.60"))

        // Re-running on an already-annotated row keeps a single conversion line
        val again = ReconciliationEngine.convertForeign(usd.copy(note = converted.note), before)!!
        assertEquals(1, again.note!!.lines().count { it.contains("card limit change") })
    }

    @Test
    fun `implausible limit drop leaves the foreign amount unconverted`() {
        val before = txn("p", 1.0, t0, "Avl Limit: INR 100000.00", accountType = AccountType.CREDIT_CARD, accountId = "A")
        val usd = txn("u", 10.60, t0 + min, "Spent USD 10.6 Avl Limit: INR 98079.03",
            accountType = AccountType.CREDIT_CARD, accountId = "A", currency = "USD")
        assertNull(ReconciliationEngine.convertForeign(usd, before)) // ₹1,921 for $10.60 is outside the USD band
    }
}
