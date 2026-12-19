package com.expensemanager.app.di

import android.content.Context
import com.expensemanager.app.data.backup.BackupManager
import com.expensemanager.app.data.local.ExpenseDatabase
import com.expensemanager.app.data.local.dao.AccountDao
import com.expensemanager.app.data.local.dao.BudgetDao
import com.expensemanager.app.data.local.dao.TransactionSplitDao
import com.expensemanager.app.data.repository.BudgetRepository
import com.expensemanager.app.data.local.dao.MerchantRuleDao
import com.expensemanager.app.data.local.dao.TransactionDao
import com.expensemanager.app.data.repository.AccountRepository
import com.expensemanager.app.data.repository.SmsRepository
import com.expensemanager.app.data.repository.TransactionRepository
import com.expensemanager.app.email.EmailSyncManager
import com.expensemanager.app.email.GmailApiClient
import com.expensemanager.app.email.GmailAuthManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ExpenseDatabase =
        ExpenseDatabase.getDatabase(context)

    @Provides
    fun provideTransactionDao(db: ExpenseDatabase): TransactionDao = db.transactionDao()

    @Provides
    fun provideAccountDao(db: ExpenseDatabase): AccountDao = db.accountDao()

    @Provides
    fun provideMerchantRuleDao(db: ExpenseDatabase): MerchantRuleDao = db.merchantRuleDao()

    @Provides
    fun provideBudgetDao(db: ExpenseDatabase): BudgetDao = db.budgetDao()

    @Provides
    fun provideTransactionSplitDao(db: ExpenseDatabase): TransactionSplitDao = db.transactionSplitDao()

    @Provides
    @Singleton
    fun provideTransactionRepository(
        transactionDao: TransactionDao,
        accountDao: AccountDao,
        merchantRuleDao: MerchantRuleDao,
        splitDao: TransactionSplitDao
    ): TransactionRepository = TransactionRepository(transactionDao, accountDao, merchantRuleDao, splitDao)

    @Provides
    @Singleton
    fun provideBudgetRepository(budgetDao: BudgetDao): BudgetRepository = BudgetRepository(budgetDao)

    @Provides
    @Singleton
    fun provideBackupManager(@ApplicationContext context: Context, db: ExpenseDatabase): BackupManager =
        BackupManager(context, db)

    @Provides
    @Singleton
    fun provideAccountRepository(accountDao: AccountDao): AccountRepository =
        AccountRepository(accountDao)

    @Provides
    @Singleton
    fun provideSmsRepository(
        @ApplicationContext context: Context,
        transactionRepository: TransactionRepository
    ): SmsRepository = SmsRepository(context, transactionRepository)

    @Provides
    @Singleton
    fun provideGmailAuthManager(@ApplicationContext context: Context): GmailAuthManager =
        GmailAuthManager(context)

    @Provides
    @Singleton
    fun provideGmailApiClient(): GmailApiClient = GmailApiClient()

    @Provides
    @Singleton
    fun provideEmailSyncManager(
        @ApplicationContext context: Context,
        authManager: GmailAuthManager,
        apiClient: GmailApiClient,
        transactionRepository: TransactionRepository
    ): EmailSyncManager = EmailSyncManager(context, authManager, apiClient, transactionRepository)
}
