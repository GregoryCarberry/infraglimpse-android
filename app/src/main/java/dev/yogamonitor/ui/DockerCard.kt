package dev.yogamonitor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun DockerCard(state: DockerState) {
    val now = rememberDashboardTime(true, state)
    val panel = remember(state, now) { dockerPanelPresentation(state, now) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Docker", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("Docker", panel.refreshStatus, state.loading)
            }
            Text(
                panel.status, style = MaterialTheme.typography.labelMedium, minLines = 2,
                color = if (panel.statusIsWarning) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            if (panel.error != null) {
                Text(
                    panel.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                )
            }
            panel.counts?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            panel.stateCounts?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (panel.inventorySourceUpdatedAt != null) {
                LastSuccessfulUpdate(panel.inventorySourceUpdatedAt, label = "Last successful inventory update")
            } else {
                LastSuccessfulUpdate(panel.lastSuccessfulInventoryAt, label = "Last successful inventory refresh")
            }
            panel.notices.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            panel.emptyMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            panel.rows.forEach { row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DockerContainerRow(row)
            }
        }
    }
}

@Composable
private fun DockerContainerRow(row: DockerPanelRow) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(row.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.alignByBaseline())
            Text(
                row.state, style = MaterialTheme.typography.bodySmall, modifier = Modifier.alignByBaseline(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DockerResource("CPU per core", row.cpu)
            DockerResource("Memory working set", row.memory)
        }
    }
}

@Composable
private fun DockerResource(label: String, reading: DockerPanelReading) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(reading.value, style = MaterialTheme.typography.bodyMedium)
        reading.status?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall,
                color = if (reading.statusIsWarning) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
