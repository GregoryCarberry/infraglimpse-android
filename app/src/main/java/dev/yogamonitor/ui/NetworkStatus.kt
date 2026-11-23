package dev.yogamonitor.ui

import dev.yogamonitor.data.MetricGroup
import java.time.Instant

internal val NetworkHistory?.plottableDirections: Set<String>
    get() = this?.series.orEmpty().filter { series -> series.points.any { it.value != null } }
        .mapTo(mutableSetOf()) { it.label }

internal fun networkStatus(state: NetworkState, now: Instant): RefreshStatus {
    val directions = state.history.plottableDirections
    return metricRefreshStatus(
        readings = listOfNotNull(state.rx, state.tx),
        now = now,
        hasHistory = directions.isNotEmpty(),
        hasCompleteReadings = state.rx != null && state.tx != null && "RX" in directions && "TX" in directions,
        queryFailed = state.failed.any { it.group == MetricGroup.NETWORK },
        updatedAt = state.updatedAt,
        error = state.error,
    )
}
