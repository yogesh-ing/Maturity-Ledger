package com.afec.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.afec.app.domain.DaySummary
import com.afec.app.domain.MonthSummary
import com.afec.app.domain.Spend
import com.afec.app.domain.SpendCategory
import java.text.NumberFormat
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Screen 04 — Expenses (docs/expense_tracking_v2.md §10). Read-only, debit-only.
 *
 * Starts on a month list (total spend per month). Tapping a month drops into a
 * day-by-day list you can scroll up and down; refunds are not shown there.
 */
sealed interface ExpenseState {
    data object Loading : ExpenseState
    data class Months(val months: List<MonthSummary>) : ExpenseState
    data class Days(val month: YearMonth, val days: List<DaySummary>) : ExpenseState
    data class Empty(val month: YearMonth) : ExpenseState
}

@Composable
fun ExpenseScreen(
    state: ExpenseState,
    hasSmsPermission: Boolean,
    onEnableSms: () -> Unit,
    onRescanSms: () -> Unit,
    onOpenMonth: (YearMonth) -> Unit,
    onCloseMonth: () -> Unit
) {
    val days = state as? ExpenseState.Days
    BackHandler(enabled = days != null) { onCloseMonth() }

    Column(
        Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (days != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCloseMonth) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back to months")
                    }
                    Text(
                        monthLabel(days.month),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                Text(
                    "Expenses",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                if (days != null) "by day" else "by month",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (state) {
                ExpenseState.Loading -> item { ExpenseSkeleton() }
                is ExpenseState.Empty -> item {
                    ExpenseEmpty(hasSmsPermission, onEnableSms, onRescanSms)
                }
                is ExpenseState.Months -> items(state.months, key = { it.month.toString() }) { m ->
                    MonthRow(m, onOpenMonth)
                }
                is ExpenseState.Days -> {
                    item { MonthTotalCard(state) }
                    items(state.days, key = { it.date.toString() }) { DayCard(it) }
                }
            }
        }
    }
}

@Composable
private fun MonthRow(month: MonthSummary, onOpenMonth: (YearMonth) -> Unit) {
    val amount = formatRupees(month.spentMinor)
    Card(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenMonth(month.month) }
            .semantics(mergeDescendants = true) {
                contentDescription =
                    "${monthLabel(month.month)}, $amount, ${month.count} transactions"
            }
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    monthLabel(month.month),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (month.count == 1) "1 transaction" else "${month.count} transactions",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                amount,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Icon(
                Icons.Default.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MonthTotalCard(state: ExpenseState.Days) {
    val total = state.days.sumOf { it.spentMinor }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                "Month total",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
            )
            Text(
                formatRupees(total),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                "${state.days.sumOf { it.spends.size }} transactions on " +
                    "${state.days.size} days · refunds not shown",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
            )
        }
    }
}

@Composable
private fun DayCard(day: DaySummary) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    dayLabel(day),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    formatRupees(day.spentMinor),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            day.spends.forEach { spend -> SpendLine(spend) }
        }
    }
}

@Composable
private fun SpendLine(spend: Spend) {
    val label = spend.merchant?.takeIf { it.isNotBlank() } ?: categoryLabel(spend.category)
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label, ${formatRupees(spend.amountMinor)}"
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                categoryLabel(spend.category),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            formatRupees(spend.amountMinor),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun ExpenseEmpty(
    hasSmsPermission: Boolean,
    onEnableSms: () -> Unit,
    onRescanSms: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (hasSmsPermission) "No spends yet" else "SMS access is off",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (hasSmsPermission) {
                    "Bank messages are read on this device only. Nothing stored yet " +
                        "parsed as a spend — new debit SMS appear here automatically."
                } else {
                    "Expenses are built from your bank SMS, and this app has no SMS " +
                        "permission. Enable it under Permissions in app settings."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = if (hasSmsPermission) onRescanSms else onEnableSms) {
                Text(if (hasSmsPermission) "Rescan last 90 days" else "Check SMS access")
            }
        }
    }
}

@Composable
private fun ExpenseSkeleton() {
    val grey = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(4) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(grey)
            )
        }
    }
}

internal fun formatRupees(minor: Long): String {
    val rupees = minor / 100
    val paise = (minor % 100).toInt()
    val grouped = NumberFormat
        .getIntegerInstance(Locale.forLanguageTag("en-IN"))
        .format(rupees)
    return if (paise == 0) "₹$grouped" else "₹$grouped.${paise.toString().padStart(2, '0')}"
}

private fun monthLabel(month: YearMonth): String =
    month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault()))

private fun dayLabel(day: DaySummary): String =
    day.date.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault()))

private fun categoryLabel(category: SpendCategory): String = when (category) {
    SpendCategory.FOOD -> "Food & Dining"
    SpendCategory.GROCERY -> "Groceries"
    SpendCategory.TRANSPORT -> "Transport"
    SpendCategory.BILLS -> "Bills"
    SpendCategory.SUBSCRIPTION -> "Subscriptions"
    SpendCategory.SHOPPING -> "Shopping"
    SpendCategory.CASH -> "Cash"
    SpendCategory.OTHER -> "Other"
}
