package dev.yogamonitor.ui

import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.metrics.MetricSeries
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun summaryAnnouncesBothRoundedMegabitRatesAndTheAveragingWindow() {
        val summary = networkSummary(complete.copy(rx = rx.copy(value = 0.1234567)), now)
        val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 6 }
        assertEquals("${format.format(0.123457)} Mb/s", summary.rx)
        assertEquals("${format.format(0.075)} Mb/s", summary.tx)
        assertEquals(RefreshStatus.CURRENT, summary.status)
        assertEquals(
            "Network. 2-minute average. Incoming (RX) ${summary.rx}. Outgoing (TX) ${summary.tx}. " +
                "Network · Current measurements",
            summary.contentDescription,
        )
    }

    @Test
    fun summaryIdentifiesEitherOrBothStaleDirectionsEvenDuringRefresh() {
        val staleRx = rx.copy(sampleAt = staleAt)
        val staleTx = tx.copy(sampleAt = staleAt)
        for ((state, warnings) in listOf(
            complete.copy(rx = staleRx) to setOf("RX"),
            complete.copy(tx = staleTx) to setOf("TX"),
            complete.copy(rx = staleRx, tx = staleTx) to setOf("RX", "TX"),
        )) {
            val summary = networkSummary(state.copy(loading = true), now)
            val description = summary.contentDescription
            assertEquals(RefreshStatus.STALE, summary.status)
            assertEquals(warnings, setOf("RX", "TX").filter { "$it reading is stale" in description }.toSet())
            assertTrue(description.endsWith("Refreshing Network · Stale measurements"))
        }
    }

    @Test
    fun summaryKeepsZeroAndUnavailableDirectionsDistinct() {
        val zero = complete.copy(rx = rx.copy(value = 0.0), tx = tx.copy(value = 0.0))
        val formattedZero = networkSummary(zero, now)
        assertEquals("0 Mb/s", formattedZero.rx)
        assertEquals("0 Mb/s", formattedZero.tx)
        assertEquals(RefreshStatus.CURRENT, formattedZero.status)

        val missingRx = networkSummary(zero.copy(rx = null), now)
        assertEquals("Unavailable", missingRx.rx)
        assertEquals("0 Mb/s", missingRx.tx)
        assertEquals(RefreshStatus.PARTIAL, missingRx.status)

        val missingTx = networkSummary(zero.copy(tx = null), now)
        assertEquals("0 Mb/s", missingTx.rx)
        assertEquals("Unavailable", missingTx.tx)
        assertEquals(RefreshStatus.PARTIAL, missingTx.status)
        assertEquals(RefreshStatus.UNAVAILABLE, networkSummary(NetworkState(updatedAt = now), now).status)
    }

    @Test
    fun summaryAnnouncesUnverifiedSourcesAndRetainsReadingsOnFailedRefresh() {
        val unverified = networkSummary(complete.copy(tx = tx.copy(sampleAt = null)), now)
        assertEquals(RefreshStatus.UNVERIFIED, unverified.status)
        assertNull(unverified.rxWarning)
        assertTrue("TX source freshness unverified" in unverified.contentDescription)

        val retained = networkSummary(complete.copy(error = "Temporary failure", loading = true), now.plusSeconds(90))
        assertEquals(RefreshStatus.PREVIOUS, retained.status)
        assertEquals(unverified.rx, retained.rx)
        assertEquals(unverified.tx, retained.tx)
        assertTrue("RX reading is stale" in retained.contentDescription)
        assertTrue("TX reading is stale" in retained.contentDescription)
        assertTrue(retained.contentDescription.endsWith("Refreshing Network · Previous data"))
    }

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
