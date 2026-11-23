package dev.yogamonitor.ui

import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.metrics.MetricSeries
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkStatusTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val rx = MetricReading(0.069, now, now.minusSeconds(10))
    private val tx = MetricReading(0.075, now, now.minusSeconds(20))
    private val staleAt = now.minusSeconds(45)
    private val history = NetworkHistory(
        now.minusSeconds(60), now, Duration.ofSeconds(15),
        listOf(
            MetricSeries("RX", listOf(MetricPoint(now, rx.value))),
            MetricSeries("TX", listOf(MetricPoint(now, tx.value))),
        ),
    )
    private val complete = NetworkState(history = history, rx = rx, tx = tx, updatedAt = now)

    @Test
    fun bothDirectionsAreCurrentWithIndependentFreshSourceTimestamps() {
        assertEquals(RefreshStatus.CURRENT, networkStatus(complete, now))
        assertEquals(
            RefreshStatus.CURRENT,
            networkStatus(complete.copy(failed = setOf(GrafanaQueryPart.DISK_AVAILABLE)), now),
        )
    }

    @Test
    fun genuineZeroRatesAndHistoryAreUsableMeasurements() {
        val zeroHistory = history.copy(series = history.series.map { it.copy(points = listOf(MetricPoint(now, 0.0))) })
        val zero = complete.copy(rx = rx.copy(value = 0.0), tx = tx.copy(value = 0.0), history = zeroHistory)
        assertEquals(RefreshStatus.CURRENT, networkStatus(zero, now))
        assertEquals(RefreshStatus.PREVIOUS, networkStatus(zero.copy(error = "Temporary failure"), now))
    }

    @Test
    fun aStaleTxReadingMakesThePanelStaleDespiteFreshRx() {
        assertEquals(RefreshStatus.CURRENT, networkStatus(complete, now.plusSeconds(25).minusNanos(1)))
        assertEquals(RefreshStatus.STALE, networkStatus(complete, now.plusSeconds(25)))
    }

    @Test
    fun aMissingRxReadingLeavesFreshTxAsPartialData() {
        assertEquals(RefreshStatus.PARTIAL, networkStatus(complete.copy(rx = null), now))
        val failedRx = complete.copy(rx = null, failed = setOf(GrafanaQueryPart.NETWORK_RX_LATEST))
        assertEquals(RefreshStatus.PARTIAL, networkStatus(failedRx, now))
    }

    @Test
    fun bothStaleReadingsStayStaleAfterRecentQueryEvaluation() {
        val stale = complete.copy(rx = rx.copy(sampleAt = staleAt), tx = tx.copy(sampleAt = staleAt))
        assertEquals(RefreshStatus.STALE, networkStatus(stale, now))
    }

    @Test
    fun missingFutureAndFailedSourceTimesNeverEstablishFreshness() {
        val missing = complete.copy(rx = rx.copy(sampleAt = null))
        val future = complete.copy(tx = tx.copy(sampleAt = now.plusSeconds(1)))
        assertEquals(RefreshStatus.UNVERIFIED, networkStatus(missing, now))
        assertEquals(RefreshStatus.UNVERIFIED, networkStatus(future, now))
        assertEquals(
            RefreshStatus.PARTIAL,
            networkStatus(missing.copy(failed = setOf(GrafanaQueryPart.NETWORK_RX_SAMPLE_TIME)), now),
        )
    }

    @Test
    fun incompleteHistoryIsPartialAndAnIndependentQueryFailureDoesNotDiscardUsableData() {
        val onlyTxHistory = history.copy(series = history.series.map {
            if (it.label == "RX") it.copy(points = listOf(MetricPoint(now, null))) else it
        })
        assertEquals(RefreshStatus.PARTIAL, networkStatus(complete.copy(history = onlyTxHistory), now))
        assertEquals(RefreshStatus.PARTIAL, networkStatus(complete.copy(history = null), now))
        assertEquals(
            RefreshStatus.PARTIAL,
            networkStatus(complete.copy(failed = setOf(GrafanaQueryPart.NETWORK_TX_HISTORY)), now),
        )
    }

    @Test
    fun failedRefreshKeepsPreviousReadingsAndHistoryWithAnAccessibleRetryStatus() {
        val retained = complete.copy(error = "Temporary failure", loading = true)
        val status = networkStatus(retained, now.plusSeconds(90))
        assertEquals(RefreshStatus.PREVIOUS, status)
        assertEquals("Refreshing Network · Previous data", status.description("Network", retained.loading))
        assertEquals(RefreshStatus.PREVIOUS, networkStatus(retained.copy(rx = null, tx = null), now))
    }

    @Test
    fun failedEmptyResultsAndSuccessfulEmptyResultsAreDistinct() {
        assertEquals(RefreshStatus.ERROR, networkStatus(NetworkState(error = "Temporary failure"), now))
        assertEquals(RefreshStatus.ERROR, networkStatus(
            NetworkState(updatedAt = now, failed = setOf(GrafanaQueryPart.NETWORK_TX_LATEST)), now,
        ))
        assertEquals(RefreshStatus.UNAVAILABLE, networkStatus(NetworkState(updatedAt = now), now))
    }

    @Test
    fun refreshingKeepsTheUnderlyingInitialCurrentOrDegradedStatus() {
        val initial = NetworkState(loading = true)
        assertEquals(RefreshStatus.WAITING, networkStatus(initial, now))
        assertEquals("Refreshing Network", networkStatus(initial, now).description("Network", initial.loading))
        val fresh = complete.copy(loading = true)
        assertEquals(RefreshStatus.CURRENT, networkStatus(fresh, now))
        val stale = fresh.copy(rx = rx.copy(sampleAt = staleAt))
        assertEquals("Refreshing Network · Stale measurements", networkStatus(stale, now).description("Network", true))
        val partial = fresh.copy(tx = null)
        assertEquals("Refreshing Network · Partial data", networkStatus(partial, now).description("Network", true))
    }
}
