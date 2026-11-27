package dev.yogamonitor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun DockerInventoryScreen(
    state: DockerState,
    onRefresh: () -> Unit,
    onOpenContainer: (String) -> Unit,
    listState: LazyListState,
    modifier: Modifier,
) {
    val now = rememberDashboardTime(true, state)
    val panel = remember(state, now) { dockerPanelPresentation(state, now) }
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "inventory-summary") {
            DockerInventoryHeader(panel, state.loading, onRefresh)
        }
        items(panel.rows, key = { it.id }) { row ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(onClickLabel = "View container details", role = Role.Button) { onOpenContainer(row.id) }
                    .clearAndSetSemantics { contentDescription = row.contentDescription }
                    .padding(horizontal = 16.dp),
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DockerContainerRow(row, Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun DockerInventoryHeader(panel: DockerPanelPresentation, refreshing: Boolean, onRefresh: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Inventory", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                RefreshStatusIndicator("Docker", panel.refreshStatus, refreshing)
                MonitoringRefreshButton(onRefresh)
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
            panel.completeness?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            LastSuccessfulUpdate(panel.inventorySourceUpdatedAt, label = "Inventory source updated")
            LastSuccessfulUpdate(panel.lastSuccessfulInventoryAt, label = "Last successful inventory refresh")
            panel.notices.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            panel.emptyMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun DockerContainerRow(row: DockerPanelRow, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
