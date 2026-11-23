package dev.yogamonitor.ui

import androidx.compose.runtime.Composable
import dev.yogamonitor.metrics.MetricUnit
import java.time.Instant

internal data class RamSummary(
    val utilisation: String,
    val available: String?,
    val status: RefreshStatus,
    val refreshing: Boolean,
) {
    val contentDescription: String
        get() = "RAM. Latest utilisation $utilisation. Available memory ${available ?: "unavailable"}. " +
            status.description("RAM", refreshing)
}

internal fun ramSummary(state: RamState, now: Instant): RamSummary = RamSummary(
    utilisation = formatValue(state.data.utilisation?.value, MetricUnit.PERCENT),
    available = formatCapacity(state.data.availableGiB),
    status = ramStatus(state, now),
    refreshing = state.loading,
)

@Composable
internal fun RamSummaryCard(state: RamState, onOpen: () -> Unit) {
    val data = state.data
    val summary = ramSummary(state, rememberReadingTime(data.utilisation, data.total, data.available))
    MetricSummaryCard(
        metric = "RAM",
        value = summary.utilisation,
        secondary = "Available · ${summary.available ?: "—"}",
        status = summary.status,
        refreshing = summary.refreshing,
        description = summary.contentDescription,
        onOpen = onOpen,
    )
}
