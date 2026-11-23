package dev.yogamonitor.ui

import dev.yogamonitor.data.BYTES_PER_GIB
import dev.yogamonitor.data.DiskData
import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiskStatusTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val total = MetricReading(100.0 * BYTES_PER_GIB, now, now.minusSeconds(10))
    private val free = total.copy(value = 80.0 * BYTES_PER_GIB)
    private val available = total.copy(value = 75.25 * BYTES_PER_GIB)
    private val data = DiskData(total = total, free = free, available = available)
    private val history = MetricHistory(
        now.minusSeconds(60), now, Duration.ofSeconds(15), null, listOf(MetricPoint(now, 21.0)),
    )
    private val complete = DiskState(data = data, history = history, updatedAt = now)

    @Test
    fun summaryFormatsLatestUtilisationAndAvailableCapacity() {
        val summary = diskSummary(complete, now)
        val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
        assertEquals("${format.format(21.0)}%", summary.utilisation)
        assertEquals("${format.format(75.25)} GiB", summary.available)
        assertEquals(RefreshStatus.CURRENT, summary.status)
        assertEquals(
            "Root disk. Latest utilisation ${summary.utilisation}. Available capacity ${summary.available}. " +
                "Root disk · Current measurements",
            summary.contentDescription,
        )
    }

    @Test
    fun summaryDistinguishesMissingValuesFromZero() {
        val initial = diskSummary(DiskState(), now)
        assertEquals(RefreshStatus.WAITING, initial.status)
        assertEquals("Unavailable", initial.utilisation)
        assertNull(initial.available)
        assertEquals(RefreshStatus.UNAVAILABLE, diskSummary(DiskState(updatedAt = now), now).status)
        val partial = diskSummary(complete.copy(data = data.copy(available = null)), now)
        assertEquals("Unavailable", partial.utilisation)
        assertNull(partial.available)
        assertEquals(
            "Root disk. Latest utilisation Unavailable. Available capacity unavailable. Root disk · Partial data",
            partial.contentDescription,
        )
    }

    @Test
    fun summaryAnnouncesStaleUnverifiedAndRetainedCapacityDuringRefresh() {
        val stale = complete.copy(data = data.copy(available = available.copy(sampleAt = now.minusSeconds(45))))
        val unverified = complete.copy(data = data.copy(available = available.copy(sampleAt = null)))
        val retained = complete.copy(error = "Test connection error")
        for ((state, status) in listOf(
            stale to RefreshStatus.STALE,
            unverified to RefreshStatus.UNVERIFIED,
            retained to RefreshStatus.PREVIOUS,
        )) {
            val summary = diskSummary(state, now)
            assertEquals(status, summary.status)
            assertEquals(diskSummary(complete, now).available, summary.available)
            val refreshing = diskSummary(state.copy(loading = true), now)
            assertEquals(
                "Root disk. Latest utilisation ${summary.utilisation}. Available capacity ${summary.available}. " +
                    "Refreshing Root disk · ${status.label}",
                refreshing.contentDescription,
            )
        }
    }

    @Test
    fun completeFreshFilesystemIsCurrentEvenAtFullUtilisation() {
        assertEquals(RefreshStatus.CURRENT, diskStatus(complete, now))
        val full = data.copy(free = free.copy(value = 0.0), available = available.copy(value = 0.0))
        assertEquals(100.0, full.utilisation?.value)
        val summary = diskSummary(complete.copy(data = full, failed = setOf(GrafanaQueryPart.RAM_LATEST)), now)
        assertEquals(RefreshStatus.CURRENT, summary.status)
        assertEquals("100%", summary.utilisation)
        assertEquals("0 GiB", summary.available)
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
