package com.expensemanager.app.ui.screens.insights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.expensemanager.app.core.insights.BudgetLevel
import com.expensemanager.app.core.insights.BudgetStatus
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.AppleGreen
import com.expensemanager.app.ui.theme.AppleOrange
import com.expensemanager.app.ui.theme.AppleRed
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.appleCard

@Composable
fun BudgetsSheet(
    onDismiss: () -> Unit,
    viewModel: BudgetsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    var editing by remember { mutableStateOf<Pair<Category, Double?>?>(null) }

    InsightSheet(
        title = "Budgets",
        subtitle = "Monthly limits per category. You'll get a notification at 80% and when a budget is exceeded.",
        onDismiss = onDismiss
    ) {
        if (state.statuses.isNotEmpty()) item { SheetSectionLabel("This month") }
        items(state.statuses, key = { "b_" + it.category.name }) { status ->
            BudgetRow(status, onClick = { editing = status.category to status.limit })
        }
        item { SheetSectionLabel("Add a budget") }
        items(state.unbudgeted, key = { "u_" + it.first.name }) { (category, spent) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .appleCard(shape = RoundedCornerShape(14.dp), elevation = 0.dp)
                    .clickable { editing = category to null }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CategoryIcon(category = category, size = 30.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Text(category.displayName, color = TextPrimary, modifier = Modifier.weight(1f))
                if (spent > 0) Text("${CurrencyFormatter.format(spent)} this month", fontSize = 12.sp, color = TextSecondary)
            }
        }
    }

    editing?.let { (category, current) ->
        BudgetEditDialog(
            category = category,
            current = current,
            onDismiss = { editing = null },
            onSave = { limit ->
                viewModel.setBudget(category, limit)
                editing = null
            }
        )
    }
}

@Composable
private fun BudgetRow(status: BudgetStatus, onClick: () -> Unit) {
    val color = when (status.level) {
        BudgetLevel.EXCEEDED -> AppleRed
        BudgetLevel.WARNING -> AppleOrange
        BudgetLevel.ON_TRACK -> AppleGreen
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .appleCard(shape = RoundedCornerShape(16.dp), elevation = 1.dp)
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryIcon(category = status.category, size = 34.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(status.category.displayName, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(
                    if (status.remaining >= 0) "${CurrencyFormatter.format(status.remaining)} left"
                    else "${CurrencyFormatter.format(-status.remaining)} over",
                    fontSize = 12.sp,
                    color = if (status.remaining >= 0) TextSecondary else AppleRed
                )
            }
            Text(
                "${CurrencyFormatter.format(status.spent)} / ${CurrencyFormatter.format(status.limit)}",
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { status.fraction.toFloat().coerceIn(0f, 1f) },
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().height(6.dp)
        )
    }
}

@Composable
private fun BudgetEditDialog(category: Category, current: Double?, onDismiss: () -> Unit, onSave: (Double) -> Unit) {
    var text by remember { mutableStateOf(current?.let { "%.0f".format(it) } ?: "") }
    val value = text.replace(",", "").toDoubleOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${category.displayName} budget", fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { new -> text = new.filter { it.isDigit() || it == '.' || it == ',' } },
                label = { Text("Monthly limit (₹)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { onSave(value ?: 0.0) }, enabled = value != null && value > 0) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (current != null) {
                    TextButton(onClick = { onSave(0.0) }) { Text("Remove", color = AppleRed) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
