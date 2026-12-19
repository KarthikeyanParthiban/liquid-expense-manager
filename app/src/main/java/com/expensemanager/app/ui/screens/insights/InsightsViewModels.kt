package com.expensemanager.app.ui.screens.insights

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.expensemanager.app.core.insights.BudgetCalculator
import com.expensemanager.app.core.insights.BudgetStatus
import com.expensemanager.app.core.insights.MonthlyReport
import com.expensemanager.app.core.insights.MonthlyReportBuilder
import com.expensemanager.app.core.insights.RecurringDetector
import com.expensemanager.app.core.insights.RecurringPayment
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.util.DateTimeUtils
import com.expensemanager.app.data.repository.BudgetRepository
import com.expensemanager.app.data.repository.TransactionRepository
import com.expensemanager.app.notification.BudgetAlertNotifier
import com.expensemanager.app.widget.WidgetUpdateHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar
import javax.inject.Inject

/** Transactions whose category was a guess, for the user to confirm or correct. */
@HiltViewModel
class ReviewViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    val queue: StateFlow<List<Transaction>> = transactionRepository.getNeedsReview(QUEUE_LIMIT)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    companion object {
        const val QUEUE_LIMIT = 200
    }

    fun confirm(transaction: Transaction) {
        viewModelScope.launch { transactionRepository.markReviewed(transaction.id) }
    }

    /** Sets the category and learns a merchant rule so future SMS from this merchant are right. */
    fun recategorize(transaction: Transaction, category: Category) {
        viewModelScope.launch {
            transactionRepository.updateTransaction(transaction.copy(category = category, isUserEdited = true))
            val merchant = transaction.merchantName?.trim()?.takeIf { it.length >= 3 }
            if (merchant != null) transactionRepository.updateCategoryAndCreateRule(merchant, category)
            WidgetUpdateHelper.updateAllWidgets(context)
        }
    }
}

/** Monthly category budgets with this month's progress. */
@HiltViewModel
class BudgetsViewModel @Inject constructor(
    private val budgetRepository: BudgetRepository,
    transactionRepository: TransactionRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    data class UiState(
        val statuses: List<BudgetStatus> = emptyList(),
        /** Categories with spend this month but no budget, highest spend first. */
        val unbudgeted: List<Pair<Category, Double>> = emptyList()
    )

    private val monthStart = DateTimeUtils.getStartOfMonth()
    private val monthEnd = DateTimeUtils.getEndOfMonth()

    val state: StateFlow<UiState> = combine(
        budgetRepository.getBudgets(),
        transactionRepository.getCategorySpending(monthStart, monthEnd)
    ) { budgets, spending ->
        val spent = spending.associate { Category.fromString(it.category) to it.totalAmount }
        val limits = budgets.associate { it.category to it.monthlyLimit }
        val unbudgeted = Category.entries
            .filter { it !in limits && it != Category.SALARY_INCOME && it != Category.TRANSFERS }
            .map { it to (spent[it] ?: 0.0) }
            .sortedByDescending { it.second }
        UiState(BudgetCalculator.statuses(limits, spent), unbudgeted)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    fun setBudget(category: Category, monthlyLimit: Double) {
        viewModelScope.launch {
            budgetRepository.setBudget(category, monthlyLimit)
            BudgetAlertNotifier.checkAsync(context)
        }
    }
}

/** Subscriptions and other repeating payments found in transaction history. */
@HiltViewModel
class RecurringViewModel @Inject constructor(
    transactionRepository: TransactionRepository
) : ViewModel() {

    val payments: StateFlow<List<RecurringPayment>?> = transactionRepository.getAllTransactions()
        .map<List<Transaction>, List<RecurringPayment>?> { RecurringDetector.detect(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}

/** Month summary with comparison to the previous month. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MonthlyReportViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val budgetRepository: BudgetRepository
) : ViewModel() {

    private val _month = MutableStateFlow(DateTimeUtils.getStartOfMonth())
    val month: StateFlow<Long> = _month.asStateFlow()

    val report: StateFlow<MonthlyReport?> = _month.flatMapLatest { monthStart ->
        val monthEnd = DateTimeUtils.getEndOfMonth(monthStart)
        val prevStart = shift(monthStart, -1)
        val prevEnd = DateTimeUtils.getEndOfMonth(prevStart)
        // For the month in progress, average over the days so far, not the whole month.
        val days = if (monthStart == DateTimeUtils.getStartOfMonth()) {
            Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        } else {
            Calendar.getInstance().apply { timeInMillis = monthStart }.getActualMaximum(Calendar.DAY_OF_MONTH)
        }
        combine(
            transactionRepository.getTransactionsInRange(monthStart, monthEnd),
            transactionRepository.getTransactionsInRange(prevStart, prevEnd),
            transactionRepository.observeAllSplits(),
            budgetRepository.getBudgets()
        ) { current, previous, splits, budgets ->
            MonthlyReportBuilder.build(
                monthStart, monthEnd, days, current, previous, splits,
                budgets.associate { it.category to it.monthlyLimit }
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val canGoForward: Boolean get() = _month.value < DateTimeUtils.getStartOfMonth()

    fun previousMonth() { _month.value = shift(_month.value, -1) }

    fun nextMonth() { if (canGoForward) _month.value = shift(_month.value, 1) }

    private fun shift(monthStart: Long, months: Int): Long =
        DateTimeUtils.getStartOfMonth(Calendar.getInstance().apply {
            timeInMillis = monthStart
            add(Calendar.MONTH, months)
        }.timeInMillis)
}
