package dev.yogamonitor.metrics

import java.time.Duration
import java.time.Instant
import kotlin.math.round
import kotlin.math.sin

enum class HistoryRange(val label: String, val duration: Duration) {
    FIFTEEN_MINUTES("15 min", Duration.ofMinutes(15)),
    ONE_HOUR("1 hour", Duration.ofHours(1)),
    SIX_HOURS("6 hours", Duration.ofHours(6)),
    ONE_DAY("24 hours", Duration.ofDays(1)),
}

enum class MetricUnit { PERCENT, MEGABITS_PER_SECOND, COUNT }

data class MetricPoint(val time: Instant, val value: Double?)
data class MetricSeries(val label: String, val points: List<MetricPoint>)
data class Metric(val name: String, val unit: MetricUnit, val series: List<MetricSeries>)
data class DashboardSnapshot(val from: Instant, val to: Instant, val metrics: List<Metric>)

fun interface MetricsRepository {
    suspend fun load(range: HistoryRange): DashboardSnapshot
}

class SampleMetricsRepository(
    private val now: () -> Instant = Instant::now,
) : MetricsRepository {
    override suspend fun load(range: HistoryRange): DashboardSnapshot {
        val end = now()
        val start = end.minus(range.duration)

        fun series(label: String, baseline: Double, amplitude: Double, phase: Double): MetricSeries {
            val points = (0..60).map { index ->
                val time = start.plusMillis(range.duration.toMillis() * index / 60)
                val minutes = time.epochSecond / 60.0
                val wave = 0.7 * sin(minutes / 12 + phase) + 0.3 * sin(minutes / 3 + phase)
                MetricPoint(time, baseline + amplitude * wave)
            }
            return MetricSeries(label, points)
        }

        return DashboardSnapshot(
            from = start,
            to = end,
            metrics = listOf(
                Metric("RAM", MetricUnit.PERCENT, listOf(series("Memory used", 58.0, 6.0, 0.8))),
                Metric("Disk", MetricUnit.PERCENT, listOf(series("Root filesystem used", 69.0, 1.5, 1.5))),
                Metric(
                    "Network", MetricUnit.MEGABITS_PER_SECOND,
                    listOf(series("Receive", 14.0, 12.0, 1.8), series("Transmit", 6.0, 5.0, 2.5)),
                ),
                Metric(
                    "Docker", MetricUnit.COUNT,
                    listOf(series("Running containers", 7.0, 1.0, 3.0).let { counts ->
                        counts.copy(points = counts.points.map { it.copy(value = it.value?.let(::round)) })
                    }),
                ),
            ),
        )
    }
}
