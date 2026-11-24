package dev.yogamonitor.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.yogamonitor.data.DockerContainerState
import dev.yogamonitor.data.DockerContainerView
import dev.yogamonitor.data.DockerFreshness
import dev.yogamonitor.data.DockerInventorySelection
import dev.yogamonitor.data.DockerInventoryStatus
import java.time.Duration
import java.time.Instant
import java.util.Locale

internal data class DockerContainerDetail(
    val row: DockerPanelRow?,
    val absenceMessage: String?,
    val status: RefreshStatus,
    val inventoryLabel: String,
    val inventoryEvaluatedAt: Instant?,
    val inventorySourceAt: Instant?,
    val lastSuccessfulInventoryAt: Instant?,
    val cpuSampleAt: Instant?,
    val memorySampleAt: Instant?,
    val error: String?,
    val notices: List<String>,
)

internal fun dockerContainerDetail(
    id: String,
    state: DockerState,
    now: Instant,
    locale: Locale = Locale.getDefault(),
): DockerContainerDetail {
    val view = state.view(now)
    val inventory = if (view != null && view.evaluatedAt > now && view.inventoryStatus == DockerInventoryStatus.FRESH) {
        DockerInventoryStatus.UNVERIFIED
    } else {
        view?.inventoryStatus ?: state.inventoryStatus(now)
    }
    val container = view?.containers?.firstOrNull { it.id == id }
    val authoritative = view != null && !view.isRetained &&
        inventory == DockerInventoryStatus.FRESH && view.selection == DockerInventorySelection.COMPLETE &&
        view.knownTotalContainers == view.displayedContainers
    val absence = when {
        container != null -> null
        authoritative -> "Container is no longer in the current inventory."
        inventory == null -> "Waiting for Docker inventory to verify this container."
        else -> "Container could not be verified in the current inventory."
    }
    val inventoryLabel = inventory.label() + when {
        view?.isRetained == true -> " · Previous data"
        view?.selection == DockerInventorySelection.TRUNCATED -> " · List truncated"
        else -> ""
    }
    val status = when {
        container == null && authoritative -> RefreshStatus.UNAVAILABLE
        inventory == null -> RefreshStatus.WAITING
        container == null -> RefreshStatus.UNVERIFIED
        view?.isRetained == true -> RefreshStatus.PREVIOUS
        inventory == DockerInventoryStatus.STALE -> RefreshStatus.STALE
        inventory == DockerInventoryStatus.UNVERIFIED || container.currentState == null -> RefreshStatus.UNVERIFIED
        !authoritative -> RefreshStatus.PARTIAL
        else -> container.measurementStatus()
    }
    fun observed(at: Instant?) = at?.takeUnless { it > now }
    return DockerContainerDetail(
        row = container?.present(dockerNumberFormat(locale)),
        absenceMessage = absence,
        status = status,
        inventoryLabel = inventoryLabel,
        inventoryEvaluatedAt = observed(view?.evaluatedAt),
        inventorySourceAt = observed(view?.inventoryLastSuccessAt),
        lastSuccessfulInventoryAt = observed(state.lastSuccessfulInventoryAt),
        cpuSampleAt = observed(container?.cpuPercentOfCore?.sampleAt),
        memorySampleAt = observed(container?.memoryWorkingSetMiB?.sampleAt),
        error = state.error,
        notices = dockerNotices(view, inventory, state.error),
    )
}

private fun DockerContainerView.measurementStatus(): RefreshStatus {
    val readings = listOf(cpuPercentOfCore, memoryWorkingSetMiB)
    return when {
        currentState == DockerContainerState.UNKNOWN -> RefreshStatus.PARTIAL
        currentState == DockerContainerState.STOPPED -> RefreshStatus.CURRENT
        readings.any { it.freshness == DockerFreshness.STALE } -> RefreshStatus.STALE
        readings.any { it.isRetained } -> RefreshStatus.PREVIOUS
        readings.any { it.freshness == DockerFreshness.UNVERIFIED } -> RefreshStatus.UNVERIFIED
        readings.any { it.currentValue == null } -> RefreshStatus.PARTIAL
        else -> RefreshStatus.CURRENT
    }
}

@Composable
internal fun DockerContainerDetailScreen(
    id: String,
    state: DockerState,
    onRefresh: () -> Unit,
    scrollState: ScrollState,
    modifier: Modifier,
) {
    val now = rememberDashboardTime(true, state)
    val detail = remember(id, state, now) { dockerContainerDetail(id, state, now) }
    Column(
        modifier.verticalScroll(scrollState).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        detail.row?.name ?: "Selected container",
                        Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    RefreshStatusIndicator("Container", detail.status, state.loading)
                    MonitoringRefreshButton(onRefresh)
                }
                Text("Container ID", style = MaterialTheme.typography.labelMedium)
                Text(id, style = MaterialTheme.typography.bodySmall)
                detail.row?.let { Text(it.state, style = MaterialTheme.typography.titleMedium) }
                detail.absenceMessage?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                Text(detail.inventoryLabel, style = MaterialTheme.typography.labelMedium)
                ObservationTime("Inventory evaluated", detail.inventoryEvaluatedAt, now)
                ObservationTime("Inventory source updated", detail.inventorySourceAt, now)
                LastSuccessfulUpdate(detail.lastSuccessfulInventoryAt, "Last successful inventory refresh")
                detail.error?.let {
                    Text(
                        it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                }
                detail.notices.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        detail.row?.let { row ->
            ContainerResource("CPU · percentage of one core", row.cpu, detail.cpuSampleAt, now)
            ContainerResource("Memory working set", row.memory, detail.memorySampleAt, now)
        }
    }
}

@Composable
private fun ContainerResource(label: String, reading: DockerPanelReading, sampleAt: Instant?, now: Instant) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(reading.value, style = MaterialTheme.typography.headlineSmall)
            Text(
                reading.status ?: "Current", style = MaterialTheme.typography.bodySmall,
                color = if (reading.statusIsWarning) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ObservationTime("Prometheus sample", sampleAt, now)
        }
    }
}

@Composable
private fun ObservationTime(label: String, timestamp: Instant?, now: Instant) {
    if (timestamp == null) {
        Text("$label time unavailable", style = MaterialTheme.typography.bodySmall)
    } else {
        LastSuccessfulUpdate(timestamp, "$label (${Duration.between(timestamp, now).seconds} s ago) ·")
    }
}
