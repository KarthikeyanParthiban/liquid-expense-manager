package com.expensemanager.app.core.insights

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionType

internal const val DAY = 24L * 60 * 60 * 1000
internal const val JAN_1_2026 = 1767225600000L // 2026-01-01T00:00:00Z

internal fun txn(
    id: String,
    amount: Double,
    daysFromStart: Int,
    merchant: String? = "Shop",
    type: TransactionType = TransactionType.DEBIT,
    category: Category = Category.SHOPPING,
    excluded: Boolean = false
) = Transaction(
    id = id, rawSmsId = null, sender = "AD-HDFCBK", amount = amount, type = type, category = category,
    merchantName = merchant, accountId = "acc", bankName = "HDFC Bank", accountMask = "1234",
    referenceId = null, balanceAfter = null, timestamp = JAN_1_2026 + daysFromStart * DAY,
    isExcludedFromBudget = excluded
)
