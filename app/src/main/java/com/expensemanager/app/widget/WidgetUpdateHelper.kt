package com.expensemanager.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

object WidgetUpdateHelper {

    /**
     * Called after every change to transaction data (SMS, notifications, email, manual edits).
     * Refreshes home-screen widgets and re-checks budget alerts.
     */
    fun updateAllWidgets(context: Context) {
        com.expensemanager.app.notification.BudgetAlertNotifier.checkAsync(context)

        val providers = listOf(
            ExpenseWidgetProvider::class.java,
            CategorySpectrumWidgetProvider::class.java,
            CashFlowWidgetProvider::class.java,
            UpcomingBillsWidgetProvider::class.java
        )

        val appWidgetManager = AppWidgetManager.getInstance(context)
        for (providerClass in providers) {
            val ids = appWidgetManager.getAppWidgetIds(ComponentName(context, providerClass))
            if (ids.isNotEmpty()) {
                val intent = Intent(context, providerClass).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                context.sendBroadcast(intent)
            }
        }
    }
}
