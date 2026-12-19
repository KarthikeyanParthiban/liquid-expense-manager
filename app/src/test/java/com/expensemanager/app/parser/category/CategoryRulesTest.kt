package com.expensemanager.app.parser.category

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.parser.CategoryClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryRulesTest {

    private fun ctx(
        merchant: String? = null,
        body: String = "",
        type: TransactionType = TransactionType.DEBIT,
        rules: List<MerchantRule> = emptyList(),
        amount: Double = 0.0
    ) = ClassificationContext.create(merchant, body, type, rules, amount, "INR", 0L)

    @Test
    fun `user rule wins over every other rule`() {
        val c = ctx(
            merchant = "Swiggy",
            body = "Rs 300 spent at Swiggy",
            rules = listOf(MerchantRule("swiggy", Category.ENTERTAINMENT))
        )
        val result = CategoryClassifier.classifyWithReason(c.rawMerchant, c.messageBody, c.transactionType, c.userRules)
        assertEquals(Category.ENTERTAINMENT, result.category)
    }

    @Test
    fun `fees rule fires only on fee wording`() {
        assertEquals(Category.FEES_CHARGES, CategoryRules.FeesAndCharges.evaluate(ctx(body = "Late fee of Rs 500 levied"))?.category)
        assertNull(CategoryRules.FeesAndCharges.evaluate(ctx(body = "Rs 500 spent at Dominos")))
    }

    @Test
    fun `income rule ignores debits and treats cashback as others`() {
        assertNull(CategoryRules.Income.evaluate(ctx(body = "salary", type = TransactionType.DEBIT)))
        assertEquals(Category.OTHERS, CategoryRules.Income.evaluate(ctx(body = "cashback credited", type = TransactionType.CREDIT))?.category)
    }

    @Test
    fun `jio rule does not match ajio`() {
        assertNull(CategoryRules.Jio.evaluate(ctx(merchant = "AJIO", body = "spent at ajio")))
        assertEquals(Category.GROCERIES, CategoryRules.Jio.evaluate(ctx(merchant = "JioMart"))?.category)
    }

    @Test
    fun `vpa tokens resolve gateway handles`() {
        assertEquals(Category.FOOD, CategoryRules.VpaTokens.evaluate(ctx(merchant = "dominos.rzp@icici"))?.category)
    }

    @Test
    fun `default order starts with user rules and ends with the amount prior`() {
        val order = CategoryRules.DEFAULT_ORDER
        assertEquals(CategoryRules.UserRules, order.first())
        assertEquals(CategoryRules.AmountTimePrior, order.last())
        assertTrue(order.indexOf(CategoryRules.FeesAndCharges) < order.indexOf(CategoryRules.BodyKeywords))
    }
}
