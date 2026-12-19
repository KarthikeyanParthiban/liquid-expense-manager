package com.expensemanager.app.ui.screens.insights

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import com.expensemanager.app.core.insights.CategoryTotal
import com.expensemanager.app.core.insights.MonthlyReport
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.core.util.DateTimeUtils
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.AppleBlue
import com.expensemanager.app.ui.theme.AppleGreenDark
import com.expensemanager.app.ui.theme.AppleRedDark
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.TextTertiary
import com.expensemanager.app.ui.theme.appleCard
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MonthlyReportSheet(
    onDismiss: () -> Unit,
    viewModel: MonthlyReportViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val month by viewModel.month.collectAsState()
    val report by viewModel.report.collectAsState()

    InsightSheet(
        title = "Monthly report",
        subtitle = null,
        onDismiss = onDismiss,
        headerAction = {
            IconButton(
                onClick = {
                    val r = report ?: return@IconButton
                    val file = ReportPdfWriter.write(context, r)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(share, "Share monthly report"))
                },
                enabled = report != null
            ) {
                Icon(Icons.Default.Share, contentDescription = "Share as PDF", tint = AppleBlue)
            }
        }
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = viewModel::previousMonth) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month", tint = TextPrimary)
                }
                Text(
                    DateTimeUtils.formatMonthYear(month),
                    fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                IconButton(onClick = viewModel::nextMonth, enabled = viewModel.canGoForward) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month",
                        tint = if (viewModel.canGoForward) TextPrimary else TextTertiary)
                }
            }
        }

        val r = report
        if (r == null) {
            item { CircularProgressIndicator(modifier = Modifier.padding(32.dp)) }
            return@InsightSheet
        }
        if (r.transactionCount == 0) {
            emptyMessage("No transactions", "Nothing was recorded for this month.")
            return@InsightSheet
        }

        item { SummaryCard(r) }

        if (r.categories.isNotEmpty()) {
            item { SheetSectionLabel("Where it went") }
            items(r.categories, key = { "c_" + it.category.name }) { CategoryRow(it) }
        }
        if (r.topMerchants.isNotEmpty()) {
            item { SheetSectionLabel("Top merchants") }
            items(r.topMerchants, key = { "m_" + it.first }) { (name, amount) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(name, color = TextPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(CurrencyFormatter.format(amount), fontWeight = FontWeight.SemiBold, color = TextPrimary)
                }
            }
        }
        if (r.budgets.isNotEmpty()) {
            item { SheetSectionLabel("Budgets") }
            items(r.budgets, key = { "b_" + it.category.name }) { b ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(b.category.displayName, color = TextPrimary, modifier = Modifier.weight(1f))
                    Text(
                        "${(b.fraction * 100).roundToInt()}% of ${CurrencyFormatter.format(b.limit)}",
                        color = if (b.fraction > 1) AppleRedDark else TextSecondary, fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(r: MonthlyReport) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .appleCard(shape = RoundedCornerShape(20.dp), elevation = 1.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row {
            Metric("Income", CurrencyFormatter.format(r.income), AppleGreenDark, Modifier.weight(1f))
            Metric("Spent", CurrencyFormatter.format(r.spend), AppleRedDark, Modifier.weight(1f))
            Metric("Net", signedAmount(r.net), if (r.net >= 0) AppleGreenDark else AppleRedDark, Modifier.weight(1f))
        }
        val changeText = when {
            r.previousSpend <= 0 -> "No spending recorded the month before"
            else -> {
                val pct = (abs(r.spendChange) / r.previousSpend * 100).roundToInt()
                if (r.spendChange >= 0) "Spent $pct% more than the month before" else "Spent $pct% less than the month before"
            }
        }
        Text(changeText, fontSize = 13.sp, color = TextSecondary)
        Text(
            buildString {
                r.savingsRate?.let {
                    if (it >= 0) append("Saved ${(it * 100).roundToInt()}% of income • ")
                    else append("Spent ${(-it * 100).roundToInt()}% more than income • ")
                }
                append("${CurrencyFormatter.format(r.dailyAverageSpend)} a day on average")
            },
            fontSize = 13.sp, color = TextSecondary
        )
        r.largestExpense?.let {
            Text(
                "Largest expense: ${CurrencyFormatter.format(it.amount)} at ${it.merchantName ?: it.bankName}",
                fontSize = 13.sp, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** "−₹1,234.00" rather than "₹-1,234.00". */
internal fun signedAmount(amount: Double): String =
    if (amount < 0) "−" + CurrencyFormatter.format(abs(amount)) else CurrencyFormatter.format(amount)

@Composable
private fun Metric(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Column(modifier) {
        Text(label, fontSize = 12.sp, color = TextSecondary)
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = color, maxLines = 1)
    }
}

@Composable
private fun CategoryRow(total: CategoryTotal) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryIcon(category = total.category, size = 28.dp)
            Spacer(Modifier.width(10.dp))
            Text(total.category.displayName, color = TextPrimary, modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(CurrencyFormatter.format(total.amount), fontWeight = FontWeight.SemiBold, color = TextPrimary)
                if (total.previousAmount > 0 || total.amount > 0) {
                    val change = total.change
                    Text(
                        (if (change >= 0) "+" else "−") + CurrencyFormatter.format(abs(change)) + " vs last month",
                        fontSize = 11.sp, color = if (change > 0) AppleRedDark else AppleGreenDark
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { total.share.toFloat() },
            color = AppleBlue,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().height(4.dp).padding(start = 38.dp)
        )
    }
}
