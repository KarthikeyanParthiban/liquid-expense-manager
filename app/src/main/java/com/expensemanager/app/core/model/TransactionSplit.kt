package com.expensemanager.app.core.model

/** One category portion of a split transaction. */
data class TransactionSplit(
    val id: String,
    val transactionId: String,
    val category: Category,
    val amount: Double,
    val note: String? = null
)
