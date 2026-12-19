package com.expensemanager.app.data.repository

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.data.local.dao.BudgetDao
import com.expensemanager.app.data.local.entity.BudgetEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class Budget(val category: Category, val monthlyLimit: Double)

class BudgetRepository(private val budgetDao: BudgetDao) {

    fun getBudgets(): Flow<List<Budget>> =
        budgetDao.getAll().map { list -> list.map { Budget(Category.fromString(it.category), it.monthlyLimit) } }

    suspend fun getBudgetsSnapshot(): List<Budget> =
        budgetDao.getAllSnapshot().map { Budget(Category.fromString(it.category), it.monthlyLimit) }

    /** Sets a monthly limit for [category]; a limit of zero or less removes the budget. */
    suspend fun setBudget(category: Category, monthlyLimit: Double) {
        if (monthlyLimit <= 0.0) budgetDao.delete(category.name)
        else budgetDao.upsert(BudgetEntity(category.name, monthlyLimit))
    }
}
