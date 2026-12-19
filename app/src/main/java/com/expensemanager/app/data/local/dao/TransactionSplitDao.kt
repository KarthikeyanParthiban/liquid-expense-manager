package com.expensemanager.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.expensemanager.app.data.local.entity.TransactionSplitEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionSplitDao {
    @Query("SELECT * FROM transaction_splits WHERE transactionId = :transactionId")
    fun observeForTransaction(transactionId: String): Flow<List<TransactionSplitEntity>>

    @Query("SELECT * FROM transaction_splits WHERE transactionId = :transactionId")
    suspend fun getForTransaction(transactionId: String): List<TransactionSplitEntity>

    @Query("SELECT * FROM transaction_splits")
    fun observeAll(): Flow<List<TransactionSplitEntity>>

    @Query("SELECT * FROM transaction_splits")
    suspend fun getAllSnapshot(): List<TransactionSplitEntity>

    @Query("SELECT DISTINCT transactionId FROM transaction_splits")
    fun observeSplitTransactionIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(splits: List<TransactionSplitEntity>)

    @Query("DELETE FROM transaction_splits WHERE transactionId = :transactionId")
    suspend fun deleteForTransaction(transactionId: String)

    /** Replaces all splits of one transaction atomically. An empty list removes the split. */
    @Transaction
    suspend fun replaceForTransaction(transactionId: String, splits: List<TransactionSplitEntity>) {
        deleteForTransaction(transactionId)
        if (splits.isNotEmpty()) insertAll(splits)
    }

    @Query("DELETE FROM transaction_splits")
    suspend fun clearAll()
}
