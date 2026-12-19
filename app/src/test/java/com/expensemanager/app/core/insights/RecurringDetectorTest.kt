package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecurringDetectorTest {

    @Test
    fun `monthly subscription is detected with next date`() {
        val txns = listOf(0, 31, 59, 90).mapIndexed { i, d -> txn("n$i", 649.0, d, merchant = "NETFLIX.COM") }
        val now = JAN_1_2026 + 95 * DAY
        val result = RecurringDetector.detect(txns, now)
        assertEquals(1, result.size)
        val r = result.first()
        assertEquals(Cadence.MONTHLY, r.cadence)
        assertEquals(649.0, r.typicalAmount, 0.001)
        assertTrue(r.isFixedAmount)
        assertTrue(r.isActive)
        assertEquals(JAN_1_2026 + 120 * DAY, r.nextExpected)
    }

    @Test
    fun `irregular purchases are not recurring`() {
        val txns = listOf(0, 3, 40, 41, 90).mapIndexed { i, d -> txn("s$i", 300.0 + i * 50, d, merchant = "Swiggy") }
        assertTrue(RecurringDetector.detect(txns, JAN_1_2026 + 100 * DAY).isEmpty())
    }

    @Test
    fun `needs at least three charges and ignores credits`() {
        val two = listOf(0, 30).mapIndexed { i, d -> txn("a$i", 199.0, d, merchant = "Spotify") }
        val credits = listOf(0, 30, 60).mapIndexed { i, d -> txn("c$i", 50000.0, d, merchant = "Employer", type = TransactionType.CREDIT) }
        assertTrue(RecurringDetector.detect(two + credits, JAN_1_2026 + 61 * DAY).isEmpty())
    }

    @Test
    fun `stopped subscription is flagged inactive`() {
        val txns = listOf(0, 30, 60).mapIndexed { i, d -> txn("p$i", 299.0, d, merchant = "Prime Video") }
        val r = RecurringDetector.detect(txns, JAN_1_2026 + 200 * DAY).single()
        assertFalse(r.isActive)
    }

    @Test
    fun `merchant names with order numbers group together`() {
        assertEquals(RecurringDetector.merchantKey("JIO 48291"), RecurringDetector.merchantKey("Jio 11"))
    }
}
