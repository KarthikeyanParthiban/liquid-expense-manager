package com.expensemanager.app.email

import android.content.Context
import com.expensemanager.app.data.repository.TransactionRepository
import com.expensemanager.app.widget.WidgetUpdateHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class EmailSyncProgressState(
    val isSyncing: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val importedCount: Int = 0,
    val errorMessage: String? = null,
    val lastSyncSuccessTime: Long = 0L
)

class EmailSyncManager(
    private val context: Context,
    private val authManager: GmailAuthManager,
    private val apiClient: GmailApiClient,
    private val transactionRepository: TransactionRepository
) {

    private val _syncState = MutableStateFlow(EmailSyncProgressState())
    val syncState: StateFlow<EmailSyncProgressState> = _syncState.asStateFlow()

    companion object {
        /** Bodies of the built-in demo emails; used to purge copies stored by older versions. */
        val SAMPLE_BODIES = listOf(
            "INR 1,450.00 has been debited from your A/C ending 4589 on 17-Sep-26 at Zomato",
            "INR 3,899.00 was spent on your ICICI Bank Credit Card ending 8021 at Croma Electronics",
            "Paid INR 425.00 for order with Swiggy from Meghana Foods using Google Pay"
        )

        fun isSample(rawBody: String?): Boolean = rawBody != null && SAMPLE_BODIES.any { rawBody.contains(it) }

        const val FINANCIAL_SEARCH_QUERY_BASE =
            "from:(hdfcbank.net OR icicibank.com OR sbi.co.in OR sbicard.com OR axisbank.com OR kotak.com OR idfcfirstbank.com OR americanexpress.com OR aexp.com OR indusind.com OR rblbank.com OR yesbank.in OR cred.club OR paytm.com OR swiggy.in OR zomato.com OR amazon.in) (debited OR credited OR spent OR payment OR alert OR order OR inr OR rs)"
    }

    suspend fun syncEmails(activityContext: Context = context): Result<Int> = withContext(Dispatchers.IO) {
        if (_syncState.value.isSyncing) {
            return@withContext Result.failure(IllegalStateException("Email sync is already running."))
        }

        _syncState.value = EmailSyncProgressState(isSyncing = true, current = 0, total = 0, importedCount = 0)

        val tokenResult = authManager.getAccessToken(activityContext)
        if (tokenResult.isFailure) {
            val error = tokenResult.exceptionOrNull()
            val msg = error?.localizedMessage ?: "Failed to acquire Google OAuth access token."
            _syncState.value = _syncState.value.copy(isSyncing = false, errorMessage = msg)
            return@withContext Result.failure(Exception(msg, error))
        }

        val accessToken = tokenResult.getOrThrow()
        val windowDays = authManager.authState.value.syncWindowDays
        val query = "$FINANCIAL_SEARCH_QUERY_BASE newer_than:${windowDays}d"

        try {
            val searchResult = apiClient.searchMessages(accessToken, query, maxResults = 50)
            if (searchResult.isFailure) {
                val error = searchResult.exceptionOrNull()
                val msg = error?.localizedMessage ?: "Error searching Gmail messages."
                _syncState.value = _syncState.value.copy(isSyncing = false, errorMessage = msg)
                return@withContext Result.failure(Exception(msg, error))
            }

            val messages = searchResult.getOrNull()?.messages ?: emptyList()
            val total = messages.size

            _syncState.value = _syncState.value.copy(total = total)

            if (total == 0) {
                val now = System.currentTimeMillis()
                authManager.setLastSyncTimestamp(now)
                _syncState.value = EmailSyncProgressState(
                    isSyncing = false,
                    current = 0,
                    total = 0,
                    importedCount = 0,
                    lastSyncSuccessTime = now
                )
                return@withContext Result.success(0)
            }

            val rules = transactionRepository.getAllRulesSnapshot()
            var importedCount = 0

            for ((index, summary) in messages.withIndex()) {
                _syncState.value = _syncState.value.copy(current = index + 1)

                val messageDetailResult = apiClient.fetchMessage(accessToken, summary.id)
                if (messageDetailResult.isSuccess) {
                    val detail = messageDetailResult.getOrThrow()
                    val parsed = EmailTransactionParser.parse(
                        messageId = detail.id,
                        fromHeader = detail.from,
                        subject = detail.subject,
                        bodyText = detail.bodyText,
                        timestamp = detail.internalDate,
                        userRules = rules
                    )

                    if (parsed != null) {
                        transactionRepository.processAndSaveSms(parsed)
                        importedCount++

                        val balanceUpdate = EmailTransactionParser.extractBalanceUpdate(
                            fromHeader = detail.from,
                            subject = detail.subject,
                            bodyText = detail.bodyText,
                            timestamp = detail.internalDate
                        )
                        if (balanceUpdate != null) {
                            transactionRepository.processBalanceUpdate(balanceUpdate)
                        }
                    }
                }
            }

            val now = System.currentTimeMillis()
            authManager.setLastSyncTimestamp(now)
            WidgetUpdateHelper.updateAllWidgets(context)

            _syncState.value = EmailSyncProgressState(
                isSyncing = false,
                current = total,
                total = total,
                importedCount = importedCount,
                lastSyncSuccessTime = now
            )

            Result.success(importedCount)
        } catch (e: Exception) {
            _syncState.value = _syncState.value.copy(
                isSyncing = false,
                errorMessage = e.localizedMessage ?: "Unexpected error during email sync."
            )
            Result.failure(e)
        }
    }

    /**
     * Simulates receiving realistic bank transaction emails for instant offline testing and verification.
     */
    suspend fun simulateSampleEmailSync(): Int = withContext(Dispatchers.IO) {
        val rules = transactionRepository.getAllRulesSnapshot()
        val now = System.currentTimeMillis()

        val sampleEmails = listOf(
            SampleEmail(
                from = "HDFC Bank Alerts <alerts@hdfcbank.net>",
                subject = "Transaction alert for your HDFC Bank A/C 4589",
                body = "Dear Customer, INR 1,450.00 has been debited from your A/C ending 4589 on 17-Sep-26 at Zomato via UPI. Avl Bal: INR 34,210.50. Ref: 629104812390.",
                timestamp = now - 3600000L
            ),
            SampleEmail(
                from = "ICICI Bank Credit Cards <credit_cards@icicibank.com>",
                subject = "Transaction Alert: Your ICICI Bank Credit Card ending 8021",
                body = "Dear Cardmember, INR 3,899.00 was spent on your ICICI Bank Credit Card ending 8021 at Croma Electronics on 17-Sep-26. Avail Limit: INR 85,000.00.",
                timestamp = now - 7200000L
            ),
            SampleEmail(
                from = "Swiggy Order <no-reply@swiggy.in>",
                subject = "Your Swiggy order confirmation #SWG-984210",
                body = "Order confirmed! Paid INR 425.00 for order with Swiggy from Meghana Foods using Google Pay. Txn ID: SWG984210.",
                timestamp = now - 1800000L
            )
        )

        var count = 0
        for (sample in sampleEmails) {
            val parsed = EmailTransactionParser.parse(
                messageId = "sample_${System.currentTimeMillis()}_$count",
                fromHeader = sample.from,
                subject = sample.subject,
                bodyText = sample.body,
                timestamp = sample.timestamp,
                userRules = rules
            )
            // Preview only: the samples are demo data and must never be stored as real transactions.
            if (parsed != null) count++
        }

        count
    }

    private data class SampleEmail(
        val from: String,
        val subject: String,
        val body: String,
        val timestamp: Long
    )
}
