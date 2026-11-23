package dev.yogamonitor.ui

import dev.yogamonitor.data.MetricGroup
import java.time.Instant

internal val RamState.hasPlottableHistory: Boolean
    get() = history?.points?.any { it.value != null } == true

internal fun ramStatus(state: RamState, now: Instant): RefreshStatus {
    val data = state.data
    return metricRefreshStatus(
        readings = listOfNotNull(data.utilisation, data.total, data.available),
        now = now,
        hasHistory = state.hasPlottableHistory,
        hasCompleteReadings = data.utilisation != null && data.effectiveUsedGiB != null,
        queryFailed = state.failed.any { it.group == MetricGroup.RAM },
        updatedAt = state.updatedAt,
        error = state.error,
    )
}
