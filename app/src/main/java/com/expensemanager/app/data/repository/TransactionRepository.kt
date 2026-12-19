package com.expensemanager.app.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.ParsedSmsResult
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionStatus
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.data.local.dao.AccountDao
import com.expensemanager.app.data.local.dao.MerchantRuleDao
import com.expensemanager.app.data.local.dao.TransactionDao
import com.expensemanager.app.data.local.dao.TransactionSplitDao
import com.expensemanager.app.data.local.entity.TransactionSplitEntity
import com.expensemanager.app.core.model.TransactionSplit
import com.expensemanager.app.data.local.entity.AccountEntity
import com.expensemanager.app.data.local.entity.MerchantRuleEntity
import com.expensemanager.app.data.local.entity.TransactionEntity
import com.expensemanager.app.parser.BankPatterns
import com.expensemanager.app.parser.DeduplicationEngine
import com.expensemanager.app.parser.ReconciliationEngine
import com.expensemanager.app.parser.HistoryReconciler
import com.expensemanager.app.core.model.AccountType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class TransactionRepository(
    private val transactionDao: TransactionDao,
    private val accountDao: AccountDao,
    private val merchantRuleDao: MerchantRuleDao,
    private val splitDao: TransactionSplitDao
) {
    private val processingMutex = Mutex()

    fun getAllTransactions(): Flow<List<Transaction>> =
        transactionDao.getAllTransactions().map { entities -> entities.map { it.toDomain() } }

    /** Filter arguments for the paged transaction list. */
    data class ListFilter(
        val query: String = "",
        val category: Category? = null,
        val type: TransactionType? = null,
        val sortIndex: Int = 0
    ) {
        val trimmedQuery: String get() = query.trim()
        val matchingCategoryNames: List<String>
            get() = if (trimmedQuery.isEmpty()) emptyList() else Category.entries
                .filter { it.displayName.contains(trimmedQuery, ignoreCase = true) }
                .map { it.name }
    }

    fun getPagedTransactions(filter: ListFilter): Flow<PagingData<Transaction>> =
        Pager(PagingConfig(pageSize = 50, prefetchDistance = 30, enablePlaceholders = false)) {
            transactionDao.pagedTransactions(
                query = filter.trimmedQuery,
                matchingCategories = filter.matchingCategoryNames,
                category = filter.category?.name,
                type = filter.type?.name,
                sort = filter.sortIndex
            )
        }.flow.map { paging -> paging.map { it.toDomain() } }

    fun getFilteredStats(filter: ListFilter): Flow<TransactionDao.FilterStats> =
        transactionDao.filteredStats(
            query = filter.trimmedQuery,
            matchingCategories = filter.matchingCategoryNames,
            category = filter.category?.name,
            type = filter.type?.name
        )

    fun getTransactionsInRange(startTime: Long, endTime: Long): Flow<List<Transaction>> =
        transactionDao.getTransactionsInRange(startTime, endTime).map { entities -> entities.map { it.toDomain() } }

    fun getMonthlySummary(startTime: Long, endTime: Long): Flow<TransactionDao.MonthlySummary> =
        transactionDao.getMonthlySummary(startTime, endTime)

    fun getCategorySpending(startTime: Long, endTime: Long): Flow<List<TransactionDao.CategorySpending>> =
        transactionDao.getCategorySpendingInRange(startTime, endTime)

    suspend fun getRecentTransactions(sinceTime: Long): List<Transaction> =
        transactionDao.getTransactionsSince(sinceTime).map { it.toDomain() }

    suspend fun processAndSaveSms(result: ParsedSmsResult): DeduplicationEngine.DeduplicationResult = processingMutex.withLock {
        // Fetch existing transactions within +/- 48h window to check duplicates
        val windowStart = result.timestamp - (48 * 60 * 60 * 1000L)
        val windowEnd = result.timestamp + (48 * 60 * 60 * 1000L)
        val candidateExisting = transactionDao.getTransactionsBetween(windowStart, windowEnd).map { it.toDomain() }

        val deduplicationResult = DeduplicationEngine.checkDuplicate(result, candidateExisting)

        when (deduplicationResult) {
            is DeduplicationEngine.DeduplicationResult.Unique,
            is DeduplicationEngine.DeduplicationResult.RelatedTransaction -> {
                var linkedOriginalId: String? = null
                var finalCategory = result.category

                // Automatic Refund / Reversal linking
                if (result.type == TransactionType.REFUND || result.type == TransactionType.REVERSAL) {
                    if (deduplicationResult is DeduplicationEngine.DeduplicationResult.RelatedTransaction) {
                        linkedOriginalId = deduplicationResult.existingTransactionId
                    } else if (!result.referenceId.isNullOrBlank()) {
                        val refMatch = transactionDao.getTransactionByReference(result.referenceId)
                        if (refMatch != null) {
                            linkedOriginalId = refMatch.id
                        }
                    }

                    // If not found by exact reference, search by merchant within past 30 days
                    if (linkedOriginalId == null && !result.merchant.isNullOrBlank()) {
                        val pastMonthStart = result.timestamp - (30 * 24 * 60 * 60 * 1000L)
                        val match = transactionDao.findMatchingDebitForRefund(
                            merchantKeyword = result.merchant,
                            startTime = pastMonthStart,
                            endTime = result.timestamp
                        )
                        if (match != null) {
                            linkedOriginalId = match.id
                        }
                    }

                    // If linked to an original debit, mirror its category so the refund nets out correctly
                    if (linkedOriginalId != null) {
                        val originalEntity = transactionDao.getTransactionById(linkedOriginalId)
                        if (originalEntity != null) {
                            finalCategory = Category.fromString(originalEntity.category)
                            // If it's a full refund/reversal, mark original status
                            if (Math.abs(originalEntity.amount - result.amount) < 0.01) {
                                val updatedStatus = if (result.type == TransactionType.REVERSAL) TransactionStatus.REVERSED else TransactionStatus.REFUNDED
                                transactionDao.updateStatus(originalEntity.id, updatedStatus.name)
                            }
                        }
                    }
                }

                val newTransaction = Transaction(
                    id = UUID.randomUUID().toString(),
                    rawSmsId = null,
                    sender = result.rawSender,
                    amount = result.amount,
                    currency = result.currency,
                    type = result.type,
                    status = result.status,
                    category = finalCategory,
                    merchantName = result.merchant,
                    accountId = result.accountId,
                    bankName = result.bankName,
                    accountType = result.accountType,
                    accountMask = result.accountMask,
                    referenceId = result.referenceId,
                    balanceAfter = result.balanceAfter,
                    timestamp = result.timestamp,
                    isExcludedFromBudget = result.isExcludedFromBudget,
                    originalTransactionId = linkedOriginalId ?: result.originalTransactionId,
                    relatedTransactionId = result.relatedTransactionId,
                    confidence = result.confidence,
                    classificationReason = result.classificationReason,
                    rawBody = result.rawBody
                )
                // Cross-message reconciliation: foreign currency → INR, card+bank duplicates,
                // notification+SMS duplicates and own-account transfers.
                var toStore = newTransaction
                if (toStore.currency != "INR" && toStore.accountType == AccountType.CREDIT_CARD) {
                    val previous = transactionDao.getLatestOnAccountBefore(toStore.accountId, toStore.timestamp)?.toDomain()
                    ReconciliationEngine.convertForeign(toStore, previous)?.let { toStore = it }
                }
                val nearby = transactionDao.getTransactionsBetween(
                    toStore.timestamp - ReconciliationEngine.WINDOW_MILLIS,
                    toStore.timestamp + ReconciliationEngine.WINDOW_MILLIS
                ).map { it.toDomain() }
                val decision = ReconciliationEngine.reconcile(toStore, nearby)
                if (decision.deletes.isNotEmpty()) {
                    decision.deletes.forEach { splitDao.deleteForTransaction(it) }
                    transactionDao.deleteByIds(decision.deletes)
                }
                decision.updates.forEach { transactionDao.update(TransactionEntity.fromDomain(it)) }
                decision.keep?.let { transactionDao.insert(TransactionEntity.fromDomain(it)) }

                // Only create/update account cards for verified financial institutions
                if (BankPatterns.isVerifiedFinancialInstitution(result.bankName)) {
                    val hasMask = !result.accountMask.isNullOrBlank() && result.accountMask != "PRIMARY"
                    val resolvedAccountId = resolveTargetAccountId(result.bankName, result.accountType.name, result.accountMask, result.accountId)
                    val existingAccount = accountDao.getAccountById(resolvedAccountId)
                    if (existingAccount != null) {
                        // Only overwrite balance figures when THIS sms carries a figure AND is
                        // chronologically newer than the last balance-bearing sms (balanceTimestamp),
                        // NOT newer than lastUpdated (which advances on every txn, even balance-less ones).
                        val carriesBalanceInfo = result.balanceAfter != null ||
                                result.availableLimit != null || result.outstandingAmount != null
                        val isNewerBalance = result.timestamp > existingAccount.balanceTimestamp
                        val applyBalance = carriesBalanceInfo && isNewerBalance

                        val updatedAccount = existingAccount.copy(
                            lastKnownBalance = if (applyBalance && result.balanceAfter != null) result.balanceAfter else existingAccount.lastKnownBalance,
                            availableLimit = if (applyBalance && result.availableLimit != null) result.availableLimit else existingAccount.availableLimit,
                            outstandingAmount = if (applyBalance && result.outstandingAmount != null) result.outstandingAmount else existingAccount.outstandingAmount,
                            balanceTimestamp = if (applyBalance) result.timestamp else existingAccount.balanceTimestamp,
                            lastUpdated = maxOf(existingAccount.lastUpdated, result.timestamp)
                        )
                        accountDao.insertOrUpdate(updatedAccount)
                    } else if (hasMask) {
                        // ONLY create a new account card if ending account digits are present
                        val carriesBalanceInfo = result.balanceAfter != null ||
                                result.availableLimit != null || result.outstandingAmount != null
                        val newAccount = AccountEntity(
                            id = resolvedAccountId,
                            bankName = result.bankName,
                            accountType = result.accountType.name,
                            maskNumber = result.accountMask!!,
                            lastKnownBalance = result.balanceAfter,
                            availableLimit = result.availableLimit,
                            outstandingAmount = result.outstandingAmount,
                            balanceTimestamp = if (carriesBalanceInfo) result.timestamp else 0L,
                            lastUpdated = result.timestamp
                        )
                        accountDao.insertOrUpdate(newAccount)
                    }
                }
            }
            is DeduplicationEngine.DeduplicationResult.FuzzyDuplicate -> {
                transactionDao.update(TransactionEntity.fromDomain(deduplicationResult.updatedTransaction))
            }
            is DeduplicationEngine.DeduplicationResult.MergeWithExisting -> {
                transactionDao.update(TransactionEntity.fromDomain(deduplicationResult.updatedTransaction))
            }
            is DeduplicationEngine.DeduplicationResult.ExactDuplicate,
            is DeduplicationEngine.DeduplicationResult.Uncertain -> {
                // Avoid unsafe duplicate insertion
            }
        }

        return deduplicationResult
    }

    suspend fun processBalanceUpdate(update: com.expensemanager.app.core.model.AccountBalanceUpdate) = processingMutex.withLock {
        if (!BankPatterns.isVerifiedFinancialInstitution(update.bankName)) {
            return@withLock
        }

        val hasMask = !update.accountMask.isNullOrBlank() && update.accountMask != "PRIMARY"
        val resolvedAccountId = resolveTargetAccountId(update.bankName, update.accountType.name, update.accountMask, update.accountId)
        val existingAccount = accountDao.getAccountById(resolvedAccountId)
        if (existingAccount != null) {
            // Compare against balanceTimestamp (the last balance-bearing SMS), not lastUpdated.
            // Also update if we have never recorded a balance figure for this account.
            val hasNoFigureYet = existingAccount.lastKnownBalance == null &&
                    existingAccount.availableLimit == null && existingAccount.outstandingAmount == null
            val shouldUpdate = update.timestamp > existingAccount.balanceTimestamp || hasNoFigureYet

            val updatedAccount = existingAccount.copy(
                lastKnownBalance = if (shouldUpdate && update.balance != null) update.balance else existingAccount.lastKnownBalance,
                availableLimit = if (shouldUpdate && update.availableLimit != null) update.availableLimit else existingAccount.availableLimit,
                outstandingAmount = if (shouldUpdate && update.outstandingAmount != null) update.outstandingAmount else existingAccount.outstandingAmount,
                balanceTimestamp = if (shouldUpdate) update.timestamp else existingAccount.balanceTimestamp,
                lastUpdated = maxOf(existingAccount.lastUpdated, update.timestamp)
            )
            accountDao.insertOrUpdate(updatedAccount)
        } else if (hasMask) {
            // ONLY create a new account card if ending account digits are present
            val newAccount = AccountEntity(
                id = resolvedAccountId,
                bankName = update.bankName,
                accountType = update.accountType.name,
                maskNumber = update.accountMask!!,
                lastKnownBalance = update.balance,
                availableLimit = update.availableLimit,
                outstandingAmount = update.outstandingAmount,
                balanceTimestamp = update.timestamp,
                lastUpdated = update.timestamp
            )
            accountDao.insertOrUpdate(newAccount)
        }
    }

    private suspend fun resolveTargetAccountId(
        bankName: String,
        accountTypeName: String,
        accountMask: String?,
        rawAccountId: String
    ): String {
        val existingAccounts = accountDao.getAllAccountsSnapshot()

        if (accountMask.isNullOrBlank() || accountMask == "PRIMARY") {
            val match = existingAccounts.firstOrNull {
                it.bankName.equals(bankName, ignoreCase = true) &&
                        it.accountType.equals(accountTypeName, ignoreCase = true) &&
                        it.maskNumber != "PRIMARY"
            }
            return match?.id ?: rawAccountId
        }

        // 1. Direct exact match (bankName + mask + accountType).
        // accountType MUST be part of the match so a bank account XX1234 and a credit card
        // XX1234 at the same bank are NOT collapsed into one row (which would mix an owned
        // balance with a credit limit under a single lastKnownBalance).
        val exactMatch = existingAccounts.firstOrNull {
            it.bankName.equals(bankName, ignoreCase = true) &&
                    it.maskNumber == accountMask &&
                    it.accountType.equals(accountTypeName, ignoreCase = true)
        }
        if (exactMatch != null) return exactMatch.id

        // 1b. Same bank+mask but a DIFFERENT known type — only merge when the types are
        // compatible deposit types (BANK_ACCOUNT / SAVINGS / CURRENT). Never merge a card
        // with a deposit account.
        val depositTypes = setOf("BANK_ACCOUNT", "SAVINGS", "CURRENT")
        if (accountTypeName in depositTypes) {
            val depositMatch = existingAccounts.firstOrNull {
                it.bankName.equals(bankName, ignoreCase = true) &&
                        it.maskNumber == accountMask &&
                        it.accountType in depositTypes
            }
            if (depositMatch != null) return depositMatch.id
        }

        // 2. Cross-Bank Disambiguation: If incoming bank is a PSP / aggregator gateway,
        // resolve to the known unique issuing bank account for this mask number
        val pspOrAggregatorBanks = setOf("yes bank", "axis bank", "google pay", "phonepe", "paytm", "bank account", "cred", "slice")
        if (bankName.lowercase() in pspOrAggregatorBanks) {
            val candidateIssuingAccounts = existingAccounts.filter {
                it.maskNumber == accountMask && it.bankName.lowercase() !in pspOrAggregatorBanks
            }
            if (candidateIssuingAccounts.size == 1) {
                return candidateIssuingAccounts.first().id
            }
        }

        return rawAccountId
    }

    suspend fun updateTransaction(transaction: Transaction) = processingMutex.withLock {
        // Ensure isUserEdited is always true when a transaction is manually updated
        val marked = if (!transaction.isUserEdited) transaction.copy(isUserEdited = true) else transaction
        transactionDao.update(TransactionEntity.fromDomain(marked))
    }

    suspend fun updateCategoryAndCreateRule(merchantKeyword: String, newCategory: Category) = processingMutex.withLock {
        merchantRuleDao.insert(
            MerchantRuleEntity(
                merchantPattern = merchantKeyword.trim(),
                category = newCategory.name,
                updatedAt = System.currentTimeMillis()
            )
        )
        transactionDao.updateCategoryForMerchant(merchantKeyword.trim(), newCategory.name)
    }

    suspend fun deleteTransaction(id: String) = processingMutex.withLock {
        splitDao.deleteForTransaction(id)
        transactionDao.deleteById(id)
    }

    // ── History re-classification ──

    /**
     * Re-runs the current parsers and reconciliation over every stored transaction, so fixes apply
     * to history too (see [HistoryReconciler]). [isSample] identifies demo rows to remove.
     */
    suspend fun reconcileHistory(isSample: (Transaction) -> Boolean = { false }): HistoryReconciler.Summary = processingMutex.withLock {
        val rules = merchantRuleDao.getAllRulesSnapshot().map { it.toDomain() }
        val all = transactionDao.getAllTransactionsList().map { it.toDomain() }
        val plan = HistoryReconciler.plan(all, rules, isSample)
        transactionDao.insertAll(plan.changed.map { TransactionEntity.fromDomain(it) })
        if (plan.deletes.isNotEmpty()) {
            plan.deletes.forEach { splitDao.deleteForTransaction(it) }
            plan.deletes.chunked(500).forEach { transactionDao.deleteByIds(it) }
        }
        android.util.Log.i("ReconcileHistory", "${plan.summary}; rewrote ${plan.changed.size}, deleted ${plan.deletes.size}")
        plan.summary
    }

    // ── Review queue ──

    /** Transactions whose category is a low-certainty guess and not yet reviewed by the user. */
    fun getNeedsReview(limit: Int = 200): Flow<List<Transaction>> =
        transactionDao.getNeedsReview(limit).map { list -> list.map { it.toDomain() } }

    /** User confirmed the guessed category is right. */
    suspend fun markReviewed(id: String) = processingMutex.withLock {
        transactionDao.markReviewed(id)
    }

    // ── Split transactions ──

    fun observeSplits(transactionId: String): Flow<List<TransactionSplit>> =
        splitDao.observeForTransaction(transactionId).map { list -> list.map { it.toDomain() } }

    /** All splits grouped by transaction id. */
    fun observeAllSplits(): Flow<Map<String, List<TransactionSplit>>> =
        splitDao.observeAll().map { list -> list.map { it.toDomain() }.groupBy { it.transactionId } }

    suspend fun getSplits(transactionId: String): List<TransactionSplit> =
        splitDao.getForTransaction(transactionId).map { it.toDomain() }

    /**
     * Saves the split portions for a transaction. Pass an empty list to remove the split.
     * Portions must be positive and add up to the transaction amount (within one paisa).
     */
    suspend fun saveSplits(transaction: Transaction, portions: List<Pair<Category, Double>>) = processingMutex.withLock {
        validateSplit(transaction.amount, portions.map { it.second })
        val entities = portions.map { (category, amount) ->
            TransactionSplitEntity(
                id = UUID.randomUUID().toString(),
                transactionId = transaction.id,
                category = category.name,
                amount = amount
            )
        }
        splitDao.replaceForTransaction(transaction.id, entities)
        if (entities.isNotEmpty()) transactionDao.markReviewed(transaction.id)
    }

    fun getAllRules(): Flow<List<MerchantRule>> =
        merchantRuleDao.getAllRules().map { entities -> entities.map { it.toDomain() } }

    suspend fun getAllRulesSnapshot(): List<MerchantRule> =
        merchantRuleDao.getAllRulesSnapshot().map { it.toDomain() }

    suspend fun deleteRule(rule: MerchantRule) = processingMutex.withLock {
        merchantRuleDao.delete(MerchantRuleEntity.fromDomain(rule))
    }

    suspend fun reclassifyAndHealDatabase(): Int = processingMutex.withLock {
        android.util.Log.d("HealDB", "Starting fast reclassifyAndHealDatabase...")
        val entities = transactionDao.getAllTransactionsList()
        android.util.Log.d("HealDB", "Found ${entities.size} entities to evaluate")
        var fixedCount = 0

        // Pass 1: Discover high-confidence issuing bank associations for each account mask
        val pspOrAggregatorBanks = setOf("yes bank", "axis bank", "google pay", "phonepe", "paytm", "bank account", "cred", "slice")
        val maskToVerifiedBankCounts = mutableMapOf<String, MutableMap<String, Int>>()

        for (entity in entities) {
            val body = entity.rawBody ?: continue
            if (!com.expensemanager.app.parser.SmsClassifier.isFinancialSms(body)) continue

            val bankInfo = BankPatterns.identifyBank(entity.sender, body)
            val mask = com.expensemanager.app.parser.SmsParser.extractAccountMask(body) ?: entity.accountMask
            if (!mask.isNullOrBlank() && mask != "PRIMARY" && BankPatterns.isVerifiedFinancialInstitution(bankInfo.name)) {
                if (bankInfo.name.lowercase() !in pspOrAggregatorBanks) {
                    val counts = maskToVerifiedBankCounts.getOrPut(mask) { mutableMapOf() }
                    counts[bankInfo.name] = (counts[bankInfo.name] ?: 0) + 1
                }
            }
        }

        // Pass 2: Re-classify and heal all records
        for (entity in entities) {
            val body = entity.rawBody ?: continue

            // 1. Purge non-financial noise, promotional cashback ads, telecom validity confirmations, and rogue chat app notification leaks
            // Manual edits are never purged. Notification and email text has no SMS-style keywords,
            // so only the shared junk filter applies to those channels.
            val isChatLeak = entity.sender == "WhatsApp Pay" || entity.sender.contains("WhatsApp", ignoreCase = true)
            val isNoise = when (com.expensemanager.app.parser.TransactionReparser.channelOf(entity.sender)) {
                com.expensemanager.app.parser.TransactionReparser.Channel.SMS -> !com.expensemanager.app.parser.SmsClassifier.isFinancialSms(body)
                else -> com.expensemanager.app.parser.SmsClassifier.isKnownNonTransaction(body)
            }
            if (isChatLeak || (isNoise && !entity.isUserEdited)) {
                android.util.Log.d("HealDB", "Purging non-financial noise / chat leak: id=${entity.id} sender='${entity.sender}' body='${body.take(50)}'")
                transactionDao.deleteById(entity.id)
                fixedCount++
                continue
            }

            var bankInfo = BankPatterns.identifyBank(entity.sender, body)
            val mask = com.expensemanager.app.parser.SmsParser.extractAccountMask(body) ?: entity.accountMask

            // Cross-Bank Disambiguation: If identified bank is a PSP gateway and a verified issuing bank is known for this mask
            if (mask != null && bankInfo.name.lowercase() in pspOrAggregatorBanks) {
                val dominantBanks = maskToVerifiedBankCounts[mask]
                if (dominantBanks != null && dominantBanks.size == 1) {
                    val verifiedBankName = dominantBanks.keys.first()
                    bankInfo = bankInfo.copy(name = verifiedBankName)
                }
            }

            val targetAccountId = "${bankInfo.name.replace(" ", "_")}_${mask ?: "PRIMARY"}"
            android.util.Log.d("HealDB", "Row: id=${entity.id} sender='${entity.sender}' currBank='${entity.bankName}' identBank='${bankInfo.name}'")

            // If bankName, accountId, or accountMask changed
            if (bankInfo.name != entity.bankName ||
                targetAccountId != entity.accountId ||
                (mask != null && mask != entity.accountMask)
            ) {
                android.util.Log.d("HealDB", "Fixing ${entity.id}: Old bank='${entity.bankName}' -> New bank='${bankInfo.name}', Old account='${entity.accountId}' -> New account='$targetAccountId'")
                val updated = entity.copy(
                    bankName = bankInfo.name,
                    accountId = targetAccountId,
                    accountMask = mask ?: entity.accountMask,
                    accountType = bankInfo.defaultType.name
                )
                transactionDao.update(updated)
                fixedCount++
            }
        }

        android.util.Log.d("HealDB", "Finished fast reclassifyAndHealDatabase, fixedCount=$fixedCount")
        syncAccountsTable()

        return@withLock fixedCount
    }

    private suspend fun syncAccountsTable() {
        // 1. Purge all legacy PRIMARY accounts
        accountDao.deleteAllPrimaryAccounts()

        val allTxns = transactionDao.getAllTransactionsList()
        val existingAccounts = accountDao.getAllRawAccounts()

        // Find active account IDs that have transactions
        val activeAccountIds = allTxns.map { it.accountId }.toSet()

        // Delete accounts that no longer have any transactions (e.g. misclassified accounts)
        for (account in existingAccounts) {
            if (account.id !in activeAccountIds) {
                accountDao.deleteAccount(account.id)
            }
        }

        // Create/update accounts for all valid transactions
        val groupedByAccount = allTxns.groupBy { it.accountId }
        for ((accId, txns) in groupedByAccount) {
            val sample = txns.first()
            if (!BankPatterns.isVerifiedFinancialInstitution(sample.bankName)) continue
            val hasMask = !sample.accountMask.isNullOrBlank() && sample.accountMask != "PRIMARY"
            if (!hasMask) continue

            val latestTxnWithBalance = txns.filter { it.balanceAfter != null }.maxByOrNull { it.timestamp }
            val latestTxn = txns.maxByOrNull { it.timestamp } ?: sample

            val existing = accountDao.getAccountById(accId)
            val resolvedBalance = latestTxnWithBalance?.balanceAfter ?: existing?.lastKnownBalance
            val resolvedBalanceTs = latestTxnWithBalance?.timestamp
                ?: existing?.balanceTimestamp
                ?: 0L

            val newAccount = AccountEntity(
                id = accId,
                bankName = sample.bankName,
                accountType = sample.accountType,
                maskNumber = sample.accountMask!!,
                lastKnownBalance = resolvedBalance,
                // Preserve card-specific figures that were captured during live parsing —
                // transactions don't carry limit/outstanding, so we don't recompute them here.
                availableLimit = existing?.availableLimit,
                outstandingAmount = existing?.outstandingAmount,
                balanceTimestamp = resolvedBalanceTs,
                lastUpdated = latestTxn.timestamp
            )
            accountDao.insertOrUpdate(newAccount)
        }
    }

    suspend fun clearAll() = processingMutex.withLock {
        splitDao.clearAll()
        transactionDao.clearAll()
        accountDao.clearAll()
        merchantRuleDao.clearAll()
    }

    companion object {
        /** Throws if [portions] are not a valid split of [total]. */
        fun validateSplit(total: Double, portions: List<Double>) {
            if (portions.isEmpty()) return
            require(portions.size >= 2) { "A split needs at least two portions" }
            require(portions.all { it > 0.0 }) { "Every portion must be greater than zero" }
            require(kotlin.math.abs(portions.sum() - total) < 0.01) {
                "Portions add up to ${portions.sum()} but the transaction is $total"
            }
        }
    }
}

internal fun TransactionSplitEntity.toDomain() = TransactionSplit(
    id = id,
    transactionId = transactionId,
    category = Category.fromString(category),
    amount = amount,
    note = note
)
