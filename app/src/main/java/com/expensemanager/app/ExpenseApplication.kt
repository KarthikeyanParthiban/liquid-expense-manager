package com.expensemanager.app

import android.app.Application
import com.expensemanager.app.data.local.ExpenseDatabase
import com.expensemanager.app.data.repository.AccountRepository
import com.expensemanager.app.data.repository.SmsRepository
import com.expensemanager.app.data.repository.TransactionRepository
import com.expensemanager.app.email.EmailSyncManager
import com.expensemanager.app.email.GmailApiClient
import com.expensemanager.app.email.GmailAuthManager
import com.expensemanager.app.worker.SmsSyncWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class ExpenseApplication : Application() {

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Graph is built by Hilt (see di/AppModule). These fields keep the existing
    // `app.xxxRepository` access path working for receivers, widgets and services.
    @Inject lateinit var database: ExpenseDatabase
    @Inject lateinit var transactionRepository: TransactionRepository
    @Inject lateinit var accountRepository: AccountRepository
    @Inject lateinit var budgetRepository: com.expensemanager.app.data.repository.BudgetRepository
    @Inject lateinit var backupManager: com.expensemanager.app.data.backup.BackupManager
    @Inject lateinit var smsRepository: SmsRepository
    @Inject lateinit var gmailAuthManager: GmailAuthManager
    @Inject lateinit var gmailApiClient: GmailApiClient
    @Inject lateinit var emailSyncManager: EmailSyncManager

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.expensemanager.app.ui.theme.ThemeManager.init(this)
        com.expensemanager.app.ml.OnDeviceMerchantClassifier.initialize(this)
        
        // Schedule 15-minute background periodic sync
        SmsSyncWorker.schedulePeriodicSync(this)

        // Asynchronously heal & reclassify any legacy transactions on startup
        applicationScope.launch(Dispatchers.IO) {
            // One-time re-classification of stored history whenever parsing/reconciliation logic changes
            try {
                val prefs = getSharedPreferences("reconcile_state", MODE_PRIVATE)
                if (prefs.getInt("version", 0) < RECONCILE_VERSION) {
                    transactionRepository.reconcileHistory { t ->
                        com.expensemanager.app.email.EmailSyncManager.isSample(t.rawBody)
                    }
                    prefs.edit().putInt("version", RECONCILE_VERSION).apply()
                    com.expensemanager.app.widget.WidgetUpdateHelper.updateAllWidgets(this@ExpenseApplication)
                }
            } catch (e: Exception) {
                android.util.Log.e("ExpenseApplication", "History re-classification failed", e)
            }
            try {
                transactionRepository.reclassifyAndHealDatabase()
            } catch (e: Exception) {
                android.util.Log.e("ExpenseApplication", "Error auto-healing database", e)
            }
        }
    }

    companion object {
        /** Bump to re-run TransactionRepository.reconcileHistory once on every device. */
        const val RECONCILE_VERSION = 2

        lateinit var instance: ExpenseApplication
            private set
    }
}
