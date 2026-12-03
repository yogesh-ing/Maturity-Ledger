package com.afec.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.afec.app.data.OrderRecord
import com.afec.app.domain.DateMath
import com.afec.app.domain.FinishedItems
import com.afec.app.domain.OrderStatus
import com.afec.app.notifications.NotificationHelper
import com.afec.app.ui.theme.ButtonMinHeight

/**
 * Orders tab: what was ordered, from whom, and where it is.
 *
 * Orders whose SMS never mentioned a delivery date stay open under "To be delivered"
 * until the user taps Mark delivered — that is the whole point of the manual step.
 */
@Composable
fun OrdersScreen(
    orders: List<OrderRecord>,
    hasSmsPermission: Boolean,
    skipQuickCommerce: Boolean,
    onMarkDelivered: (OrderRecord) -> Unit,
    onRescanSms: () -> Unit
) {
    val open = orders.filter { it.deliveredAtEpoch == null }
        .sortedWith(
            compareBy<OrderRecord> { it.expectedDeliveryEpoch ?: Long.MAX_VALUE }
                .thenByDescending { it.orderedAtEpoch }
        )
    // Delivered rows stay stored (and survive a rescan) but leave the list 10 days after
    // delivery. Open orders are never aged out — they need the manual mark.
    val now = System.currentTimeMillis()
    val deliveredAll = orders.filter { it.deliveredAtEpoch != null }
        .sortedByDescending { it.deliveredAtEpoch ?: it.orderedAtEpoch }
    val delivered = deliveredAll.filterNot {
        FinishedItems.isHidden(it.deliveredAtEpoch ?: it.orderedAtEpoch, now)
    }
    val hiddenDelivered = deliveredAll.size - delivered.size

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
            Text(
                "Orders",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (open.isEmpty()) "${delivered.size} delivered"
                else "${open.size} to be delivered",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(12.dp))

        if (orders.isEmpty()) {
            OrdersEmpty(
                hasSmsPermission = hasSmsPermission,
                skipQuickCommerce = skipQuickCommerce,
                onRescanSms = onRescanSms
            )
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (open.isNotEmpty()) {
                item(key = "open-header") {
                    SectionHeader(
                        "To be delivered (${open.size})",
                        "Mark an order delivered once it arrives."
                    )
                }
                items(open, key = { "open-${it.id}" }) { order ->
                    OrderCard(order, onMarkDelivered)
                }
            }
            if (delivered.isNotEmpty()) {
                item(key = "delivered-header") {
                    SectionHeader("Delivered (${delivered.size})", null)
                }
                items(delivered, key = { "done-${it.id}" }) { order ->
                    OrderCard(order, onMarkDelivered = null)
                }
            }
            if (open.isEmpty() && delivered.isEmpty()) {
                item(key = "nothing-visible") {
                    SectionHeader("Nothing to deliver", "Finished orders drop off after 10 days.")
                }
            }
            if (hiddenDelivered > 0) {
                item(key = "hidden-note") {
                    Text(
                        if (hiddenDelivered == 1) {
                            "1 delivered order hidden · removed after 90 days"
                        } else {
                            "$hiddenDelivered delivered orders hidden · removed after 90 days"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp, top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String?) {
    Column(Modifier.padding(top = 8.dp, bottom = 2.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OrderCard(order: OrderRecord, onMarkDelivered: ((OrderRecord) -> Unit)?) {
    val context = LocalContext.current
    val listing = listOfNotNull(
        order.itemSummary,
        order.amountMinor?.let { NotificationHelper.formatInr(it / 100.0) }
    ).joinToString(" · ")
    // Delivered orders carry no action: there is nothing left to track.
    val trackUrl = order.trackingUrl.takeIf { order.deliveredAtEpoch == null }
    Card(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "${order.merchant}, ${order.status}, $listing"
            },
        colors = CardDefaults.cardColors(
            containerColor = if (order.deliveredAtEpoch == null) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.LocalShipping,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    order.merchant,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    statusLabel(order),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!listing.isNullOrBlank()) {
                Text(listing, style = MaterialTheme.typography.bodyMedium)
            }
            order.orderNumber?.let {
                Text(
                    "Order #$it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            order.awb?.let {
                Text(
                    "AWB $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                deliveryLine(order),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (trackUrl != null || onMarkDelivered != null) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (trackUrl != null) {
                        val url = trackUrl
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = ButtonMinHeight)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.width(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Track")
                        }
                    }
                    if (onMarkDelivered != null) {
                        FilledTonalButton(
                            onClick = { onMarkDelivered(order) },
                            modifier = Modifier.weight(1f).heightIn(min = ButtonMinHeight)
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.width(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Mark delivered")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrdersEmpty(
    hasSmsPermission: Boolean,
    skipQuickCommerce: Boolean,
    onRescanSms: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (hasSmsPermission) "No orders yet" else "SMS access is off",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (hasSmsPermission) {
                    "Order updates from your shopping and courier SMS appear here. " +
                        "Orders without a delivery date stay under \"To be delivered\" " +
                        "until you mark them delivered."
                } else {
                    "Orders are built from your SMS, and this app has no SMS permission. " +
                        "Enable it under Permissions in app settings."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (skipQuickCommerce) {
                Text(
                    "Quick-commerce orders (Blinkit, Zepto, Instamart…) are skipped. " +
                        "You can change that in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onRescanSms,
                enabled = hasSmsPermission,
                modifier = Modifier.heightIn(min = ButtonMinHeight)
            ) { Text("Rescan last 90 days") }
        }
    }
}

private fun statusLabel(order: OrderRecord): String = when {
    order.deliveredAtEpoch != null -> OrderStatus.DELIVERED.label
    else -> runCatching { OrderStatus.valueOf(order.status) }.getOrDefault(OrderStatus.PLACED).label
}

private fun deliveryLine(order: OrderRecord): String {
    val expected = order.expectedDeliveryEpoch
    return when {
        order.deliveredAtEpoch != null ->
            "Delivered ${DateMath.formatDate(order.deliveredAtEpoch)}"
        expected != null -> "Expected ${DateMath.formatDate(expected)}"
        else -> "No delivery date in the SMS — mark it delivered when it arrives " +
            "(ordered ${DateMath.formatDate(order.orderedAtEpoch)})"
    }
}
