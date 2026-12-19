package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category

enum class BudgetLevel { ON_TRACK, WARNING, EXCEEDED }

data class BudgetStatus(
    val category: Category,
    val limit: Double,
    val spent: Double
) {
    val fraction: Double get() = if (limit > 0) spent / limit else 0.0
    val remaining: Double get() = limit - spent
    val level: BudgetLevel get() = BudgetCalculator.levelFor(fraction)
}

object BudgetCalculator {

    /** Share of the budget at which a warning is raised. */
    const val WARNING_THRESHOLD = 0.8

    fun levelFor(fraction: Double): BudgetLevel = when {
        fraction >= 1.0 -> BudgetLevel.EXCEEDED
        fraction >= WARNING_THRESHOLD -> BudgetLevel.WARNING
        else -> BudgetLevel.ON_TRACK
    }

    /** Combines limits with this month's spend per category, most-used budgets first. */
    fun statuses(limits: Map<Category, Double>, spentByCategory: Map<Category, Double>): List<BudgetStatus> =
        limits.filterValues { it > 0 }
            .map { (category, limit) -> BudgetStatus(category, limit, spentByCategory[category] ?: 0.0) }
            .sortedByDescending { it.fraction }

    /**
     * Returns the level to alert about, or null when no alert is due. An alert fires only when a
     * budget moves into a higher level than the one already notified this month.
     */
    fun alertToSend(current: BudgetLevel, alreadyNotified: BudgetLevel?): BudgetLevel? {
        if (current == BudgetLevel.ON_TRACK) return null
        if (alreadyNotified != null && alreadyNotified.ordinal >= current.ordinal) return null
        return current
    }
}
