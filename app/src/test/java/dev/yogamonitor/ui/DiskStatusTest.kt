package dev.yogamonitor.ui

import dev.yogamonitor.data.DiskData
import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class DiskStatusTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val total = MetricReading(100.0, now, now.minusSeconds(10))
    private val free = total.copy(value = 80.0)
    private val available = total.copy(value = 75.0)
    private val data = DiskData(total = total, free = free, available = available)
    private val history = MetricHistory(
        now.minusSeconds(60), now, Duration.ofSeconds(15), null, listOf(MetricPoint(now, 21.0)),
    )
    private val complete = DiskState(data = data, history = history, updatedAt = now)

    @Test
    fun completeFreshFilesystemIsCurrentEvenAtFullUtilisation() {
        assertEquals(RefreshStatus.CURRENT, diskStatus(complete, now))
        val full = data.copy(free = free.copy(value = 0.0), available = available.copy(value = 0.0))
        assertEquals(100.0, full.utilisation?.value)
        assertEquals(
            RefreshStatus.CURRENT,
            diskStatus(complete.copy(data = full, failed = setOf(GrafanaQueryPart.RAM_LATEST)), now),
        )
    }

    @Test
    fun anyKnownSourceTimestampBecomesStaleAt45SecondsDespiteRecentEvaluation() {
        assertEquals(RefreshStatus.CURRENT, diskStatus(complete, now.plusSeconds(35).minusNanos(1)))
        val staleAt = now.minusSeconds(45)
        listOf(
            data.copy(total = total.copy(sampleAt = staleAt)),
            data.copy(free = free.copy(sampleAt = staleAt)),
            data.copy(available = available.copy(sampleAt = staleAt)),
        ).forEach { assertEquals(RefreshStatus.STALE, diskStatus(complete.copy(data = it), now)) }
    }

    @Test
    fun missingAndFutureSourceTimesDoNotEstablishFreshness() {
        listOf(null, now.plusSeconds(1)).forEach { sampleAt ->
            assertEquals(
                RefreshStatus.UNVERIFIED,
                diskStatus(complete.copy(data = data.copy(free = free.copy(sampleAt = sampleAt))), now),
            )
        }
    }

    @Test
    fun incompleteReadingsHistoryAndDiskQueryErrorsArePartialWhenDataRemains() {
        listOf(
            complete.copy(data = data.copy(free = null)),
            complete.copy(data = data.copy(available = available.copy(evaluatedAt = now.minusSeconds(15)))),
            complete.copy(history = history.copy(points = listOf(MetricPoint(now, null)))),
            complete.copy(failed = setOf(GrafanaQueryPart.DISK_SIZE_HISTORY)),
            complete.copy(failed = setOf(GrafanaQueryPart.DISK_SAMPLE_TIME)),
        ).forEach { assertEquals(RefreshStatus.PARTIAL, diskStatus(it, now)) }
    }

    @Test
    fun failedRefreshKeepsPreviousDataAndReportsItDuringRetry() {
        val failure = "Test connection error"
        val retained = complete.copy(error = failure, loading = true)
        val status = diskStatus(retained, now)
        assertEquals(RefreshStatus.PREVIOUS, status)
        assertEquals("Refreshing Disk · Previous data", status.description("Disk", retained.loading))
        assertEquals(RefreshStatus.PREVIOUS, diskStatus(retained, now.plusSeconds(90)))
        assertEquals(RefreshStatus.PREVIOUS, diskStatus(DiskState(history = history, error = failure), now))
        assertEquals(RefreshStatus.PREVIOUS, diskStatus(DiskState(data = DiskData(free = free), error = failure), now))
    }

    @Test
    fun initialEmptyAndFailedStatesRemainDistinct() {
        assertEquals(RefreshStatus.WAITING, diskStatus(DiskState(loading = true), now))
        assertEquals(RefreshStatus.UNAVAILABLE, diskStatus(DiskState(updatedAt = now), now))
        assertEquals(RefreshStatus.ERROR, diskStatus(DiskState(error = "Test connection error"), now))
        assertEquals(
            RefreshStatus.ERROR,
            diskStatus(DiskState(updatedAt = now, failed = setOf(GrafanaQueryPart.DISK_SIZE)), now),
        )
    }
}
