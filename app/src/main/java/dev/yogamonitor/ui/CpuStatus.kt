package dev.yogamonitor.ui

import dev.yogamonitor.data.MetricGroup
import dev.yogamonitor.data.MetricReading
import java.time.Instant

internal fun cpuSampleAgeLabel(reading: MetricReading?, now: Instant): String {
    if (reading == null) return ""
    val age = reading.sampleAge(now) ?: return "Prometheus sample age unavailable"
    return "Prometheus sample age · ${age.seconds} s"
}

internal val CpuState.hasPlottableHistory: Boolean
    get() = history?.points?.any { it.value != null } == true

internal fun cpuStatus(state: CpuState, now: Instant): RefreshStatus = metricRefreshStatus(
    readings = listOfNotNull(state.latest, state.average),
    now = now,
    hasHistory = state.hasPlottableHistory,
    hasCompleteReadings = state.latest != null && state.average != null,
    queryFailed = state.failed.any { it.group == MetricGroup.CPU },
    updatedAt = state.updatedAt,
    error = state.error,
)
