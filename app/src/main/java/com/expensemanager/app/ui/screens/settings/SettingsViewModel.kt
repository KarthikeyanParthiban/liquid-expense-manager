package com.expensemanager.app.ui.screens.settings

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.qualifiers.ApplicationContext
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.update.AppUpdateManager
import com.expensemanager.app.core.update.UpdateInfo
import com.expensemanager.app.data.repository.SmsRepository
import com.expensemanager.app.data.repository.TransactionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import android.net.Uri
import com.expensemanager.app.data.backup.BackupException
import com.expensemanager.app.data.backup.BackupManager
import java.io.FileWriter

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val smsRepository: SmsRepository,
    val gmailAuthManager: com.expensemanager.app.email.GmailAuthManager,
    val emailSyncManager: com.expensemanager.app.email.EmailSyncManager,
    private val backupManager: BackupManager,
    @ApplicationContext private val appContextDefault: Context
) : ViewModel() {

    // ── Encrypted backup & restore ──

    private val _backupInProgress = MutableStateFlow(false)
    val backupInProgress: StateFlow<Boolean> = _backupInProgress.asStateFlow()

    fun exportBackup(target: Uri, passphrase: CharArray) {
        if (_backupInProgress.value) return
        viewModelScope.launch {
            _backupInProgress.value = true
            try {
                val summary = backupManager.export(target, passphrase)
                _statusMessage.value = "Backup saved: ${summary.transactions} transactions, ${summary.budgets} budgets"
            } catch (e: Exception) {
                _statusMessage.value = "Backup failed: ${e.message}"
            } finally {
                passphrase.fill(' ')
                _backupInProgress.value = false
            }
        }
    }

    fun restoreBackup(source: Uri, passphrase: CharArray) {
        if (_backupInProgress.value) return
        viewModelScope.launch {
            _backupInProgress.value = true
            try {
                val summary = backupManager.restore(source, passphrase)
                com.expensemanager.app.widget.WidgetUpdateHelper.updateAllWidgets(appContextDefault)
                _statusMessage.value = "Restored ${summary.transactions} transactions and ${summary.accounts} accounts"
            } catch (e: BackupException) {
                _statusMessage.value = e.message
            } catch (e: Exception) {
                _statusMessage.value = "Restore failed: ${e.message}"
            } finally {
                passphrase.fill(' ')
                _backupInProgress.value = false
            }
        }
    }

    val gmailAuthState = gmailAuthManager.authState
    val emailSyncState = emailSyncManager.syncState

    val rules: StateFlow<List<MerchantRule>> = transactionRepository.getAllRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val syncState = smsRepository.syncState

    val isSyncing: StateFlow<Boolean> = smsRepository.syncState
        .map { it.isSyncing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val syncProgress: StateFlow<Pair<Int, Int>> = smsRepository.syncState
        .map { Pair(it.current, it.total) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Pair(0, 0))

    private val _isNotificationListenerEnabled = MutableStateFlow(false)
    val isNotificationListenerEnabled: StateFlow<Boolean> = _isNotificationListenerEnabled.asStateFlow()

    fun checkNotificationListenerStatus(context: Context) {
        _isNotificationListenerEnabled.value = com.expensemanager.app.service.NotificationListenerHelper.isNotificationListenerEnabled(context)
    }

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    // OTA In-App Updates State
    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _isDownloadingUpdate = MutableStateFlow(false)
    val isDownloadingUpdate: StateFlow<Boolean> = _isDownloadingUpdate.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0f)
    val downloadProgress: StateFlow<Float> = _downloadProgress.asStateFlow()

    private val _downloadBytesDownloaded = MutableStateFlow(0L)
    val downloadBytesDownloaded: StateFlow<Long> = _downloadBytesDownloaded.asStateFlow()

    private val _downloadTotalBytes = MutableStateFlow(0L)
    val downloadTotalBytes: StateFlow<Long> = _downloadTotalBytes.asStateFlow()

    private val _downloadError = MutableStateFlow<String?>(null)
    val downloadError: StateFlow<String?> = _downloadError.asStateFlow()

    fun checkForUpdates(currentVersion: String = "1.0.0") {
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            _statusMessage.value = null
            _downloadError.value = null
            try {
                val result = AppUpdateManager.checkForUpdates(currentVersion)
                if (result.isSuccess) {
                    val info = result.getOrNull()
                    if (info != null && info.isNewer) {
                        _updateInfo.value = info
                    } else {
                        _updateInfo.value = null
                        _statusMessage.value = "You are on the latest version (v$currentVersion)"
                    }
                } else {
                    _statusMessage.value = "Failed to check for updates: ${result.exceptionOrNull()?.message}"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Update check error: ${e.localizedMessage}"
            } finally {
                _isCheckingUpdate.value = false
            }
        }
    }

    fun downloadAndInstallUpdate(context: Context) {
        val info = _updateInfo.value ?: return
        viewModelScope.launch {
            _isDownloadingUpdate.value = true
            _downloadProgress.value = 0f
            _downloadBytesDownloaded.value = 0L
            _downloadTotalBytes.value = info.apkSizeBytes
            _downloadError.value = null

            val result = AppUpdateManager.downloadAndInstall(
                context = context,
                downloadUrl = info.downloadUrl,
                expectedSizeBytes = info.apkSizeBytes,
                onProgress = { bytesRead, totalBytes, fraction ->
                    _downloadBytesDownloaded.value = bytesRead
                    _downloadTotalBytes.value = totalBytes
                    _downloadProgress.value = fraction
                }
            )
            _isDownloadingUpdate.value = false
            if (result.isFailure) {
                val errorMsg = result.exceptionOrNull()?.localizedMessage ?: "Unknown download error"
                _downloadError.value = errorMsg
                _statusMessage.value = "Download failed: $errorMsg"
            }
        }
    }

    fun dismissUpdateDialog() {
        if (!_isDownloadingUpdate.value) {
            _updateInfo.value = null
            _downloadError.value = null
            _downloadProgress.value = 0f
        }
    }

    fun syncAllSms(context: Context? = null) {
        val appContext = context ?: appContextDefault
        com.expensemanager.app.service.SmsSyncService.startSync(appContext, forceFull = true)
    }

    fun deleteRule(rule: MerchantRule) {
        viewModelScope.launch {
            transactionRepository.deleteRule(rule)
        }
    }

    fun exportTransactionsCsv(context: Context, onExportReady: (File) -> Unit) {
        viewModelScope.launch {
            try {
                val transactions = transactionRepository.getAllTransactions().first()
                val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                val exportFile = File(exportDir, "ExpenseManager_Export_${System.currentTimeMillis()}.csv")
                FileWriter(exportFile).use { writer ->
                    writer.append("ID,Date,Time,Type,Category,Merchant,Amount,Currency,Bank,Account,ReferenceID,BalanceAfter,Note\n")
                    for (txn in transactions) {
                        writer.append("\"${txn.id}\",")
                        writer.append("\"${com.expensemanager.app.core.util.DateTimeUtils.formatFullDate(txn.timestamp)}\",")
                        writer.append("\"${com.expensemanager.app.core.util.DateTimeUtils.formatTime(txn.timestamp)}\",")
                        writer.append("\"${txn.type.name}\",")
                        writer.append("\"${txn.category.displayName}\",")
                        writer.append("\"${txn.merchantName ?: ""}\",")
                        writer.append("${txn.amount},")
                        writer.append("\"${txn.currency}\",")
                        writer.append("\"${txn.bankName}\",")
                        writer.append("\"${txn.accountMask ?: ""}\",")
                        writer.append("\"${txn.referenceId ?: ""}\",")
                        writer.append("${txn.balanceAfter ?: ""},")
                        writer.append("\"${txn.note ?: ""}\"\n")
                    }
                }
                onExportReady(exportFile)
                _statusMessage.value = "CSV exported with ${transactions.size} records!"
            } catch (e: Exception) {
                _statusMessage.value = "Export failed: ${e.localizedMessage}"
            }
        }
    }

    fun clearAllData(context: Context? = null) {
        viewModelScope.launch {
            transactionRepository.clearAll()
            smsRepository.resetSyncTimestamp()
            _statusMessage.value = "All data cleared successfully."
            if (context != null) {
                com.expensemanager.app.widget.WidgetUpdateHelper.updateAllWidgets(context)
            }
        }
    }

    fun handleGoogleSignInSuccess(account: com.google.android.gms.auth.api.signin.GoogleSignInAccount) {
        gmailAuthManager.handleSignInSuccess(account)
        _statusMessage.value = "Connected to Gmail as ${account.email}"
    }

    fun setGmailSyncWindow(days: Int) {
        gmailAuthManager.setSyncWindowDays(days)
    }

    fun syncGmail(context: Context) {
        viewModelScope.launch {
            _statusMessage.value = "Starting Gmail transaction sync..."
            val result = emailSyncManager.syncEmails(context)
            if (result.isSuccess) {
                val count = result.getOrDefault(0)
                _statusMessage.value = "Gmail sync complete: $count new transaction(s) imported."
            } else {
                val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown sync error"
                _statusMessage.value = "Gmail sync failed: $err"
            }
        }
    }

    fun simulateSampleEmail() {
        viewModelScope.launch {
            try {
                _statusMessage.value = "Parsing sample bank emails..."
                val count = emailSyncManager.simulateSampleEmailSync()
                _statusMessage.value = "Sample check: $count of 3 demo emails parsed correctly (not saved)"
            } catch (e: Exception) {
                _statusMessage.value = "Simulation failed: ${e.localizedMessage}"
            }
        }
    }

    fun disconnectGmail(context: Context) {
        gmailAuthManager.signOut(context) {
            _statusMessage.value = "Disconnected from Gmail."
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}
