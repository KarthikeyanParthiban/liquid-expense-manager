package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.TransactionSplit
import com.expensemanager.app.core.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonthlyReportBuilderTest {

    private val start = JAN_1_2026
    private val end = JAN_1_2026 + 31 * DAY - 1

    @Test
    fun `income spend net and savings rate`() {
        val current = listOf(
            txn("salary", 50000.0, 1, merchant = "Employer", type = TransactionType.CREDIT, category = Category.SALARY_INCOME),
            txn("food", 2000.0, 2, merchant = "Swiggy", category = Category.FOOD),
            txn("shop", 8000.0, 3, merchant = "Amazon", category = Category.SHOPPING),
            txn("refund", 1000.0, 4, merchant = "Amazon", type = TransactionType.REFUND, category = Category.SHOPPING),
            txn("cc-bill", 20000.0, 5, merchant = "CRED", category = Category.TRANSFERS, excluded = true)
        )
        val previous = listOf(txn("old", 5000.0, -10, category = Category.FOOD))
        val report = MonthlyReportBuilder.build(start, end, 31, current, previous, emptyMap(), mapOf(Category.FOOD to 2500.0))

        assertEquals(50000.0, report.income, 0.01)
        assertEquals(9000.0, report.spend, 0.01)
        assertEquals(41000.0, report.net, 0.01)
        assertEquals(0.82, report.savingsRate!!, 0.001)
        assertEquals(5000.0, report.previousSpend, 0.01)
        assertEquals(listOf(Category.SHOPPING, Category.FOOD), report.categories.map { it.category })
        assertEquals(7000.0, report.categories[0].amount, 0.01)
        assertEquals(-3000.0, report.categories[1].change, 0.01)
        assertEquals("shop", report.largestExpense?.id)
        assertEquals("Amazon", report.topMerchants.first().first)
        assertEquals(BudgetLevel.WARNING, report.budgets.single().level)
    }

    @Test
    fun `split transactions count towards split categories`() {
        val bigBasket = txn("bb", 1000.0, 2, merchant = "Supermarket", category = Category.GROCERIES)
        val splits = mapOf("bb" to listOf(
            TransactionSplit("1", "bb", Category.GROCERIES, 600.0),
            TransactionSplit("2", "bb", Category.PERSONAL, 400.0)
        ))
        val totals = MonthlyReportBuilder.categoryTotals(listOf(bigBasket), splits)
        assertEquals(600.0, totals[Category.GROCERIES]!!, 0.01)
        assertEquals(400.0, totals[Category.PERSONAL]!!, 0.01)
    }

    @Test
    fun `no income means no savings rate`() {
        val report = MonthlyReportBuilder.build(start, end, 31, listOf(txn("a", 100.0, 1)), emptyList(), emptyMap(), emptyMap())
        assertNull(report.savingsRate)
    }
}
