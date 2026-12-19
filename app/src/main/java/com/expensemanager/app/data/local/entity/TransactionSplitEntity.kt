package com.expensemanager.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One category portion of a split transaction. When a transaction has splits, category totals use
 * the splits instead of the transaction's own category. Split amounts always add up to the
 * transaction amount (enforced in TransactionRepository.saveSplits).
 *
 * No SQL foreign key: transactions are written with REPLACE, which would cascade-delete splits.
 * The repository removes splits explicitly when a transaction is deleted.
 */
@Entity(
    tableName = "transaction_splits",
    indices = [Index("transactionId")]
)
data class TransactionSplitEntity(
    @PrimaryKey val id: String,
    val transactionId: String,
    val category: String,
    val amount: Double,
    val note: String? = null
)
