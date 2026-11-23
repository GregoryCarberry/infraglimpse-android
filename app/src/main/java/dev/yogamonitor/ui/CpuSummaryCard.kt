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
import dev.yogamonitor.metrics.MetricUnit
import java.time.Instant

internal data class CpuSummary(
    val latest: String,
    val average: String,
    val status: RefreshStatus,
    val refreshing: Boolean,
) {
    val statusLabel: String
        get() = when (status) {
            RefreshStatus.WAITING -> "Waiting"
            RefreshStatus.CURRENT -> "Current"
            RefreshStatus.STALE -> "Stale"
            RefreshStatus.PARTIAL -> "Partial data"
            RefreshStatus.UNVERIFIED -> "Unverified"
            RefreshStatus.PREVIOUS -> "Previous data"
            RefreshStatus.UNAVAILABLE -> "Unavailable"
            RefreshStatus.ERROR -> "Refresh failed"
        }

    val contentDescription: String
        get() = "CPU. Latest utilisation $latest. Five-minute average $average. " +
            status.description("CPU", refreshing)
}

internal fun cpuSummary(state: CpuState, now: Instant): CpuSummary = CpuSummary(
    latest = formatValue(state.latest?.value, MetricUnit.PERCENT),
    average = formatValue(state.average?.value, MetricUnit.PERCENT),
    status = cpuStatus(state, now),
    refreshing = state.loading,
)

@Composable
internal fun CpuSummaryCard(state: CpuState, onOpen: () -> Unit) {
    val summary = cpuSummary(state, rememberReadingTime(state.latest, state.average))
    val action = "View CPU details"
    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onOpen)
            .clearAndSetSemantics { contentDescription = summary.contentDescription },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("CPU", style = MaterialTheme.typography.titleLarge)
                Text(
                    summary.statusLabel,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.End,
                )
                RefreshStatusIndicator("CPU", summary.status, summary.refreshing)
                CpuDetailChevron()
            }
            Text(
                summary.latest,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text("5-minute average · ${summary.average}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun CpuDetailChevron() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(16.dp)) {
        val tail = if (layoutDirection == LayoutDirection.Rtl) size.width * 0.65f else size.width * 0.35f
        val tip = Offset(size.width - tail, center.y)
        val stroke = 2.dp.toPx()
        drawLine(color, Offset(tail, size.height * 0.2f), tip, stroke, cap = StrokeCap.Round)
        drawLine(color, tip, Offset(tail, size.height * 0.8f), stroke, cap = StrokeCap.Round)
    }
}
