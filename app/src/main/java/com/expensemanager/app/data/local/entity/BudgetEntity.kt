package com.expensemanager.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A monthly spending limit for one category. */
@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey val category: String,
    val monthlyLimit: Double,
    val updatedAt: Long = System.currentTimeMillis()
)
