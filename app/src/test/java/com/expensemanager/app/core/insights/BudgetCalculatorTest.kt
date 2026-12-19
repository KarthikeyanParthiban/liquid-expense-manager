package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BudgetCalculatorTest {

    @Test
    fun `levels switch at 80 and 100 percent`() {
        assertEquals(BudgetLevel.ON_TRACK, BudgetCalculator.levelFor(0.79))
        assertEquals(BudgetLevel.WARNING, BudgetCalculator.levelFor(0.8))
        assertEquals(BudgetLevel.EXCEEDED, BudgetCalculator.levelFor(1.0))
    }

    @Test
    fun `statuses are sorted by how much of the budget is used`() {
        val statuses = BudgetCalculator.statuses(
            mapOf(Category.FOOD to 1000.0, Category.SHOPPING to 2000.0, Category.TRANSPORT to 0.0),
            mapOf(Category.FOOD to 500.0, Category.SHOPPING to 1900.0)
        )
        assertEquals(listOf(Category.SHOPPING, Category.FOOD), statuses.map { it.category })
        assertEquals(500.0, statuses[1].remaining, 0.001)
    }

    @Test
    fun `alerts fire once per level and only when escalating`() {
        assertNull(BudgetCalculator.alertToSend(BudgetLevel.ON_TRACK, null))
        assertEquals(BudgetLevel.WARNING, BudgetCalculator.alertToSend(BudgetLevel.WARNING, null))
        assertNull(BudgetCalculator.alertToSend(BudgetLevel.WARNING, BudgetLevel.WARNING))
        assertEquals(BudgetLevel.EXCEEDED, BudgetCalculator.alertToSend(BudgetLevel.EXCEEDED, BudgetLevel.WARNING))
        assertNull(BudgetCalculator.alertToSend(BudgetLevel.WARNING, BudgetLevel.EXCEEDED))
    }
}
