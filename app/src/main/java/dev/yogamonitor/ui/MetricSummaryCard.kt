package dev.yogamonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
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
            MetricSummaryHeader(metric, status, refreshing)
            readings()
        }
    }
}

@Composable
private fun MetricSummaryHeader(metric: String, status: RefreshStatus, refreshing: Boolean) {
    val titleStyle = MaterialTheme.typography.titleLarge
    val statusStyle = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val gap = 8.dp
    val adornmentsWidth = with(LocalDensity.current) { (24.dp + 16.dp + gap * 3).roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val titleWidth = measurer.measure(metric, titleStyle, softWrap = false).size.width
        // Use every status label so that refresh results cannot switch the header arrangement.
        val statusWidth = RefreshStatus.entries.maxOf {
            measurer.measure(it.compactLabel, statusStyle, softWrap = false).size.width
        }
        val inline = titleWidth + statusWidth + adornmentsWidth <= constraints.maxWidth
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (inline) {
                    Text(metric, style = titleStyle)
                    Text(
                        status.compactLabel,
                        Modifier.weight(1f),
                        style = statusStyle,
                        textAlign = TextAlign.End,
                    )
                } else {
                    Text(metric, Modifier.weight(1f), style = titleStyle)
                }
                RefreshStatusIndicator(metric, status, refreshing)
                DetailChevron()
            }
            if (!inline) {
                Text(status.compactLabel, Modifier.fillMaxWidth(), style = statusStyle)
            }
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
