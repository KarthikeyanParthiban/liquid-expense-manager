package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionSplit
import com.expensemanager.app.core.model.TransactionStatus
import com.expensemanager.app.core.model.TransactionType

data class CategoryTotal(
    val category: Category,
    val amount: Double,
    val previousAmount: Double,
    /** Share of this month's spend, 0..1. */
    val share: Double
) {
    val change: Double get() = amount - previousAmount
}

data class MonthlyReport(
    val monthStart: Long,
    val monthEnd: Long,
    val income: Double,
    val spend: Double,
    val previousIncome: Double,
    val previousSpend: Double,
    val transactionCount: Int,
    val categories: List<CategoryTotal>,
    val topMerchants: List<Pair<String, Double>>,
    val largestExpense: Transaction?,
    val daysInMonth: Int,
    val budgets: List<BudgetStatus>
) {
    val net: Double get() = income - spend
    /** Share of income kept, or null when there was no income. */
    val savingsRate: Double? get() = if (income > 0) net / income else null
    val dailyAverageSpend: Double get() = if (daysInMonth > 0) spend / daysInMonth else 0.0
    val spendChange: Double get() = spend - previousSpend
}

/**
 * Builds a month summary. Uses the same accounting as the dashboard: spend is debits and card
 * payments minus refunds and reversals; excluded and failed transactions are ignored; split
 * transactions count towards their split categories.
 */
object MonthlyReportBuilder {

    private val SPEND_TYPES = setOf(TransactionType.DEBIT, TransactionType.CARD_PAYMENT)
    private val REFUND_TYPES = setOf(TransactionType.REFUND, TransactionType.REVERSAL)

    fun build(
        monthStart: Long,
        monthEnd: Long,
        /** Days to average over: the whole month, or the days so far for the current month. */
        daysInMonth: Int,
        current: List<Transaction>,
        previous: List<Transaction>,
        splitsByTransaction: Map<String, List<TransactionSplit>>,
        budgetLimits: Map<Category, Double>
    ): MonthlyReport {
        val counted = current.filter(::isCounted)
        val previousCounted = previous.filter(::isCounted)

        val categoryNow = categoryTotals(counted, splitsByTransaction)
        val categoryBefore = categoryTotals(previousCounted, splitsByTransaction)
        val spend = netSpend(counted)

        val categories = categoryNow
            .filterValues { it > 0 }
            .map { (category, amount) ->
                CategoryTotal(category, amount, categoryBefore[category] ?: 0.0, if (spend > 0) amount / spend else 0.0)
            }
            .sortedByDescending { it.amount }

        val topMerchants = counted
            .filter { it.type in SPEND_TYPES && !it.merchantName.isNullOrBlank() }
            .groupBy { it.merchantName!!.trim() }
            .mapValues { (_, txns) -> txns.sumOf { it.amount } }
            .entries.sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        return MonthlyReport(
            monthStart = monthStart,
            monthEnd = monthEnd,
            income = income(counted),
            spend = spend,
            previousIncome = income(previousCounted),
            previousSpend = netSpend(previousCounted),
            transactionCount = current.size,
            categories = categories,
            topMerchants = topMerchants,
            largestExpense = counted.filter { it.type in SPEND_TYPES }.maxByOrNull { it.amount },
            daysInMonth = daysInMonth,
            budgets = BudgetCalculator.statuses(budgetLimits, categoryNow)
        )
    }

    // Unconverted foreign-currency amounts can't be added to rupee totals
    private fun isCounted(t: Transaction) =
        !t.isExcludedFromBudget && t.status != TransactionStatus.FAILED && t.currency == "INR"

    /** Debits and card payments minus refunds and reversals, never below zero (matches the dashboard). */
    private fun netSpend(txns: List<Transaction>): Double =
        (txns.filter { it.type in SPEND_TYPES }.sumOf { it.amount } -
            txns.filter { it.type in REFUND_TYPES }.sumOf { it.amount }).coerceAtLeast(0.0)

    private fun income(txns: List<Transaction>) = txns.filter { it.type == TransactionType.CREDIT }.sumOf { it.amount }

    /** Net spend per category (refunds subtract), honouring splits. */
    fun categoryTotals(
        txns: List<Transaction>,
        splitsByTransaction: Map<String, List<TransactionSplit>>
    ): Map<Category, Double> {
        val totals = mutableMapOf<Category, Double>()
        for (t in txns) {
            val sign = when (t.type) {
                in SPEND_TYPES -> 1.0
                in REFUND_TYPES -> -1.0
                else -> continue
            }
            val splits = splitsByTransaction[t.id]
            if (splits.isNullOrEmpty()) {
                totals.merge(t.category, sign * t.amount, Double::plus)
            } else {
                splits.forEach { totals.merge(it.category, sign * it.amount, Double::plus) }
            }
        }
        return totals.mapValues { it.value.coerceAtLeast(0.0) }
    }
}
