package dev.yogamonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal val RefreshStatus.compactLabel: String
    get() = when (this) {
        RefreshStatus.WAITING -> "Waiting"
        RefreshStatus.CURRENT -> "Current"
        RefreshStatus.STALE -> "Stale"
        RefreshStatus.PARTIAL -> "Partial data"
        RefreshStatus.UNVERIFIED -> "Unverified"
        RefreshStatus.PREVIOUS -> "Previous data"
        RefreshStatus.UNAVAILABLE -> "Unavailable"
        RefreshStatus.ERROR -> "Refresh failed"
    }

@Composable
internal fun MetricSummaryCard(
    metric: String,
    value: String,
    secondary: String,
    status: RefreshStatus,
    refreshing: Boolean,
    description: String,
    onOpen: () -> Unit,
) {
    MetricSummaryCard(metric, status, refreshing, description, onOpen) {
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(secondary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun MetricSummaryCard(
    metric: String,
    status: RefreshStatus,
    refreshing: Boolean,
    description: String,
    onOpen: () -> Unit,
    actionLabel: String = "View $metric details",
    readings: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onOpen)
            .clearAndSetSemantics { contentDescription = description },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(metric, style = MaterialTheme.typography.titleLarge)
                Text(
                    status.compactLabel,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.End,
                )
                RefreshStatusIndicator(metric, status, refreshing)
                DetailChevron()
            }
            readings()
        }
    }
}

@Composable
private fun DetailChevron() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(16.dp)) {
        val tail = if (layoutDirection == LayoutDirection.Rtl) size.width * 0.65f else size.width * 0.35f
        val tip = Offset(size.width - tail, center.y)
        val stroke = 2.dp.toPx()
        drawLine(color, Offset(tail, size.height * 0.2f), tip, stroke, cap = StrokeCap.Round)
        drawLine(color, tip, Offset(tail, size.height * 0.8f), stroke, cap = StrokeCap.Round)
    }
}
