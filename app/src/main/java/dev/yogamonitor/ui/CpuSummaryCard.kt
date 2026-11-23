package dev.yogamonitor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.yogamonitor.metrics.MetricUnit
import java.time.Instant

internal data class CpuSummary(
    val latest: String,
    val average: String,
    val status: RefreshStatus,
    val refreshing: Boolean,
) {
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("CPU", style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("CPU", summary.status, summary.refreshing)
            }
            Text(summary.status.label, style = MaterialTheme.typography.labelMedium)
            Text("Latest utilisation", style = MaterialTheme.typography.labelLarge)
            Text(
                summary.latest,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text("5-minute average · ${summary.average}", style = MaterialTheme.typography.bodyMedium)
            Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}
