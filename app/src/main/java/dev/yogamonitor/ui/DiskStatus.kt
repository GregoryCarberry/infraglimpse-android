package dev.yogamonitor.ui

import dev.yogamonitor.data.MetricGroup
import java.time.Instant

internal val DiskState.hasPlottableHistory: Boolean
    get() = history?.points?.any { it.value != null } == true

internal fun diskStatus(state: DiskState, now: Instant): RefreshStatus {
    val data = state.data
    return metricRefreshStatus(
        readings = listOfNotNull(data.total, data.free, data.available),
        now = now,
        hasHistory = state.hasPlottableHistory,
        hasCompleteReadings = data.utilisation != null,
        queryFailed = state.failed.any { it.group == MetricGroup.DISK },
        updatedAt = state.updatedAt,
        error = state.error,
    )
}
