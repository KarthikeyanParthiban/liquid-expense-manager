package com.expensemanager.app.data.local.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.expensemanager.app.data.local.entity.TransactionEntity
import kotlinx.coroutines.flow.Flow

/** Shared WHERE clause for the searchable / filterable transaction list. */
private const val LIST_FILTER = """
    (:query = ''
        OR merchantName LIKE '%' || :query || '%'
        OR bankName LIKE '%' || :query || '%'
        OR referenceId LIKE '%' || :query || '%'
        OR note LIKE '%' || :query || '%'
        OR category IN (:matchingCategories)
        OR CAST(amount AS TEXT) LIKE '%' || :query || '%')
    AND (:category IS NULL OR category = :category)
    AND (:type IS NULL OR type = :type)
"""

@Dao
interface TransactionDao {

    data class FilterStats(
        val count: Int,
        val total: Double
    )

    /**
     * Paged, filtered transaction list. [sort]: 0 newest, 1 oldest, 2 highest amount, 3 lowest.
     * [matchingCategories] holds the category names whose display name matches [query].
     */
    @Query("""
        SELECT * FROM transactions WHERE $LIST_FILTER
        ORDER BY
            CASE WHEN :sort = 0 THEN timestamp END DESC,
            CASE WHEN :sort = 1 THEN timestamp END ASC,
            CASE WHEN :sort = 2 THEN amount END DESC,
            CASE WHEN :sort = 3 THEN amount END ASC,
            timestamp DESC
    """)
    fun pagedTransactions(
        query: String,
        matchingCategories: List<String>,
        category: String?,
        type: String?,
        sort: Int
    ): PagingSource<Int, TransactionEntity>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0.0) AS total FROM transactions WHERE $LIST_FILTER")
    fun filteredStats(
        query: String,
        matchingCategories: List<String>,
        category: String?,
        type: String?
    ): Flow<FilterStats>

    data class CategorySpending(
        val category: String,
        val totalAmount: Double,
        val count: Int
    )

    data class MonthlySummary(
        val totalExpense: Double,
        val totalIncome: Double,
        val transactionCount: Int
    )

    @Query("SELECT * FROM transactions ORDER BY timestamp DESC")
    fun getAllTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions ORDER BY timestamp DESC")
    suspend fun getAllTransactionsList(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE timestamp BETWEEN :startTime AND :endTime ORDER BY timestamp DESC")
    fun getTransactionsInRange(startTime: Long, endTime: Long): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE accountId = :accountId ORDER BY timestamp DESC")
    fun getTransactionsByAccount(accountId: String): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE category = :category ORDER BY timestamp DESC")
    fun getTransactionsByCategory(category: String): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getTransactionById(id: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE referenceId = :referenceId LIMIT 1")
    suspend fun getTransactionByReference(referenceId: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE timestamp >= :sinceTime")
    suspend fun getTransactionsSince(sinceTime: Long): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE timestamp BETWEEN :startTime AND :endTime")
    suspend fun getTransactionsBetween(startTime: Long, endTime: Long): List<TransactionEntity>

    @Query("""
        SELECT * FROM transactions 
        WHERE (type IN ('DEBIT', 'CARD_PAYMENT'))
          AND (merchantName LIKE '%' || :merchantKeyword || '%' OR :merchantKeyword LIKE '%' || merchantName || '%')
          AND timestamp BETWEEN :startTime AND :endTime
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    suspend fun findMatchingDebitForRefund(
        merchantKeyword: String,
        startTime: Long,
        endTime: Long
    ): TransactionEntity?

    @Query("""
        SELECT 
            MAX(0.0, 
                COALESCE(SUM(CASE WHEN type IN ('DEBIT', 'CARD_PAYMENT') AND isExcludedFromBudget = 0 AND status != 'FAILED' THEN amount ELSE 0 END), 0.0) -
                COALESCE(SUM(CASE WHEN type IN ('REFUND', 'REVERSAL') AND isExcludedFromBudget = 0 AND status != 'FAILED' THEN amount ELSE 0 END), 0.0)
            ) AS totalExpense,
            COALESCE(SUM(CASE WHEN type = 'CREDIT' AND isExcludedFromBudget = 0 AND status != 'FAILED' THEN amount ELSE 0 END), 0.0) AS totalIncome,
            COUNT(*) AS transactionCount
        FROM transactions
        WHERE timestamp BETWEEN :startTime AND :endTime AND currency = 'INR'
    """)
    fun getMonthlySummary(startTime: Long, endTime: Long): Flow<MonthlySummary>

    /** Category totals. Split transactions contribute their split portions instead of one category. */
    @Query("""
        SELECT category, MAX(0.0, SUM(signedAmount)) AS totalAmount, COUNT(*) AS count FROM (
            SELECT t.category AS category,
                CASE WHEN t.type IN ('DEBIT', 'CARD_PAYMENT') THEN t.amount
                     WHEN t.type IN ('REFUND', 'REVERSAL') THEN -t.amount ELSE 0.0 END AS signedAmount
            FROM transactions t
            WHERE t.isExcludedFromBudget = 0 AND t.status != 'FAILED' AND t.currency = 'INR'
              AND t.timestamp BETWEEN :startTime AND :endTime
              AND NOT EXISTS (SELECT 1 FROM transaction_splits sp WHERE sp.transactionId = t.id)
            UNION ALL
            SELECT sp.category AS category,
                CASE WHEN t.type IN ('DEBIT', 'CARD_PAYMENT') THEN sp.amount
                     WHEN t.type IN ('REFUND', 'REVERSAL') THEN -sp.amount ELSE 0.0 END AS signedAmount
            FROM transaction_splits sp INNER JOIN transactions t ON t.id = sp.transactionId
            WHERE t.isExcludedFromBudget = 0 AND t.status != 'FAILED' AND t.currency = 'INR'
              AND t.timestamp BETWEEN :startTime AND :endTime
        )
        GROUP BY category
        HAVING totalAmount > 0
        ORDER BY totalAmount DESC
    """)
    fun getCategorySpendingInRange(startTime: Long, endTime: Long): Flow<List<CategorySpending>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(transaction: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(transactions: List<TransactionEntity>)

    @Update
    suspend fun update(transaction: TransactionEntity)

    @Query("UPDATE transactions SET status = :newStatus WHERE id = :id")
    suspend fun updateStatus(id: String, newStatus: String)

    @Query("UPDATE transactions SET category = :newCategory, isUserEdited = 1 WHERE merchantName LIKE '%' || :merchantKeyword || '%'")
    suspend fun updateCategoryForMerchant(merchantKeyword: String, newCategory: String)

    @Delete
    suspend fun delete(transaction: TransactionEntity)

    /** The most recent transaction on an account strictly before [beforeTime]. */
    @Query("SELECT * FROM transactions WHERE accountId = :accountId AND timestamp < :beforeTime ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestOnAccountBefore(accountId: String, beforeTime: Long): TransactionEntity?

    @Query("DELETE FROM transactions WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: String)

    /**
     * Transactions whose category came from a low-certainty source (ML guess, amount/time prior,
     * or the default fallback) and that the user has not reviewed yet.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE isUserEdited = 0
          AND status != 'FAILED'
          AND isExcludedFromBudget = 0
          AND type IN ('DEBIT', 'CARD_PAYMENT', 'CREDIT')
          AND (category = 'OTHERS'
               OR currency != 'INR'
               OR classificationReason LIKE 'On-Device ML%'
               OR classificationReason LIKE 'Amount prior%'
               OR classificationReason LIKE 'Tier 3%'
               OR classificationReason = 'Default Fallback')
          AND id NOT IN (SELECT transactionId FROM transaction_splits)
        ORDER BY timestamp DESC
        LIMIT :limit
    """)
    fun getNeedsReview(limit: Int = 200): Flow<List<TransactionEntity>>

    @Query("UPDATE transactions SET isUserEdited = 1 WHERE id = :id")
    suspend fun markReviewed(id: String)

    @Query("DELETE FROM transactions")
    suspend fun clearAll()
}
