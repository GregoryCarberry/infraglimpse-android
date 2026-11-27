package dev.yogamonitor.ui

import androidx.compose.runtime.Composable
import dev.yogamonitor.metrics.MetricUnit
import java.time.Instant

private const val ROOT_DISK = "Root disk"

internal data class DiskSummary(
    val utilisation: String,
    val available: String?,
    val status: RefreshStatus,
    val refreshing: Boolean,
) {
    val contentDescription: String
        get() = "$ROOT_DISK. Latest utilisation $utilisation. Available capacity ${available ?: "unavailable"}. " +
            status.description(ROOT_DISK, refreshing)
}

internal fun diskSummary(state: DiskState, now: Instant): DiskSummary = DiskSummary(
    utilisation = formatValue(state.data.utilisation?.value, MetricUnit.PERCENT),
    available = formatCapacity(state.data.availableGiB),
    status = diskStatus(state, now),
    refreshing = state.loading,
)

@Composable
internal fun DiskSummaryCard(state: DiskState, onOpen: () -> Unit) {
    val data = state.data
    val summary = diskSummary(state, rememberReadingTime(data.total, data.free, data.available))
    MetricSummaryCard(
        metric = ROOT_DISK,
        value = summary.utilisation,
        secondary = "Available · ${summary.available ?: "—"}",
        status = summary.status,
        refreshing = summary.refreshing,
        description = summary.contentDescription,
        onOpen = onOpen,
    )
}
