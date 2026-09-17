package com.expensemanager.app.email

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionStatus
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.parser.DeduplicationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class EmailTransactionParserTest {

    @Test
    fun `test HDFC Bank debit alert email parsing`() {
        val from = "HDFC Bank Alerts <alerts@hdfcbank.net>"
        val subject = "Transaction alert for your HDFC Bank A/C 4589"
        val body = "Dear Customer, INR 1,450.00 has been debited from your A/C ending 4589 on 17-Sep-26 at Zomato via UPI. Avl Bal: INR 34,210.50. Ref: 629104812390."
        val timestamp = 1758100000000L

        val result = EmailTransactionParser.parse(
            messageId = "msg_hdfc_01",
            fromHeader = from,
            subject = subject,
            bodyText = body,
            timestamp = timestamp
        )

        assertNotNull(result)
        assertEquals(1450.00, result!!.amount, 0.01)
        assertEquals("HDFC Bank", result.bankName)
        assertEquals("4589", result.accountMask)
        assertEquals("Zomato", result.merchant)
        assertEquals(Category.FOOD, result.category)
        assertEquals("629104812390", result.referenceId)
        assertEquals(34210.50, result.balanceAfter ?: 0.0, 0.01)
        assertEquals(TransactionType.DEBIT, result.type)
    }

    @Test
    fun `test ICICI Bank credit card swipe email parsing`() {
        val from = "ICICI Bank Credit Cards <credit_cards@icicibank.com>"
        val subject = "Transaction Alert: Your ICICI Bank Credit Card ending 8021"
        val body = "Dear Cardmember, INR 3,899.00 was spent on your ICICI Bank Credit Card ending 8021 at Croma on 17-Sep-26. Avail Limit: INR 85,000.00."
        val timestamp = 1758100000000L

        val result = EmailTransactionParser.parse(
            messageId = "msg_icici_02",
            fromHeader = from,
            subject = subject,
            bodyText = body,
            timestamp = timestamp
        )

        assertNotNull(result)
        assertEquals(3899.00, result!!.amount, 0.01)
        assertEquals("ICICI Bank", result.bankName)
        assertEquals("8021", result.accountMask)
        assertEquals(Category.SHOPPING, result.category)
        assertEquals(TransactionType.DEBIT, result.type)
        // For credit cards, limit is not saved as deposit balance
        assertNull(result.balanceAfter)
    }

    @Test
    fun `test SBI UPI transaction email parsing`() {
        val from = "SBI Notification <donotreply@sbi.co.in>"
        val subject = "Debit Notification for SBI A/C 7721"
        val body = "Dear SBI User, your A/C ending 7721 is debited by Rs. 250.00 on 17-Sep-26 transferred to Chai Point ref no 882910394019. Bal: Rs. 5,420.00."
        val timestamp = 1758100000000L

        val result = EmailTransactionParser.parse(
            messageId = "msg_sbi_03",
            fromHeader = from,
            subject = subject,
            bodyText = body,
            timestamp = timestamp
        )

        assertNotNull(result)
        assertEquals(250.00, result!!.amount, 0.01)
        assertEquals("SBI", result.bankName)
        assertEquals("7721", result.accountMask)
        assertEquals(TransactionType.DEBIT, result.type)
        assertEquals(5420.00, result.balanceAfter ?: 0.0, 0.01)
    }

    @Test
    fun `test Swiggy order confirmation receipt email parsing`() {
        val from = "Swiggy Orders <no-reply@swiggy.in>"
        val subject = "Order confirmed: Meghana Foods"
        val body = "Thank you for your order with Swiggy! Paid INR 425.00 via Google Pay. Order #SWG984210."
        val timestamp = 1758100000000L

        val result = EmailTransactionParser.parse(
            messageId = "msg_swiggy_04",
            fromHeader = from,
            subject = subject,
            bodyText = body,
            timestamp = timestamp
        )

        assertNotNull(result)
        assertEquals(425.00, result!!.amount, 0.01)
        assertEquals("Swiggy", result.merchant)
        assertEquals(Category.FOOD, result.category)
        assertEquals(TransactionType.DEBIT, result.type)
    }

    @Test
    fun `test non-financial and promotional emails are filtered out`() {
        val timestamp = 1758100000000L

        // 1. OTP email
        val otpResult = EmailTransactionParser.parse(
            messageId = "msg_otp",
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "Your One Time Password (OTP) for NetBanking",
            bodyText = "Your One Time Password for login is 948120. Valid for 5 minutes. Do not share.",
            timestamp = timestamp
        )
        assertNull(otpResult)

        // 2. Pre-approved loan offer
        val loanResult = EmailTransactionParser.parse(
            messageId = "msg_loan",
            fromHeader = "ICICI Bank <offers@icicibank.com>",
            subject = "Exclusive Loan Offer Just For You",
            bodyText = "Congratulations! You are eligible for a pre-approved personal loan up to Rs. 5,00,000 at special interest rate. Apply now.",
            timestamp = timestamp
        )
        assertNull(loanResult)

        // 3. E-statement notification without debits
        val stmtResult = EmailTransactionParser.parse(
            messageId = "msg_stmt",
            fromHeader = "SBI Card <statements@sbicard.com>",
            subject = "Your SBI Card Monthly Statement is Ready",
            bodyText = "Dear Cardholder, your monthly statement is generated and password is your DOB.",
            timestamp = timestamp
        )
        assertNull(stmtResult)
    }

    @Test
    fun `test cross-channel deduplication between email and existing SMS transaction`() {
        val timestamp = 1758100000000L

        // Simulated existing transaction created from bank SMS
        val existingSmsTransaction = Transaction(
            id = UUID.randomUUID().toString(),
            rawSmsId = 101L,
            sender = "HDFCBK",
            amount = 1450.00,
            currency = "INR",
            type = TransactionType.DEBIT,
            status = TransactionStatus.COMPLETED,
            category = Category.FOOD,
            merchantName = "Zomato",
            accountId = "HDFC_Bank_4589",
            bankName = "HDFC Bank",
            accountMask = "4589",
            referenceId = "629104812390",
            balanceAfter = 34210.50,
            timestamp = timestamp
        )

        // Incoming email parsed result for the exact same transaction
        val parsedEmailResult = EmailTransactionParser.parse(
            messageId = "email_hdfc_zomato",
            fromHeader = "HDFC Bank Alerts <alerts@hdfcbank.net>",
            subject = "Transaction alert for your HDFC Bank A/C 4589",
            bodyText = "Dear Customer, INR 1,450.00 has been debited from your A/C ending 4589 on 17-Sep-26 at Zomato via UPI. Avl Bal: INR 34,210.50. Ref: 629104812390.",
            timestamp = timestamp + 15000L // Arrives 15 seconds after SMS
        )

        assertNotNull(parsedEmailResult)

        // Run DeduplicationEngine check
        val dedupResult = DeduplicationEngine.checkDuplicate(
            candidate = parsedEmailResult!!,
            existingTransactions = listOf(existingSmsTransaction)
        )

        // Assert that DeduplicationEngine recognizes it as an ExactDuplicate (not a new Unique charge)
        assertTrue(
            "Expected ExactDuplicate, but got $dedupResult",
            dedupResult is DeduplicationEngine.DeduplicationResult.ExactDuplicate
        )
    }
}
