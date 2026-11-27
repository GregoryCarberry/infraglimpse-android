package dev.yogamonitor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

internal fun DockerPanelPresentation.summaryDescription(refreshing: Boolean): String = listOfNotNull(
    "Docker inventory",
    counts,
    stateCounts,
    completeness,
    status,
    refreshStatus.description("Docker", refreshing),
).joinToString(". ")

@Composable
internal fun DockerSummaryCard(state: DockerState, onOpen: () -> Unit) {
    val now = rememberDashboardTime(true, state)
    val panel = remember(state, now) { dockerPanelPresentation(state, now) }
    MetricSummaryCard(
        metric = "Docker",
        status = panel.refreshStatus,
        refreshing = state.loading,
        description = panel.summaryDescription(state.loading),
        onOpen = onOpen,
        actionLabel = "View Docker inventory",
    ) {
        Text(panel.counts ?: panel.status, style = MaterialTheme.typography.bodyLarge)
        val detail = panel.stateCounts ?: panel.completeness
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (panel.counts != null && panel.refreshStatus != RefreshStatus.CURRENT) {
            Text(panel.status, style = MaterialTheme.typography.bodySmall)
        }
    }
}
