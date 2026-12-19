package com.expensemanager.app.ui.screens.settings

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.AppThemeMode
import com.expensemanager.app.ui.theme.AppleBlue
import com.expensemanager.app.ui.theme.AppleRed
import com.expensemanager.app.ui.theme.AppleRedLight
import com.expensemanager.app.ui.theme.BorderLight
import com.expensemanager.app.ui.theme.LightElevatedSurface
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.ThemeManager
import com.expensemanager.app.ui.theme.appleCard

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.expensemanager.app.core.update.AppUpdateManager
import com.expensemanager.app.service.NotificationListenerHelper
import com.expensemanager.app.ui.theme.AppleBlueLight
import com.expensemanager.app.ui.theme.AppleGreen
import com.expensemanager.app.ui.theme.AppleGreenLight

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appVersionName = remember(context) { AppUpdateManager.getAppVersionName(context) }
    val rules by viewModel.rules.collectAsState()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val syncProgress by viewModel.syncProgress.collectAsState()
    val isNotifEnabled by viewModel.isNotificationListenerEnabled.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()

    val gmailAuthState by viewModel.gmailAuthState.collectAsState()
    val emailSyncState by viewModel.emailSyncState.collectAsState()
    var showGcpHelpDialog by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()

    var showClearDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            if (account != null) {
                viewModel.handleGoogleSignInSuccess(account)
            }
        } catch (e: ApiException) {
            val msg = when (e.statusCode) {
                10 -> "Developer Error (10): Ensure SHA-1 & Package Name are registered in Google Cloud Console."
                12500 -> "Sign-in cancelled or interrupted."
                else -> "Google Sign-In failed (${e.statusCode}): ${e.localizedMessage}"
            }
            coroutineScope.launch {
                snackbarHostState.showSnackbar(msg)
            }
        }
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.checkNotificationListenerStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        viewModel.checkNotificationListenerStatus(context)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 12.dp, bottom = 110.dp)
        ) {
            // Header
            item {
                Text(
                    text = "Settings & Preferences",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = TextPrimary,
                    letterSpacing = (-0.5).sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }

            item { AppearanceCard() }


            item { NotificationListenerCard(isNotifEnabled = isNotifEnabled) }


            item { SoftwareUpdateCard(viewModel = viewModel, appVersionName = appVersionName) }


            item { SmsSyncCard(viewModel = viewModel, isSyncing = isSyncing, syncProgress = syncProgress) }


            item {
                GmailSyncCard(
                    viewModel = viewModel,
                    gmailAuthState = gmailAuthState,
                    emailSyncState = emailSyncState,
                    isSyncing = isSyncing,
                    googleSignInLauncher = googleSignInLauncher,
                    onShowSetupHelp = { showGcpHelpDialog = true }
                )
            }


            item { BackupRestoreCard(viewModel = viewModel) }
            item { ExportDataCard(viewModel = viewModel) }


            learnedRulesSection(viewModel = viewModel, rules = rules)

            item { DangerZoneCard(onClearRequested = { showClearDialog = true }) }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp)
        )
    }

    if (showGcpHelpDialog) {
        GcpSetupHelpDialog(
            clipboardManager = clipboardManager,
            coroutineScope = coroutineScope,
            snackbarHostState = snackbarHostState,
            onDismiss = { showGcpHelpDialog = false }
        )
    }

    if (showClearDialog) {
        ClearDataDialog(viewModel = viewModel, onDismiss = { showClearDialog = false })
    }

    val updateInfo by viewModel.updateInfo.collectAsState()
    val isDownloadingUpdate by viewModel.isDownloadingUpdate.collectAsState()
    val downloadProgress by viewModel.downloadProgress.collectAsState()
    val bytesDownloaded by viewModel.downloadBytesDownloaded.collectAsState()
    val totalBytes by viewModel.downloadTotalBytes.collectAsState()
    val downloadError by viewModel.downloadError.collectAsState()

    if (updateInfo != null) {
        UpdateAvailableDialog(
            updateInfo = updateInfo!!,
            currentVersion = appVersionName,
            isDownloading = isDownloadingUpdate,
            downloadProgress = downloadProgress,
            bytesDownloaded = bytesDownloaded,
            totalBytes = totalBytes,
            downloadError = downloadError,
            onInstallClick = { viewModel.downloadAndInstallUpdate(context) },
            onDismiss = { viewModel.dismissUpdateDialog() }
        )
    }
}
