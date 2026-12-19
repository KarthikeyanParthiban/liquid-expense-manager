package com.expensemanager.app.ui.screens.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.Transaction
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.core.util.DateTimeUtils
import com.expensemanager.app.ui.components.CategoryIcon
import com.expensemanager.app.ui.theme.AppleGreenDark
import com.expensemanager.app.ui.theme.TextPrimary
import com.expensemanager.app.ui.theme.TextSecondary
import com.expensemanager.app.ui.theme.TextTertiary
import com.expensemanager.app.ui.theme.appleCard

@Composable
fun ReviewQueueSheet(
    onDismiss: () -> Unit,
    viewModel: ReviewViewModel = hiltViewModel()
) {
    val queue by viewModel.queue.collectAsState()

    InsightSheet(
        title = "Review categories",
        subtitle = if (queue.isEmpty()) null else "${if (queue.size >= ReviewViewModel.QUEUE_LIMIT) "${queue.size}+" else queue.size} guessed categories. Confirm or fix them, and LQD learns the merchant.",
        onDismiss = onDismiss
    ) {
        if (queue.isEmpty()) {
            emptyMessage("All caught up", "Every transaction has a confident category.")
        }
        items(queue, key = { it.id }) { txn ->
            ReviewRow(
                transaction = txn,
                onConfirm = { viewModel.confirm(txn) },
                onPick = { viewModel.recategorize(txn, it) }
            )
        }
    }
}

@Composable
private fun ReviewRow(transaction: Transaction, onConfirm: () -> Unit, onPick: (Category) -> Unit) {
    val choices = remember(transaction.type) {
        val incoming = transaction.type == TransactionType.CREDIT
        Category.entries.filter { it != transaction.category && (incoming || it != Category.SALARY_INCOME) }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .appleCard(shape = RoundedCornerShape(16.dp), elevation = 1.dp)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryIcon(category = transaction.category, size = 36.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    transaction.merchantName ?: transaction.bankName,
                    fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${DateTimeUtils.formatDate(transaction.timestamp)} • guessed ${transaction.category.displayName}",
                    fontSize = 12.sp, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Text(CurrencyFormatter.format(transaction.amount, transaction.currency), fontWeight = FontWeight.Bold, color = TextPrimary)
        }
        Spacer(modifier = Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                AssistChip(
                    onClick = onConfirm,
                    label = { Text("Looks right", fontSize = 12.sp, color = AppleGreenDark, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.Default.Check, contentDescription = null, tint = AppleGreenDark) }
                )
            }
            items(choices) { category ->
                FilterChip(
                    selected = false,
                    onClick = { onPick(category) },
                    label = { Text(category.displayName, fontSize = 12.sp, color = TextTertiary) }
                )
            }
        }
    }
}
