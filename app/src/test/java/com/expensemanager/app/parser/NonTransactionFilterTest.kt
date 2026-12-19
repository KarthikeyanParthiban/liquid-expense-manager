package com.expensemanager.app.parser

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real message shapes that used to be stored as transactions (numbers changed). */
class NonTransactionFilterTest {

    private val ts = 1_790_000_000_000L

    @Test
    fun `payment app promotions are rejected`() {
        listOf(
            "Your Credit Card bill is ready\nPay your bill of Rs 44702.58 for HDFC Bank Credit Card and earn exciting cashback!",
            "Pay Credit Card Bill on PayZapp\nGet assured Rs 11 CashBack on your Credit Card Bill Payment Now",
            "Complete now to earn flat ₹11 cashback",
            "Give your shopping list a reason to celebrate\nGet 10%* off + Flat INR 500 cashback"
        ).forEach { assertTrue(it, SmsClassifier.isKnownNonTransaction(it)) }
        assertNull(NotificationParser.parse("com.hdfcbank.payzapp", "Your Credit Card bill is ready", "Pay your bill of Rs 44702.58 for HDFC Bank Credit Card", ts))
    }

    @Test
    fun `failed attempt with a conditional refund is not a refund`() {
        val body = "Your last payment attempt of Rs. 69.00 for Jio number 9000000000 was unsuccessful. Please try again.\n" +
            "In case any amount has been deducted from your account, then it will be automatically refunded by your bank within 10 days."
        assertNull(SmsParser.parse("JK-JIOPAY-S", body, ts))
    }

    @Test
    fun `emi conversion, merchant receipts and future notices are rejected`() {
        assertNull(SmsParser.parse("VA-YESBNK-S", "Your Post Purchase EMI request has been processed for transaction of Rs 31412.00 for 006 months tenure on your YES BANK Credit Card ending 1006", ts))
        assertNull(SmsParser.parse("AD-RNTMJO-S", "Hi, we have received a payment of Rs.405 against your rental payment for the previous month.", ts))
        assertNull(SmsParser.parse("AD-GROWWC-S", "We have received your EMI of Rs 1396 for your loan on Groww Credit.", ts))
        assertNull(SmsParser.parse("JK-KOTAKB-S", "From 7th Dec 2025, SMS alerts will be charged at INR 0.15 per SMS on your Kotak account X2558.", ts))
        assertNull(SmsParser.parse("AX-AXISBK-S", "USD 23.60 for Anthropic will be auto debited via Axis Bank Credit Card no. XX9117 by 14-06-26", ts))
    }

    @Test
    fun `card issuer payment acknowledgement is still kept`() {
        val r = SmsParser.parse("AD-HDFCBK-S", "We have received payment of Rs 5,000.00 towards your HDFC Bank Credit Card ending 2942.", ts)
        assertTrue(r != null)
    }

    @Test
    fun `credit card UPI spend to a person-like payee is spending, not a transfer`() {
        val r = SmsParser.parse("CP-YESBNK-S", "INR 90.00 spent on YES BANK Card X1006 @UPI_KAVITHA P 06-08-2025 12:41:50 pm. Avl Lmt INR 133,004.88.", ts)!!
        assertNotEquals(Category.TRANSFERS, r.category)
        assertFalse(r.isExcludedFromBudget)
    }

    @Test
    fun `atm withdrawal and own-card refund are not spending`() {
        val atm = SmsParser.parse("AD-HDFCBK-S", "Withdrawn Rs.1500 From HDFC Bank Card x2129 At +WEST MAMBALAM On 2025-08-26:18:51:45 Bal Rs.9446.18", ts)!!
        assertEquals(TransactionType.CASH_WITHDRAWAL, atm.type)
        val excess = SmsParser.parse("JD-HDFCBK-T", "Excess Balance Refunded: Rs.25712.07 has been credited from your HDFC Bank Credit Card ending 2942 to your Bank A/c ending 7011 on 01-09-26.", ts)!!
        assertEquals(TransactionType.TRANSFER, excess.type)
        assertTrue(excess.isExcludedFromBudget)
    }

    @Test
    fun `loan emi debits get the Loans and EMI category`() {
        val emi = SmsParser.parse("VM-HDFCBK-S", "UPDATE: INR 17,306.00 debited from HDFC Bank XX7011 on 07-JAN-26. Info: EMI 166000500 Chq S1660005000031 0126166000500. Avl bal:INR 6,440.99", ts)!!
        assertEquals(Category.LOANS_EMI, emi.category)
        assertEquals("EMI 166000500", emi.merchant)
        val idfc = SmsParser.parse("AD-HDFCBK-S", "PAYMENT ALERT!\nINR 1120.00 deducted from HDFC Bank A/C No 7011 towards IDFC FIRST BANK LTD UMRN: HDFC7010912220008598", ts)!!
        assertEquals(Category.LOANS_EMI, idfc.category)
    }

    @Test
    fun `merchant names are extracted from Axis multi-line and Federal UPI formats`() {
        val axis = SmsParser.parse("AD-AXISBK-S", "Spent INR 299\nAxis Bank Card no. XX9117\n28-10-26 15:32:30 IST\nYOUTUBE CYB\nAvl Limit: INR 91317.76\nNot you? SMS BLOCK 9117", ts)!!
        assertEquals("YOUTUBE CYB", axis.merchant)
        val federal = SmsParser.parse("VD-FEDBNK-S", "Rs 47000.00 sent via UPI on 18-04-2026 at 08:35:01 to Mr Modiyam Chan.Ref:121771752377.Not you? Call 18004251199", ts)!!
        assertEquals("Mr Modiyam Chan", federal.merchant)
    }

    @Test
    fun `payment app has paid you notification is incoming money`() {
        val r = NotificationParser.parse("com.google.android.apps.nbu.paisa.user", "Google Pay", "VARUN has paid you ₹340.00", ts)!!
        assertEquals(TransactionType.CREDIT, r.type)
    }
}

class InvestmentRedemptionTest {
    private val ts = 1_790_000_000_000L

    @Test
    fun `redemption alert is a transfer and fund deposits are not income`() {
        val alert = SmsParser.parse("AD-BNDNMF-S", "Alert! Redemption of Rs.31932.88, from Bandhan Small Cap Fund-Dir-Growth in Folio 5629823, paid via Direct Credit on 20-JAN-2026.", ts)!!
        assertEquals(TransactionType.TRANSFER, alert.type)
        assertTrue(alert.isExcludedFromBudget)
        val deposit = SmsParser.parse("JX-HDFCBK-S", "Update! INR 18,857.95 deposited in HDFC Bank A/c XX7011 on 20-JAN-26 for NEFT Cr-KKBK0000958-MOTILAL OSWAL MUTUAL FUND-NAME-CMS0202671440198.Avl bal INR 52,474.89.", ts)!!
        assertEquals(Category.INVESTMENT, deposit.category)
        assertTrue(deposit.isExcludedFromBudget)
        val purchase = SmsParser.parse("AD-HDFCBK-S", "Sent Rs.2000.00 From HDFC Bank A/C *7011 To MUTUAL FUNDS ICCL On 02/09/26 Ref 624561174075", ts)!!
        assertEquals(Category.INVESTMENT, purchase.category)
    }
}
