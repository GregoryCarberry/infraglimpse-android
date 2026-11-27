package dev.yogamonitor.ui

import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuSummaryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val latest = MetricReading(0.0, now, now.minusSeconds(10))
    private val average = MetricReading(31.25, now, now.minusSeconds(12))
    private val live = CpuState(
        history = MetricHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15), null, listOf(MetricPoint(now, 0.0)),
        ),
        latest = latest,
        average = average,
        updatedAt = now,
    )

    @Test
    fun currentSummaryFormatsPercentagesAndKeepsARealZero() {
        val summary = cpuSummary(live, now)
        val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
        assertEquals("${format.format(0)}%", summary.latest)
        assertEquals("${format.format(31.25)}%", summary.average)
        assertEquals(RefreshStatus.CURRENT, summary.status)
        assertEquals(
            "CPU. Latest utilisation ${summary.latest}. Five-minute average ${summary.average}. CPU · Current measurements",
            summary.contentDescription,
        )
    }

    @Test
    fun initialAndUnavailableKeepMissingValuesAndDifferentStatuses() {
        val initial = cpuSummary(CpuState(), now)
        val unavailable = cpuSummary(CpuState(updatedAt = now), now)
        assertEquals(RefreshStatus.WAITING, initial.status)
        assertEquals(RefreshStatus.UNAVAILABLE, unavailable.status)
        for (summary in listOf(initial, unavailable)) {
            assertEquals("Unavailable", summary.latest)
            assertEquals("Unavailable", summary.average)
        }
        val missingLatest = cpuSummary(live.copy(latest = null), now)
        assertEquals("Unavailable", missingLatest.latest)
        assertEquals(RefreshStatus.PARTIAL, missingLatest.status)
    }

    @Test
    fun staleOrMissingSourceTimesAreNeverCurrentDespiteARecentUpdate() {
        val stale = live.copy(average = average.copy(sampleAt = now.minusSeconds(45)))
        assertEquals(RefreshStatus.STALE, cpuSummary(stale, now).status)
        val unverified = live.copy(latest = latest.copy(sampleAt = null))
        assertEquals(RefreshStatus.UNVERIFIED, cpuSummary(unverified, now).status)
    }

    @Test
    fun cardDescriptionRetainsTheDegradedIndicatorConditionDuringRefresh() {
        val stale = live.copy(average = average.copy(sampleAt = now.minusSeconds(45)), loading = true)
        val previous = live.copy(error = "Fixture failure", loading = true)
        val unverified = live.copy(latest = latest.copy(sampleAt = null), loading = true)
        val failed = CpuState(error = "Fixture failure", loading = true)
        for ((state, description) in listOf(
            stale to "Refreshing CPU · Stale measurements",
            previous to "Refreshing CPU · Previous data",
            unverified to "Refreshing CPU · Source freshness unverified",
            failed to "Refreshing CPU · Refresh failed",
        )) {
            val summary = cpuSummary(state, now)
            assertTrue(summary.contentDescription.endsWith(description))
            assertTrue(summary.refreshing)
        }
        val retained = cpuSummary(previous.copy(loading = false), now)
        assertEquals(RefreshStatus.PREVIOUS, retained.status)
        assertEquals(cpuSummary(live, now).latest, retained.latest)
    }

    @Test
    fun compactStatusLabelsDoNotReplaceTheFullIndicatorDescriptions() {
        val labels = mapOf(
            RefreshStatus.WAITING to "Waiting",
            RefreshStatus.CURRENT to "Current",
            RefreshStatus.STALE to "Stale",
            RefreshStatus.PARTIAL to "Partial data",
            RefreshStatus.UNVERIFIED to "Unverified",
            RefreshStatus.PREVIOUS to "Previous data",
            RefreshStatus.UNAVAILABLE to "Unavailable",
            RefreshStatus.ERROR to "Refresh failed",
        )
        RefreshStatus.entries.forEach { status ->
            val idle = CpuSummary("24%", "19%", status, refreshing = false)
            val refreshing = idle.copy(refreshing = true)
            assertEquals(labels.getValue(status), idle.status.compactLabel)
            assertEquals(idle.status.compactLabel, refreshing.status.compactLabel)
            assertTrue(idle.contentDescription.endsWith(status.description("CPU", refreshing = false)))
            assertTrue(refreshing.contentDescription.endsWith(status.description("CPU", refreshing = true)))
        }
    }

    @Test
    fun detailDiagnosticsKeepFullTimestampsAndHistoryExplanations() {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
        for (update in listOf(now, now.plusSeconds(61))) {
            assertEquals("Last successful update ${formatter.format(update)}", cpuLastUpdateLabel(update))
        }
        assertEquals("Last successful update —", cpuLastUpdateLabel(null))
        assertEquals("", cpuHistoryExplanation(null))
        assertEquals("Requested step · 15 s", cpuHistoryExplanation(live.history))
        val bucketed = requireNotNull(live.history).copy(peakBucket = Duration.ofMinutes(5))
        assertEquals("Highest 15-second evaluation per 5-minute bucket", cpuHistoryExplanation(bucketed))
    }

    @Test
    fun detailValuesKeepTheLongestPercentagesAndDistinguishMissingFromZero() {
        val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
        for (value in listOf(0.0, 99.9, 100.0)) {
            val retained = latest.copy(value = value, sampleAt = now.minusSeconds(60))
            assertEquals("${format.format(value)}%", cpuReadingValue(retained))
        }
        assertEquals("—", cpuReadingValue(null))
    }
}
