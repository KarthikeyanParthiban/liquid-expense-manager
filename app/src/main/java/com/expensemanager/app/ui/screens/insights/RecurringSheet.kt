package com.expensemanager.app.ui.screens.insights

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.expensemanager.app.core.insights.RecurringPayment
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.core.util.DateTimeUtils
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.TextTertiary
import com.expensemanager.app.ui.theme.appleCard

@Composable
fun RecurringSheet(
    onDismiss: () -> Unit,
    viewModel: RecurringViewModel = hiltViewModel()
) {
    val payments by viewModel.payments.collectAsState()
    val active = payments.orEmpty().filter { it.isActive }
    val stopped = payments.orEmpty().filter { !it.isActive }
    val monthlyTotal = active.sumOf { it.monthlyCost }

    InsightSheet(
        title = "Recurring payments",
        subtitle = if (active.isEmpty()) "Subscriptions, EMIs and other repeating charges"
        else "${active.size} active • about ${CurrencyFormatter.format(monthlyTotal)} a month",
        onDismiss = onDismiss
    ) {
        when {
            payments == null -> item {
                CircularProgressIndicator(modifier = Modifier.padding(32.dp))
            }
            payments!!.isEmpty() -> emptyMessage(
                "Nothing recurring yet",
                "A merchant shows up here after three charges at a regular interval."
            )
        }
        if (active.isNotEmpty()) item { SheetSectionLabel("Active") }
        items(active, key = { "a_" + it.merchant + it.cadence }) { RecurringRow(it) }
        if (stopped.isNotEmpty()) item { SheetSectionLabel("Possibly cancelled") }
        items(stopped, key = { "s_" + it.merchant + it.cadence }) { RecurringRow(it) }
    }
}

@Composable
private fun RecurringRow(payment: RecurringPayment) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .appleCard(shape = RoundedCornerShape(16.dp), elevation = 1.dp)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CategoryIcon(category = payment.category, size = 36.dp)
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(payment.merchant, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = if (payment.isActive) "Next ~${DateTimeUtils.formatFullDate(payment.nextExpected)}"
            else "Last charged ${DateTimeUtils.formatFullDate(payment.lastCharged)}"
            Text("${payment.cadence.label} • $detail", fontSize = 12.sp, color = TextSecondary)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                (if (payment.isFixedAmount) "" else "~") + CurrencyFormatter.format(payment.typicalAmount),
                fontWeight = FontWeight.Bold, color = TextPrimary
            )
            Text("${payment.occurrences} charges", fontSize = 11.sp, color = TextTertiary)
        }
    }
}
