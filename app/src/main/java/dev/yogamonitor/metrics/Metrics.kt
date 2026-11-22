package dev.yogamonitor.metrics

import java.time.Duration
import java.time.Instant

enum class HistoryRange(val label: String, val duration: Duration) {
    FIFTEEN_MINUTES("15 min", Duration.ofMinutes(15)),
    ONE_HOUR("1 hour", Duration.ofHours(1)),
    SIX_HOURS("6 hours", Duration.ofHours(6)),
    ONE_DAY("24 hours", Duration.ofDays(1)),
}

enum class MetricUnit { PERCENT, MEGABITS_PER_SECOND }

data class MetricPoint(val time: Instant, val value: Double?)
data class MetricSeries(val label: String, val points: List<MetricPoint>)
data class Metric(val name: String, val unit: MetricUnit, val series: List<MetricSeries>)
