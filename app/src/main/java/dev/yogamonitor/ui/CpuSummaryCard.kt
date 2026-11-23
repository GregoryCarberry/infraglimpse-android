package dev.yogamonitor.ui

import androidx.compose.runtime.Composable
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
    MetricSummaryCard(
        metric = "CPU",
        value = summary.latest,
        secondary = "5-minute average · ${summary.average}",
        status = summary.status,
        refreshing = summary.refreshing,
        description = summary.contentDescription,
        onOpen = onOpen,
    )
}
