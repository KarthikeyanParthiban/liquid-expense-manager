package com.expensemanager.app.ui.screens.transactions

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.data.repository.TransactionRepository
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.insertSeparators
import androidx.paging.map
import com.expensemanager.app.core.util.DateTimeUtils
import com.expensemanager.app.data.local.dao.TransactionDao
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface TransactionListItem {
    data class Header(val date: String) : TransactionListItem
    data class Row(val transaction: Transaction) : TransactionListItem
}

enum class TransactionSortOption(val displayName: String) {
    NEWEST_FIRST("Newest"),
    OLDEST_FIRST("Oldest"),
    AMOUNT_HIGH_TO_LOW("Highest Amount"),
    AMOUNT_LOW_TO_HIGH("Lowest Amount")
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class TransactionsViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow<Category?>(null)
    val selectedCategory: StateFlow<Category?> = _selectedCategory.asStateFlow()

    private val _selectedType = MutableStateFlow<TransactionType?>(null)
    val selectedType: StateFlow<TransactionType?> = _selectedType.asStateFlow()

    private val _selectedSortOption = MutableStateFlow(TransactionSortOption.NEWEST_FIRST)
    val selectedSortOption: StateFlow<TransactionSortOption> = _selectedSortOption.asStateFlow()

    private val _selectedTransactionForEdit = MutableStateFlow<Transaction?>(null)
    val selectedTransactionForEdit: StateFlow<Transaction?> = _selectedTransactionForEdit.asStateFlow()

    private val listFilter = combine(
        _searchQuery.debounce { if (it.isEmpty()) 0L else 250L }.distinctUntilChanged(),
        _selectedCategory,
        _selectedType,
        _selectedSortOption
    ) { query, category, type, sort ->
        TransactionRepository.ListFilter(query, category, type, sort.ordinal)
    }.distinctUntilChanged()

    /** Paged list; when sorted by time, date headers are inserted between days. */
    val pagedItems: Flow<PagingData<TransactionListItem>> = listFilter
        .flatMapLatest { filter ->
            val timeSorted = filter.sortIndex == TransactionSortOption.NEWEST_FIRST.ordinal ||
                filter.sortIndex == TransactionSortOption.OLDEST_FIRST.ordinal
            transactionRepository.getPagedTransactions(filter).map { paging ->
                val rows = paging.map<Transaction, TransactionListItem> { TransactionListItem.Row(it) }
                if (!timeSorted) rows else rows.insertSeparators { before, after ->
                    val afterDate = (after as? TransactionListItem.Row)?.let { DateTimeUtils.formatDate(it.transaction.timestamp) }
                    val beforeDate = (before as? TransactionListItem.Row)?.let { DateTimeUtils.formatDate(it.transaction.timestamp) }
                    if (afterDate != null && afterDate != beforeDate) TransactionListItem.Header(afterDate) else null
                }
            }
        }
        .cachedIn(viewModelScope)

    val filterStats: StateFlow<TransactionDao.FilterStats> = listFilter
        .flatMapLatest { transactionRepository.getFilteredStats(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TransactionDao.FilterStats(0, 0.0))

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectCategory(category: Category?) {
        _selectedCategory.value = if (_selectedCategory.value == category) null else category
    }

    fun selectType(type: TransactionType?) {
        _selectedType.value = if (_selectedType.value == type) null else type
    }

    fun setSortOption(sortOption: TransactionSortOption) {
        _selectedSortOption.value = sortOption
    }

    fun clearAllFilters() {
        _searchQuery.value = ""
        _selectedCategory.value = null
        _selectedType.value = null
        _selectedSortOption.value = TransactionSortOption.NEWEST_FIRST
    }

    fun openTransactionDetail(transaction: Transaction) {
        _selectedTransactionForEdit.value = transaction
    }

    fun closeTransactionDetail() {
        _selectedTransactionForEdit.value = null
    }

    fun updateTransaction(transaction: Transaction, applyRuleToMerchant: Boolean = false) {
        viewModelScope.launch {
            // Always persist the isUserEdited flag on manual edits
            val editedTransaction = transaction.copy(isUserEdited = true)
            transactionRepository.updateTransaction(editedTransaction)

            // Auto-promote every category correction to a MerchantRule so future SMS
            // from the same merchant are classified correctly without user intervention.
            // The checkbox in the UI is kept for UX transparency but is no longer the gate —
            // we always create the rule when a merchant name is present and the user saved.
            val merchantKey = editedTransaction.merchantName
                ?.trim()
                ?.takeIf { it.isNotBlank() && it.length >= 3 }

            if (merchantKey != null) {
                transactionRepository.updateCategoryAndCreateRule(
                    merchantKeyword = merchantKey,
                    newCategory = editedTransaction.category
                )
            }

            closeTransactionDetail()
        }
    }

    fun observeSplits(transactionId: String): Flow<List<com.expensemanager.app.core.model.TransactionSplit>> =
        transactionRepository.observeSplits(transactionId)

    /** Saves (or with an empty list, removes) the category split of a transaction. */
    fun saveSplits(transaction: Transaction, portions: List<Pair<Category, Double>>) {
        viewModelScope.launch {
            transactionRepository.saveSplits(transaction, portions)
        }
    }

    fun deleteTransaction(id: String) {
        viewModelScope.launch {
            transactionRepository.deleteTransaction(id)
            closeTransactionDetail()
        }
    }
}
