package com.expensemanager.app.ui.screens.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionSplit
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.data.repository.TransactionRepository
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.AppleBlue
import com.expensemanager.app.ui.theme.AppleGreenDark
import com.expensemanager.app.ui.theme.AppleRed
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.appleCard
import kotlin.math.abs

/** Only spending can be split across categories. */
internal fun Transaction.canBeSplit(): Boolean =
    type == TransactionType.DEBIT || type == TransactionType.CARD_PAYMENT

/** Card in the detail sheet showing the current split and an entry point to edit it. */
@Composable
internal fun SplitSummaryCard(
    transaction: Transaction,
    splits: List<TransactionSplit>,
    onSave: (List<Pair<Category, Double>>) -> Unit
) {
    var editing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .appleCard(shape = RoundedCornerShape(16.dp), elevation = 1.dp)
            .clickable { editing = true }
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CallSplit, contentDescription = null, tint = AppleBlue, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (splits.isEmpty()) "Split across categories" else "Split into ${splits.size} categories",
                fontWeight = FontWeight.SemiBold, color = TextPrimary, modifier = Modifier.weight(1f)
            )
            Text(if (splits.isEmpty()) "Add" else "Edit", color = AppleBlue, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
        if (splits.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            splits.forEach {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(it.category.displayName, fontSize = 13.sp, color = TextSecondary, modifier = Modifier.weight(1f))
                    Text(CurrencyFormatter.format(it.amount, transaction.currency), fontSize = 13.sp, color = TextPrimary)
                }
            }
        } else {
            Text("e.g. one supermarket bill that was part groceries, part personal care", fontSize = 12.sp, color = TextSecondary)
        }
    }

    if (editing) {
        SplitEditorDialog(
            transaction = transaction,
            existing = splits,
            onDismiss = { editing = false },
            onSave = { portions ->
                onSave(portions)
                editing = false
            }
        )
    }
}

private class SplitRow(category: Category, amount: String) {
    var category by mutableStateOf(category)
    var amount by mutableStateOf(amount)
}

@Composable
private fun SplitEditorDialog(
    transaction: Transaction,
    existing: List<TransactionSplit>,
    onDismiss: () -> Unit,
    onSave: (List<Pair<Category, Double>>) -> Unit
) {
    val rows = remember {
        mutableStateListOf<SplitRow>().apply {
            if (existing.isNotEmpty()) existing.forEach { add(SplitRow(it.category, plain(it.amount))) }
            else {
                add(SplitRow(transaction.category, plain(transaction.amount)))
                add(SplitRow(Category.OTHERS, ""))
            }
        }
    }
    val amounts = rows.map { it.amount.toDoubleOrNull() }
    val allocated = amounts.sumOf { it ?: 0.0 }
    val remaining = transaction.amount - allocated
    val valid = amounts.all { it != null } && runCatching {
        TransactionRepository.validateSplit(transaction.amount, amounts.map { it!! })
    }.isSuccess

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Split ${CurrencyFormatter.format(transaction.amount, transaction.currency)}", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEachIndexed { index, row ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CategoryPicker(row.category, onPick = { row.category = it }, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            value = row.amount,
                            onValueChange = { new -> row.amount = new.filter { it.isDigit() || it == '.' } },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.width(110.dp),
                            placeholder = { Text("0") }
                        )
                        IconButton(onClick = { rows.removeAt(index) }, enabled = rows.size > 2) {
                            Icon(Icons.Default.Close, contentDescription = "Remove portion", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        rows.add(SplitRow(Category.OTHERS, if (remaining > 0.005) plain(remaining) else ""))
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" Add portion")
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        when {
                            amounts.any { it == null || it <= 0.0 } -> "Enter an amount for every portion"
                            abs(remaining) < 0.01 -> "Fully allocated"
                            remaining > 0 -> "${CurrencyFormatter.format(remaining)} left"
                            else -> "${CurrencyFormatter.format(-remaining)} too much"
                        },
                        fontSize = 12.sp,
                        color = if (valid) AppleGreenDark else AppleRed
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(rows.map { it.category to it.amount.toDouble() }) }, enabled = valid) { Text("Save split") }
        },
        dismissButton = {
            Row {
                if (existing.isNotEmpty()) {
                    OutlinedButton(onClick = { onSave(emptyList()) }) { Text("Remove split", color = AppleRed) }
                    Spacer(Modifier.width(8.dp))
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun CategoryPicker(selected: Category, onPick: (Category) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = true }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIcon(category = selected, size = 26.dp)
            Spacer(Modifier.width(6.dp))
            Text(selected.displayName, fontSize = 13.sp, color = TextPrimary, maxLines = 2)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Category.entries.filter { it != Category.SALARY_INCOME }.forEach { category ->
                DropdownMenuItem(
                    text = { Text(category.displayName) },
                    leadingIcon = { CategoryIcon(category = category, size = 22.dp) },
                    onClick = {
                        onPick(category)
                        open = false
                    }
                )
            }
        }
    }
}

/** Amount without grouping separators, for editing. */
private fun plain(amount: Double): String =
    if (amount % 1.0 == 0.0) amount.toLong().toString() else "%.2f".format(java.util.Locale.US, amount)
