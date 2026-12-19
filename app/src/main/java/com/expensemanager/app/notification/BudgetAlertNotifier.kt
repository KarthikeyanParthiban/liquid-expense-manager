package com.expensemanager.app.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.expensemanager.app.ExpenseApplication
import com.expensemanager.app.MainActivity
import com.expensemanager.app.core.insights.BudgetCalculator
import com.expensemanager.app.core.insights.BudgetLevel
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.core.util.DateTimeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Posts a notification when a category budget reaches 80% and again when it is exceeded.
 * Each level is notified at most once per category per month.
 */
object BudgetAlertNotifier {

    private const val TAG = "BudgetAlertNotifier"
    const val CHANNEL_ID = "budget_alerts"
    private const val PREFS = "budget_alert_state"
    private val mutex = Mutex()

    /** Checks budgets in the background. Safe to call after every data change. */
    fun checkAsync(context: Context) {
        val app = context.applicationContext as? ExpenseApplication ?: return
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                check(app)
            } catch (e: Exception) {
                Log.e(TAG, "Budget check failed", e)
            }
        }
    }

    private suspend fun check(app: ExpenseApplication) = mutex.withLock {
        val budgets = app.budgetRepository.getBudgetsSnapshot()
        if (budgets.isEmpty()) return@withLock

        val now = System.currentTimeMillis()
        val start = DateTimeUtils.getStartOfMonth(now)
        val end = DateTimeUtils.getEndOfMonth(now)
        val spent = app.transactionRepository.getCategorySpending(start, end).first()
            .associate { Category.fromString(it.category) to it.totalAmount }

        val statuses = BudgetCalculator.statuses(budgets.associate { it.category to it.monthlyLimit }, spent)
        val monthKey = SimpleDateFormat("yyyyMM", Locale.US).format(Date(now))
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        for (status in statuses) {
            val key = "${monthKey}_${status.category.name}"
            val notified = prefs.getString(key, null)?.let { runCatching { BudgetLevel.valueOf(it) }.getOrNull() }
            val alert = BudgetCalculator.alertToSend(status.level, notified) ?: continue
            if (post(app, status.category, alert, status.spent, status.limit)) {
                prefs.edit().putString(key, alert.name).apply()
            }
        }
    }

    private fun post(context: Context, category: Category, level: BudgetLevel, spent: Double, limit: Double): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false

        ensureChannel(context)
        val percent = if (limit > 0) (spent / limit * 100).toInt() else 0
        val title = when (level) {
            BudgetLevel.EXCEEDED -> "${category.displayName} budget exceeded"
            else -> "${category.displayName} budget at $percent%"
        }
        val text = "${CurrencyFormatter.format(spent)} of ${CurrencyFormatter.format(limit)} spent this month"
        val intent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(("budget_" + category.name).hashCode(), notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Budget alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Warns when a category budget reaches 80% or is exceeded"
            }
        )
    }
}
