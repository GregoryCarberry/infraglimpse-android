package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.ui.formatNetworkRate
import dev.yogamonitor.ui.networkChartCeiling
import dev.yogamonitor.ui.networkSourceStatus
import java.time.Duration
import java.time.Instant
import java.util.Locale
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaNetworkQueryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val end = now.toEpochMilli()
    private val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, now)

    @Test
    fun requestsExactInterfaceExpressionsAtEveryHistoryResolution() {
        val selector = """{job="node_exporter",instance="10.10.10.10:9100",device="enp3s0"}"""
        val rx = "node_network_receive_bytes_total$selector"
        val tx = "node_network_transmit_bytes_total$selector"
        val expected = mapOf(
            "R" to "rate($rx[2m]) * 8 / 1000000", "T" to "rate($rx[2m]) * 8 / 1000000",
            "S" to "rate($tx[2m]) * 8 / 1000000", "U" to "rate($tx[2m]) * 8 / 1000000",
            "V" to "timestamp($rx) and rate($rx[2m])", "W" to "timestamp($tx) and rate($tx[2m])",
        )
        for (range in HistoryRange.entries) {
            val query = GrafanaDashboardQuery(range, now)
            val buffer = Buffer()
            query.body().writeTo(buffer)
            val request = JSONObject(buffer.readUtf8())
            assertEquals(now.minus(range.duration).toEpochMilli().toString(), request.getString("from"))
            assertEquals(end.toString(), request.getString("to"))
            val targets = request.getJSONArray("queries")
            val network = (0 until targets.length()).map(targets::getJSONObject)
                .filter { it.getString("refId") in expected }
            assertEquals(expected.keys, network.map { it.getString("refId") }.toSet())
            for (target in network) {
                val ref = target.getString("refId")
                val historical = ref == "R" || ref == "S"
                assertEquals(expected.getValue(ref), target.getString("expr"))
                assertEquals("afknuv48one9sc", target.getJSONObject("datasource").getString("uid"))
                assertEquals(historical, target.getBoolean("range"))
                assertEquals(!historical, target.getBoolean("instant"))
                assertEquals(if (historical) query.step.toMillis() else 15_000L, target.getLong("intervalMs"))
                assertEquals(if (historical) 512 else 1, target.getInt("maxDataPoints"))
            }
        }
    }

    @Test
    fun keepsDecimalRatesAndShowsLowTrafficWithoutRoundingItToZero() {
        val data = parse("T" to instant(0.069), "U" to instant(0.075)).network
        assertEquals("0.069 Mb/s", formatNetworkRate(data.rx.latest?.value, Locale.US))
        assertEquals("0.075 Mb/s", formatNetworkRate(data.tx.latest?.value, Locale.US))
        assertEquals("0.000003 Mb/s", formatNetworkRate(0.000003, Locale.US))
        assertEquals("<0.000001 Mb/s", formatNetworkRate(0.0000001, Locale.US))
        assertEquals("0 Mb/s", formatNetworkRate(0.0, Locale.US))
        assertEquals("Unavailable", formatNetworkRate(null, Locale.US))
        assertEquals(0.1, networkChartCeiling(0.075), 1e-12)
        assertEquals(5.0, networkChartCeiling(3.0), 1e-12)
        assertTrue(networkChartCeiling(0.0) > 0)
    }

    @Test
    fun distinguishesZeroMissingAndInvalidValues() {
        val data = parse("T" to instant(0), "U" to instant(null)).network
        assertEquals(0.0, data.rx.latest?.value)
        assertNull(data.tx.latest)
        assertNull(parse("T" to instant(-1)).network.rx.latest)
        assertNull(parse("T" to instant("NaN")).network.rx.latest)
        assertNull(parse("T" to instant("1e1000")).network.rx.latest)
        assertNull(parse().network.rx.latest)
    }

    @Test
    fun usesEachSourceTimestampAndFlagsARepeatedOldSample() {
        val result = parse(
            "T" to instant(0.069), "U" to instant(0.075),
            "V" to instant((end - 46_000) / 1000.0), "W" to instant((end - 7_250) / 1000.0),
        ).network
        val rx = requireNotNull(result.rx.latest)
        val tx = requireNotNull(result.tx.latest)
        assertEquals(Duration.ofSeconds(46), rx.sampleAge(now))
        assertTrue(networkSourceStatus(rx, now).isStale)
        assertEquals(Duration.ofMillis(7_250), tx.sampleAge(now))
        assertFalse(networkSourceStatus(tx, now).isStale)
        assertTrue(networkSourceStatus(tx, now.plusSeconds(38)).isStale)
    }

    @Test
    fun ignoresMissingMismatchedOrOutOfWindowSourceTimestamps() {
        for (timestamp in listOf(
            instant(null), instant((end + 1_000) / 1000.0), instant((end - 120_000) / 1000.0),
            frame(listOf(end - 1_000), listOf((end - 5_000) / 1000.0)),
        )) {
            val reading = requireNotNull(parse("T" to instant(0.069), "V" to timestamp).network.rx.latest)
            assertNull(reading.sampleAge(now))
            assertFreshnessUnverified(reading, now)
            assertFreshnessUnverified(reading, now.plusSeconds(45))
        }
        assertNull(parse("T" to instant(1)).network.rx.latest?.sampleAge(now))
    }

    @Test
    fun marksValidRxRateUnverifiedWhenItsSampleTimeIsMissingOrFailed() {
        val rate = "T" to instant(0.069)
        val missing = parse(rate)
        assertFreshnessUnverified(requireNotNull(missing.network.rx.latest), now)
        val failed = parse(rate, "V" to sampleTimeError)
        val reading = requireNotNull(failed.network.rx.latest)
        assertEquals(0.069, reading.value, 0.0)
        assertEquals(setOf(GrafanaQueryPart.NETWORK_RX_SAMPLE_TIME), failed.failed)
        assertFreshnessUnverified(reading, now)
    }

    @Test
    fun marksValidTxRateUnverifiedWhenItsSampleTimeIsMissingOrFailed() {
        val rate = "U" to instant(0.075)
        val missing = parse(rate)
        assertFreshnessUnverified(requireNotNull(missing.network.tx.latest), now)
        val failed = parse(rate, "W" to sampleTimeError)
        val reading = requireNotNull(failed.network.tx.latest)
        assertEquals(0.075, reading.value, 0.0)
        assertEquals(setOf(GrafanaQueryPart.NETWORK_TX_SAMPLE_TIME), failed.failed)
        assertFreshnessUnverified(reading, now)
    }

    @Test
    fun repeatedRefreshesWithoutSourceTimestampsNeverVerifyEitherDirection() {
        for (offset in listOf(0L, 15L, 60L)) {
            val evaluatedAt = now.plusSeconds(offset)
            val times = listOf(evaluatedAt.toEpochMilli())
            val network = parseAt(
                evaluatedAt, "T" to frame(times, listOf(0.069)), "U" to frame(times, listOf(0.075)),
                "W" to sampleTimeError,
            ).network
            for (reading in listOf(requireNotNull(network.rx.latest), requireNotNull(network.tx.latest))) {
                assertEquals(evaluatedAt, reading.evaluatedAt)
                assertFreshnessUnverified(reading, evaluatedAt)
                assertFreshnessUnverified(reading, evaluatedAt.plusSeconds(60))
            }
        }
    }

    @Test
    fun displaysZeroTrafficWithValidAgeAndUsesTheSourceStalenessBoundary() {
        val network = parse(
            "T" to instant(0), "U" to instant(0),
            "V" to instant((end - 44_000) / 1_000.0), "W" to instant((end - 45_000) / 1_000.0),
        ).network
        val rx = requireNotNull(network.rx.latest)
        val tx = requireNotNull(network.tx.latest)
        assertEquals("0 Mb/s", formatNetworkRate(rx.value, Locale.US))
        assertEquals("0 Mb/s", formatNetworkRate(tx.value, Locale.US))
        assertEquals("Prometheus sample age · 44 s", networkSourceStatus(rx, now).label)
        assertFalse(networkSourceStatus(rx, now).isStale)
        assertTrue(networkSourceStatus(rx, now.plusSeconds(1)).isStale)
        assertEquals("Prometheus sample age · 45 s", networkSourceStatus(tx, now).label)
        assertTrue(networkSourceStatus(tx, now).isStale)
    }

    @Test
    fun rejectsWrongOrMissingInterfaceLabelsAndMalformedFramesIndependently() {
        for (invalid in listOf(
            frame(listOf(end), listOf(2), labels().put("device", "docker0")),
            frame(listOf(end), listOf(2), labels().put("instance", "192.0.2.1:9100")),
            frame(listOf(end), listOf(2), labels().put("job", "other_job")),
            frame(listOf(end), listOf(2), labels = null),
            """{"frames":[{}]}""",
        )) {
            val result = parse("T" to invalid, "U" to instant(0.075))
            assertEquals(setOf(GrafanaQueryPart.NETWORK_RX_LATEST), result.failed)
            assertNull(result.network.rx.latest)
            assertEquals(0.075, result.network.tx.latest?.value)
        }
    }

    @Test
    fun keepsBothHistoriesIndependentAndRetainsGaps() {
        val data = parse(
            "R" to frame(listOf(end, end - 30_000, end - 15_000), listOf(0, 0.069, null)),
            "S" to frame(listOf(end - 45_000, end), listOf(0.065, 0.075)),
        ).network
        assertEquals(listOf(0.069, null, 0.0), data.rx.points.map { it.value })
        assertEquals(listOf(end - 45_000, end), data.tx.points.map { it.time.toEpochMilli() })
        assertEquals(listOf(0.065, 0.075), data.tx.points.map { it.value })
    }

    @Test
    fun isolatesEitherDirectionAndKeepsOtherLivePanelsOnPartialFailures() {
        val error = """{"status":400,"error":"fixture error"}"""
        val baseline = arrayOf(
            "B" to frame(listOf(end), listOf(45), labels = null),
            "G" to frame(listOf(end), listOf(59), labels = null),
            "N" to frame(listOf(end), listOf(100), JSONObject(ROOT_FILESYSTEM_LABELS)),
        )
        val rxFails = parse(*baseline, "R" to error, "T" to error, "U" to instant(0.075))
        assertEquals(45.0, rxFails.cpu.latest?.value)
        assertEquals(59.0, rxFails.ram.utilisation?.value)
        assertEquals(100.0, rxFails.disk.total?.value)
        assertEquals(0.075, rxFails.network.tx.latest?.value)
        assertNull(rxFails.network.rx.latest)
        assertEquals(setOf(GrafanaQueryPart.NETWORK_RX_HISTORY, GrafanaQueryPart.NETWORK_RX_LATEST), rxFails.failed)
        val txFails = parse(*baseline, "T" to instant(0.069), "S" to error, "U" to error)
        assertEquals(0.069, txFails.network.rx.latest?.value)
        assertNull(txFails.network.tx.latest)
        assertEquals(setOf(GrafanaQueryPart.NETWORK_TX_HISTORY, GrafanaQueryPart.NETWORK_TX_LATEST), txFails.failed)
    }

    private fun assertFreshnessUnverified(reading: MetricReading, at: Instant) {
        val source = networkSourceStatus(reading, at)
        assertEquals("Source freshness unverified", source.label)
        assertFalse(source.isStale)
    }

    private fun parse(vararg entries: Pair<String, String>): GrafanaDashboardResult.Data = parseAt(now, *entries)

    private fun parseAt(evaluatedAt: Instant, vararg entries: Pair<String, String>): GrafanaDashboardResult.Data {
        val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, evaluatedAt)
        val results = entries.joinToString(",") { (ref, result) -> "\"$ref\":$result" }
        return parseDashboardResponse("""{"results":{$results}}""", query) as GrafanaDashboardResult.Data
    }

    private val sampleTimeError = """{"status":400,"error":"fixture sample-time failure"}"""

    private fun instant(value: Any?): String = frame(listOf(end), listOf(value))

    private fun frame(times: List<Long>, values: List<Any?>, labels: JSONObject? = labels()): String {
        val labelField = labels?.let { ""","labels":$it""" }.orEmpty()
        val encodedValues = values.joinToString(",") { if (it == "NaN") "\"NaN\"" else it.toString() }
        return """{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"$labelField}]},
            "data":{"values":[$times,[$encodedValues]]}}]}"""
    }

    private fun labels(): JSONObject = JSONObject(
        """{"job":"node_exporter","instance":"10.10.10.10:9100","device":"enp3s0"}""",
    )
}
