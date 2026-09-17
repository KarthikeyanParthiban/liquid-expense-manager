package com.expensemanager.app.email

import android.accounts.Account
import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class GmailAuthState(
    val isConnected: Boolean = false,
    val userEmail: String? = null,
    val lastSyncTimestamp: Long = 0L,
    val syncWindowDays: Int = 30
)

class GmailAuthManager(private val context: Context) {

    companion object {
        const val GMAIL_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
        private const val PREFS_NAME = "gmail_sync_prefs"
        private const val KEY_CONNECTED_EMAIL = "connected_email"
        private const val KEY_LAST_SYNC_TIMESTAMP = "last_sync_timestamp"
        private const val KEY_SYNC_WINDOW_DAYS = "sync_window_days"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _authState = MutableStateFlow(
        GmailAuthState(
            isConnected = !prefs.getString(KEY_CONNECTED_EMAIL, null).isNullOrBlank(),
            userEmail = prefs.getString(KEY_CONNECTED_EMAIL, null),
            lastSyncTimestamp = prefs.getLong(KEY_LAST_SYNC_TIMESTAMP, 0L),
            syncWindowDays = prefs.getInt(KEY_SYNC_WINDOW_DAYS, 30)
        )
    )
    val authState: StateFlow<GmailAuthState> = _authState.asStateFlow()

    fun getGoogleSignInClient(activityContext: Context = context): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestProfile()
            .requestScopes(Scope(GMAIL_SCOPE))
            .build()
        return GoogleSignIn.getClient(activityContext, gso)
    }

    fun handleSignInSuccess(account: GoogleSignInAccount) {
        val email = account.email ?: ""
        prefs.edit().putString(KEY_CONNECTED_EMAIL, email).apply()
        _authState.value = _authState.value.copy(
            isConnected = email.isNotBlank(),
            userEmail = email
        )
    }

    fun setLastSyncTimestamp(timestamp: Long) {
        prefs.edit().putLong(KEY_LAST_SYNC_TIMESTAMP, timestamp).apply()
        _authState.value = _authState.value.copy(lastSyncTimestamp = timestamp)
    }

    fun setSyncWindowDays(days: Int) {
        prefs.edit().putInt(KEY_SYNC_WINDOW_DAYS, days).apply()
        _authState.value = _authState.value.copy(syncWindowDays = days)
    }

    suspend fun getAccessToken(activityContext: Context = context): Result<String> = withContext(Dispatchers.IO) {
        return@withContext try {
            val signedInAccount = GoogleSignIn.getLastSignedInAccount(activityContext)
            val email = signedInAccount?.email ?: prefs.getString(KEY_CONNECTED_EMAIL, null)

            if (email.isNullOrBlank()) {
                return@withContext Result.failure(IllegalStateException("No Google account currently signed in."))
            }

            val targetAccount = signedInAccount?.account ?: Account(email, "com.google")
            val token = GoogleAuthUtil.getToken(
                activityContext,
                targetAccount,
                "oauth2:$GMAIL_SCOPE"
            )
            Result.success(token)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun invalidateToken(token: String, activityContext: Context = context) = withContext(Dispatchers.IO) {
        try {
            GoogleAuthUtil.clearToken(activityContext, token)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun signOut(activityContext: Context = context, onComplete: () -> Unit = {}) {
        val client = getGoogleSignInClient(activityContext)
        client.signOut().addOnCompleteListener {
            prefs.edit()
                .remove(KEY_CONNECTED_EMAIL)
                .remove(KEY_LAST_SYNC_TIMESTAMP)
                .apply()

            _authState.value = GmailAuthState(
                isConnected = false,
                userEmail = null,
                lastSyncTimestamp = 0L,
                syncWindowDays = _authState.value.syncWindowDays
            )
            onComplete()
        }
    }
}
