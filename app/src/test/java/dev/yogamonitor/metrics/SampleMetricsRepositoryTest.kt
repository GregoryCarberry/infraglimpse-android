package dev.yogamonitor.metrics

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleMetricsRepositoryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val repository = SampleMetricsRepository { now }

    @Test
    fun providesEveryMetricForEachSupportedRange() = runBlocking {
        HistoryRange.entries.forEach { range ->
            val snapshot = repository.load(range)
            assertEquals(now, snapshot.to)
            assertEquals(now.minus(range.duration), snapshot.from)
            assertEquals(listOf("RAM", "Disk", "Network", "Docker"), snapshot.metrics.map { it.name })
            snapshot.metrics.forEach { metric ->
                metric.series.forEach { series ->
                    assertEquals(61, series.points.size)
                    assertEquals(snapshot.from, series.points.first().time)
                    assertEquals(snapshot.to, series.points.last().time)
                    assertTrue(series.points.zipWithNext().all { (first, next) -> first.time < next.time })
                    assertTrue(series.points.all { point ->
                        val value = requireNotNull(point.value)
                        when (metric.unit) {
                            MetricUnit.PERCENT -> value in 0.0..100.0
                            MetricUnit.MEGABITS_PER_SECOND -> value.isFinite() && value >= 0
                            MetricUnit.COUNT -> value >= 0 && value == value.toInt().toDouble()
                        }
                    })
                }
            }
        }
    }

    @Test
    fun latestSamplesMatchAcrossTimeRanges() = runBlocking {
        val short = repository.load(HistoryRange.FIFTEEN_MINUTES)
        val long = repository.load(HistoryRange.ONE_DAY)
        assertEquals(
            short.metrics.flatMap { it.series }.map { it.points.last() },
            long.metrics.flatMap { it.series }.map { it.points.last() },
        )
    }
}
