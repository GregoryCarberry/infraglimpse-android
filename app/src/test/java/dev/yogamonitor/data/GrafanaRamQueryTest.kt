package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import java.time.Duration
import java.time.Instant
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaRamQueryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, now)
    private val end = now.toEpochMilli()

    @Test
    fun buildsVerifiedRamExpressionAndRangeAtEveryResolution() {
        val selector = """{job="node_exporter",instance="10.10.10.10:9100"}"""
        val available = "node_memory_MemAvailable_bytes$selector"
        val total = "node_memory_MemTotal_bytes$selector"
        val utilisation = "100 * (1 - $available / $total)"
        val expressions = mapOf(
            "F" to utilisation, "G" to utilisation, "H" to total, "I" to available,
            "J" to "timestamp($available) == timestamp($total)",
        )
        for (range in HistoryRange.entries) {
            val query = GrafanaDashboardQuery(range, now)
            val buffer = Buffer()
            query.body().writeTo(buffer)
            val targets = JSONObject(buffer.readUtf8()).getJSONArray("queries")
            for (index in 5..9) {
                val target = targets.getJSONObject(index)
                val ref = target.getString("refId")
                val history = ref == "F"
                assertEquals(expressions.getValue(ref), target.getString("expr"))
                assertEquals("afknuv48one9sc", target.getJSONObject("datasource").getString("uid"))
                assertEquals(history, target.getBoolean("range"))
                assertEquals(!history, target.getBoolean("instant"))
                assertEquals(if (history) query.step.toMillis() else 15_000L, target.getLong("intervalMs"))
            }
        }
    }

    @Test
    fun parsesHistoryAndCurrentReadingsAndConvertsBytesToGiB() {
        val result = parse(
            "F" to frame("[${end - 30_000},${end - 15_000},$end]", "[57,null,59.7]"),
            "G" to instant("59.7"),
            "H" to instant("4000000000"),
            "I" to instant("1610612736"),
            "J" to instant(((end - 7_250) / 1_000.0).toString()),
        ).ram
        assertEquals(listOf(57.0, null, 59.7), result.points.map { it.value })
        val reading = requireNotNull(result.utilisation)
        assertEquals(59.7, reading.value, 0.0)
        assertEquals(3.725290298, requireNotNull(result.totalGiB), 1e-9)
        assertEquals(1.5, requireNotNull(result.availableGiB), 0.0)
        assertEquals(2.225290298, requireNotNull(result.effectiveUsedGiB), 1e-9)
        assertEquals(Duration.ofMillis(7_250), reading.sampleAge(now))
        assertFalse(result.isStale(now))
        assertTrue(result.isStale(now.plusSeconds(38)))
    }

    @Test
    fun leavesMissingReadingsUnavailableAndRetainsARealZero() {
        val partial = parse("G" to instant("null"), "H" to instant("4000000000")).ram
        assertNull(partial.utilisation)
        assertNull(partial.availableGiB)
        assertNull(partial.effectiveUsedGiB)
        val zero = parse("G" to instant("100"), "H" to instant("1073741824"), "I" to instant("0")).ram
        assertEquals(0.0, requireNotNull(zero.availableGiB), 0.0)
        assertEquals(1.0, requireNotNull(zero.effectiveUsedGiB), 0.0)
    }

    @Test
    fun rejectsInvalidOrMismatchedCapacityInputs() {
        val mismatched = parse("H" to instant("1073741824"), "I" to frame("[${end - 15_000}]", "[1]")).ram
        assertNull(mismatched.effectiveUsedGiB)
        val tooMuch = parse("H" to instant("1073741824"), "I" to instant("2147483648")).ram
        assertNull(tooMuch.effectiveUsedGiB)
        val invalid = parse("H" to instant("0"), "I" to instant("-1")).ram
        assertNull(invalid.totalGiB)
        assertNull(invalid.availableGiB)
    }

    @Test
    fun neverTreatsAnUnmatchedTimestampAsScrapeAge() {
        val ram = parse("G" to instant("59"), "J" to frame("[${end - 15_000}]", "[${(end - 30_000) / 1000}]")).ram
        val reading = requireNotNull(ram.utilisation)
        assertNull(reading.sampleAge(now))
        assertTrue(ram.isStale(now.plusSeconds(45)))
    }

    @Test
    fun isolatesRamApiAndFrameErrorsFromSuccessfulCpuData() {
        val result = parse(
            "B" to instant("25"), "G" to """{"status":400,"error":"fixture"}""", "H" to """{"frames":[{}]}""",
        )
        assertEquals(setOf(GrafanaQueryPart.RAM_LATEST, GrafanaQueryPart.RAM_TOTAL), result.failed)
        assertTrue(result.allReturnedFailed(MetricGroup.RAM))
        assertFalse(result.allReturnedFailed(MetricGroup.CPU))
        assertEquals(25.0, result.cpu.latest?.value)
        assertNull(result.ram.utilisation)
        assertEquals(
            GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR),
            parseDashboardResponse("""{"results":{"G":{"status":400,"error":"fixture"}}}""", query),
        )
    }

    private fun parse(vararg results: Pair<String, String>): GrafanaDashboardResult.Data {
        val body = results.joinToString(",") { (ref, value) -> "\"$ref\":$value" }
        return parseDashboardResponse("""{"results":{$body}}""", query) as GrafanaDashboardResult.Data
    }

    private fun instant(value: String): String = frame("[$end]", "[$value]")

    private fun frame(times: String, values: String): String = """
        {"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"}]},
         "data":{"values":[$times,$values]}}]}
    """.trimIndent()
}
