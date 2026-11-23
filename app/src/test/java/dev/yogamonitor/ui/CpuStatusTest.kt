package dev.yogamonitor.ui

import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class CpuStatusTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val reading = MetricReading(35.0, now, now.minusSeconds(10))
    private val complete = CpuState(
        history = MetricHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15), null, listOf(MetricPoint(now, 35.0)),
        ),
        latest = reading,
        average = reading,
        updatedAt = now,
    )

    @Test
    fun sampleAgeLabelUsesTheSourceTimestampIncludingAStaleOrZeroAge() {
        assertEquals("Prometheus sample age · 10 s", cpuSampleAgeLabel(reading, now))
        assertEquals("Prometheus sample age · 46 s", cpuSampleAgeLabel(reading, now.plusSeconds(36)))
        assertEquals("Prometheus sample age · 0 s", cpuSampleAgeLabel(reading.copy(sampleAt = now), now))
    }

    @Test
    fun sampleAgeLabelDistinguishesAnUnverifiedTimestampFromAMissingReading() {
        assertEquals("", cpuSampleAgeLabel(null, now))
        assertEquals("Prometheus sample age unavailable", cpuSampleAgeLabel(reading.copy(sampleAt = null), now))
        assertEquals(
            "Prometheus sample age unavailable", cpuSampleAgeLabel(reading.copy(sampleAt = now.plusSeconds(1)), now),
        )
    }

    @Test
    fun initialAndEmptyResultsHaveDistinctStatuses() {
        assertEquals(RefreshStatus.WAITING, cpuStatus(CpuState(), now))
        assertEquals(RefreshStatus.UNAVAILABLE, cpuStatus(CpuState(updatedAt = now), now))
        assertEquals(
            RefreshStatus.UNAVAILABLE,
            cpuStatus(complete.copy(latest = null, average = null, history = complete.history?.copy(points = emptyList())), now),
        )
    }

    @Test
    fun currentRequiresFreshSourceSamplesAndIgnoresFailuresInOtherPanels() {
        assertEquals(RefreshStatus.CURRENT, cpuStatus(complete, now))
        assertEquals(
            RefreshStatus.CURRENT,
            cpuStatus(complete.copy(failed = setOf(GrafanaQueryPart.RAM_LATEST)), now),
        )
    }

    @Test
    fun bothReadingsCanMakeTheCardStaleAtTheSourceAgeThreshold() {
        val staleReading = reading.copy(sampleAt = now.minusSeconds(45))
        assertEquals("Stale reading", sourceFreshness(listOf(staleReading), now)?.warning)
        assertEquals(SourceFreshness.FRESH, sourceFreshness(listOf(reading), now))
        assertEquals(RefreshStatus.STALE, cpuStatus(complete.copy(latest = staleReading), now))
        assertEquals(RefreshStatus.STALE, cpuStatus(complete.copy(average = staleReading), now))
        assertEquals(RefreshStatus.CURRENT, cpuStatus(complete, now.plusSeconds(35).minusNanos(1)))
        assertEquals(RefreshStatus.STALE, cpuStatus(complete, now.plusSeconds(35)))
    }

    @Test
    fun recentEvaluationCannotVerifyMissingOrFutureSourceTimestamps() {
        assertEquals(RefreshStatus.UNVERIFIED, cpuStatus(complete.copy(latest = reading.copy(sampleAt = null)), now))
        assertEquals(
            RefreshStatus.UNVERIFIED,
            cpuStatus(complete.copy(average = reading.copy(sampleAt = now.plusSeconds(1))), now),
        )
    }

    @Test
    fun cpuWithoutSourceTimeStaysUnverifiedAsItsEvaluationAgesAndDuringRefresh() {
        val unknown = reading.copy(sampleAt = null)
        val cpu = complete.copy(latest = unknown, average = unknown, loading = true)
        listOf(now.plusSeconds(44), now.plusSeconds(45), now.plusSeconds(90)).forEach { later ->
            assertEquals("Source age unverified", sourceFreshness(listOf(unknown), later)?.warning)
            assertEquals("Prometheus sample age unavailable", cpuSampleAgeLabel(unknown, later))
            val status = cpuStatus(cpu, later)
            assertEquals(RefreshStatus.UNVERIFIED, status)
            assertEquals("Refreshing CPU · Source freshness unverified", status.description("CPU", cpu.loading))
        }
        assertEquals(RefreshStatus.PREVIOUS, cpuStatus(cpu.copy(error = "Fixture refresh failure"), now.plusSeconds(90)))
    }

    @Test
    fun missingReadingsEmptyHistoryAndCpuQueryFailuresArePartialWhenDataRemains() {
        assertEquals(RefreshStatus.PARTIAL, cpuStatus(complete.copy(latest = null), now))
        assertEquals(RefreshStatus.PARTIAL, cpuStatus(complete.copy(history = null), now))
        assertEquals(
            RefreshStatus.PARTIAL,
            cpuStatus(complete.copy(failed = setOf(GrafanaQueryPart.CPU_AVERAGE_SAMPLE_TIME)), now),
        )
        assertEquals(RefreshStatus.PARTIAL, cpuStatus(CpuState(history = complete.history, updatedAt = now), now))
    }

    @Test
    fun failedRefreshQualifiesRetainedReadingsAndHistoryAsPrevious() {
        val failure = "Fixture refresh failure"
        assertEquals(RefreshStatus.PREVIOUS, cpuStatus(complete.copy(error = failure), now))
        assertEquals(RefreshStatus.PREVIOUS, cpuStatus(complete.copy(error = failure, loading = true), now))
        assertEquals(RefreshStatus.PREVIOUS, cpuStatus(CpuState(history = complete.history, error = failure), now))
        assertEquals(RefreshStatus.ERROR, cpuStatus(CpuState(error = failure), now))
        assertEquals(
            RefreshStatus.ERROR,
            cpuStatus(CpuState(updatedAt = now, failed = setOf(GrafanaQueryPart.CPU_HISTORY)), now),
        )
    }
}
