package dev.yogamonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import dev.yogamonitor.data.MetricReading
import java.time.Instant

internal enum class RefreshStatus(val label: String) {
    WAITING("No result yet"),
    CURRENT("Current measurements"),
    STALE("Stale measurements"),
    PARTIAL("Partial data"),
    UNVERIFIED("Source freshness unverified"),
    PREVIOUS("Previous data"),
    UNAVAILABLE("Measurements unavailable"),
    ERROR("Refresh failed");

    fun description(metric: String, refreshing: Boolean): String = when {
        !refreshing -> "$metric · $label"
        this == WAITING || this == CURRENT -> "Refreshing $metric"
        else -> "Refreshing $metric · $label"
    }
}

internal enum class SourceFreshness(val warning: String?) {
    FRESH(null),
    STALE("Stale reading"),
    UNVERIFIED("Source age unverified"),
}

internal fun sourceFreshness(readings: List<MetricReading>, now: Instant): SourceFreshness? = when {
    readings.any { it.sampleAge(now) != null && it.isStale(now) } -> SourceFreshness.STALE
    readings.any { it.sampleAge(now) == null } -> SourceFreshness.UNVERIFIED
    readings.isNotEmpty() -> SourceFreshness.FRESH
    else -> null
}

internal fun metricRefreshStatus(
    readings: List<MetricReading>,
    now: Instant,
    hasHistory: Boolean,
    hasCompleteReadings: Boolean,
    queryFailed: Boolean,
    updatedAt: Instant?,
    error: String?,
): RefreshStatus {
    if (error != null) {
        return if (readings.isNotEmpty() || hasHistory) RefreshStatus.PREVIOUS else RefreshStatus.ERROR
    }
    if (readings.isEmpty() && !hasHistory) {
        return when {
            queryFailed -> RefreshStatus.ERROR
            updatedAt == null -> RefreshStatus.WAITING
            else -> RefreshStatus.UNAVAILABLE
        }
    }
    val freshness = sourceFreshness(readings, now)
    if (freshness == SourceFreshness.STALE) return RefreshStatus.STALE
    if (queryFailed || !hasCompleteReadings || !hasHistory) return RefreshStatus.PARTIAL
    if (freshness == SourceFreshness.UNVERIFIED) return RefreshStatus.UNVERIFIED
    return RefreshStatus.CURRENT
}

@Composable
internal fun RefreshStatusIndicator(metric: String, status: RefreshStatus, refreshing: Boolean) {
    val dark = isSystemInDarkTheme()
    val color = when (status) {
        RefreshStatus.WAITING -> MaterialTheme.colorScheme.onSurfaceVariant
        RefreshStatus.CURRENT -> if (dark) Color(0xFF81D9A0) else Color(0xFF18763E)
        RefreshStatus.ERROR, RefreshStatus.UNAVAILABLE -> MaterialTheme.colorScheme.error
        else -> if (dark) Color(0xFFFFC678) else Color(0xFF985700)
    }
    Box(
        Modifier.size(24.dp).clearAndSetSemantics {
            contentDescription = status.description(metric, refreshing)
            if (refreshing) progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        },
        contentAlignment = Alignment.Center,
    ) {
        if (refreshing) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        }
    }
}
