package dev.yogamonitor.ui

import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.data.RamData
import dev.yogamonitor.metrics.MetricPoint
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RamStatusTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val latest = MetricReading(50.0, now, now.minusSeconds(10))
    private val data = RamData(
        utilisation = latest,
        total = latest.copy(value = 4_000_000_000.0),
        available = latest.copy(value = 2_000_000_000.0),
    )
    private val history = MetricHistory(
        now.minusSeconds(60), now, Duration.ofSeconds(15), null, listOf(MetricPoint(now, 50.0)),
    )
    private val complete = RamState(history = history, data = data, updatedAt = now)

    @Test
    fun summaryFormatsUtilisationAndAvailableGiBAndKeepsZero() {
        val summary = ramSummary(complete, now)
        val numberFormat = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
        assertEquals("50%", summary.utilisation)
        assertEquals("${numberFormat.format(2_000_000_000.0 / 1_073_741_824.0)} GiB", summary.available)
        assertEquals(
            "RAM. Latest utilisation 50%. Available memory ${summary.available}. RAM · Current measurements",
            summary.contentDescription,
        )
        val zero = ramSummary(complete.copy(data = data.copy(available = latest.copy(value = 0.0))), now)
        assertEquals("0 GiB", zero.available)
        assertEquals(RefreshStatus.CURRENT, zero.status)
    }

    @Test
    fun summaryUsesExistingFreshnessAndAnnouncesDegradedDataDuringRefresh() {
        val stale = complete.copy(data = data.copy(available = latest.copy(sampleAt = now.minusSeconds(45))))
        val unverified = complete.copy(data = data.copy(utilisation = latest.copy(sampleAt = null)))
        val retained = complete.copy(error = "Test refresh error")
        for ((state, status) in listOf(
            stale to RefreshStatus.STALE,
            unverified to RefreshStatus.UNVERIFIED,
            retained to RefreshStatus.PREVIOUS,
        )) {
            val summary = ramSummary(state.copy(loading = true), now)
            assertEquals(status, summary.status)
            assertEquals(
                "RAM. Latest utilisation ${summary.utilisation}. Available memory ${summary.available}. " +
                    "Refreshing RAM · ${status.label}",
                summary.contentDescription,
            )
        }
    }

    @Test
    fun summaryKeepsMissingMeasurementsDistinctFromZero() {
        val initial = ramSummary(RamState(), now)
        assertEquals(RefreshStatus.WAITING, initial.status)
        assertEquals("Unavailable", initial.utilisation)
        assertNull(initial.available)
        assertEquals(RefreshStatus.UNAVAILABLE, ramSummary(RamState(updatedAt = now), now).status)
        val partial = ramSummary(complete.copy(data = data.copy(available = null)), now)
        assertEquals(RefreshStatus.PARTIAL, partial.status)
        assertNull(partial.available)
        assertEquals(
            "RAM. Latest utilisation 50%. Available memory unavailable. RAM · Partial data",
            partial.contentDescription,
        )
    }

    @Test
    fun completeFreshMeasurementsAreCurrentEvenWhenAnotherPanelFails() {
        assertEquals(RefreshStatus.CURRENT, ramStatus(complete, now))
        assertEquals(
            RefreshStatus.CURRENT,
            ramStatus(complete.copy(failed = setOf(GrafanaQueryPart.CPU_LATEST)), now),
        )
    }

    @Test
    fun anyKnownSourceAgeAtTheThresholdMakesRamStaleDespiteRecentEvaluation() {
        assertEquals(RefreshStatus.CURRENT, ramStatus(complete, now.plusSeconds(35).minusNanos(1)))
        val stale = latest.copy(sampleAt = now.minusSeconds(45))
        assertEquals("Stale reading", sourceFreshness(listOf(latest, stale), now)?.warning)
        assertEquals(SourceFreshness.FRESH, sourceFreshness(listOf(latest), now))
        listOf(
            data.copy(utilisation = stale),
            data.copy(total = data.total?.copy(sampleAt = stale.sampleAt)),
            data.copy(available = data.available?.copy(sampleAt = stale.sampleAt)),
        ).forEach { assertEquals(RefreshStatus.STALE, ramStatus(complete.copy(data = it), now)) }
    }

    @Test
    fun missingOrFutureSourceTimestampCannotEstablishFreshness() {
        listOf(null, now.plusSeconds(1)).forEach { sampleAt ->
            val unverified = complete.copy(data = data.copy(utilisation = latest.copy(sampleAt = sampleAt)))
            assertEquals(RefreshStatus.UNVERIFIED, ramStatus(unverified, now))
        }
    }

    @Test
    fun ramWithoutSourceTimesStaysUnverifiedAsItsEvaluationAgesAndDuringRefresh() {
        val unknown = data.copy(
            utilisation = latest.copy(sampleAt = null),
            total = data.total?.copy(sampleAt = null),
            available = data.available?.copy(sampleAt = null),
        )
        val ram = complete.copy(data = unknown, loading = true)
        val readings = listOfNotNull(unknown.utilisation, unknown.total, unknown.available)
        listOf(now.plusSeconds(44), now.plusSeconds(45), now.plusSeconds(90)).forEach { later ->
            assertEquals(SourceFreshness.UNVERIFIED, sourceFreshness(readings, later))
            val status = ramStatus(ram, later)
            assertEquals(RefreshStatus.UNVERIFIED, status)
            assertEquals("Refreshing RAM · Source freshness unverified", status.description("RAM", ram.loading))
        }
        assertEquals(RefreshStatus.PREVIOUS, ramStatus(ram.copy(error = "Fixture refresh failure"), now.plusSeconds(90)))
    }

    @Test
    fun missingReadingsIncompatibleCapacityEmptyHistoryAndFailedQueriesArePartial() {
        listOf(
            complete.copy(data = data.copy(utilisation = null)),
            complete.copy(data = data.copy(total = null)),
            complete.copy(data = data.copy(available = data.available?.copy(evaluatedAt = now.minusSeconds(15)))),
            complete.copy(history = history.copy(points = listOf(MetricPoint(now, null)))),
            complete.copy(failed = setOf(GrafanaQueryPart.RAM_HISTORY)),
            complete.copy(failed = setOf(GrafanaQueryPart.RAM_SAMPLE_TIME)),
            RamState(history = history, updatedAt = now),
        ).forEach { assertEquals(RefreshStatus.PARTIAL, ramStatus(it, now)) }
    }

    @Test
    fun failedRefreshKeepsPreviousDataIncludingHistoryOnlyAndAnnouncesItDuringRetry() {
        val failure = "Test connection error"
        val retained = complete.copy(error = failure, loading = true)
        val status = ramStatus(retained, now)
        assertEquals(RefreshStatus.PREVIOUS, status)
        assertEquals("Refreshing RAM · Previous data", status.description("RAM", retained.loading))
        assertEquals(RefreshStatus.PREVIOUS, ramStatus(retained, now.plusSeconds(90)))
        assertEquals(RefreshStatus.PREVIOUS, ramStatus(RamState(history = history, error = failure), now))
    }

    @Test
    fun initialSuccessfulEmptyAndFailedEmptyStatesAreDistinct() {
        assertEquals(RefreshStatus.WAITING, ramStatus(RamState(loading = true), now))
        assertEquals(RefreshStatus.UNAVAILABLE, ramStatus(RamState(updatedAt = now), now))
        assertEquals(RefreshStatus.ERROR, ramStatus(RamState(error = "Test connection error"), now))
        assertEquals(
            RefreshStatus.ERROR,
            ramStatus(RamState(updatedAt = now, failed = setOf(GrafanaQueryPart.RAM_LATEST)), now),
        )
    }
}
