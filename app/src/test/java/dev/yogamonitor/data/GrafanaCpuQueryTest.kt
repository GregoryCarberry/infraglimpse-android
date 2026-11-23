package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.ui.CpuState
import dev.yogamonitor.ui.MetricHistory
import dev.yogamonitor.ui.RefreshStatus
import dev.yogamonitor.ui.cpuStatus
import java.time.Duration
import java.time.Instant
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaCpuQueryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, now)
    private val end = now.toEpochMilli()

    @Test
    fun parsesByFieldTypeAndKeepsSamplesInTheRequestedWindow() {
        val body = responseFrame(
            times = "[$end, ${end - 15_000}, ${end + 1}]",
            values = "[37.5, 0, 90]",
        )
        val result = parseDashboardResponse(body, query)
        assertEquals(
            CpuData(listOf(MetricPoint(now.minusSeconds(15), 0.0), MetricPoint(now, 37.5))),
            (result as GrafanaDashboardResult.Data).cpu,
        )
    }

    @Test
    fun emptyResultVariantsAreNoData() {
        listOf(
            """{"results":{}}""",
            """{"results":{"A":{"status":200}}}""",
            """{"results":{"A":{"frames":[]}}}""",
            responseFrame("[]", "[]"),
        ).forEach { body -> assertEquals(CpuData(), (parseDashboardResponse(body, query) as GrafanaDashboardResult.Data).cpu) }
    }

    @Test
    fun preservesNullNonNumericAndMissingMeasurementsAsGaps() {
        val result = parseDashboardResponse(
            responseFrame(
                times = "[${end - 60_000}, ${end - 45_000}, ${end - 30_000}, ${end - 15_000}, $end, null]",
                values = """[25, null, "NaN", 150]""",
            ),
            query,
        ) as GrafanaDashboardResult.Data
        assertEquals(listOf(25.0, null, null, null, null), result.cpu.points.map { it.value })
        assertEquals(now, result.cpu.points.last().time)
    }

    @Test
    fun doesNotTreatQueryErrorsOrMalformedResponsesAsSamples() {
        assertEquals(
            GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR),
            parseDashboardResponse("""{"error":"bad query"}""", query),
        )
        assertEquals(GrafanaDashboardResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE), parseDashboardResponse("<html/>", query))
        assertEquals(
            GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR),
            parseDashboardResponse("""{"results":{"B":{"status":400},"C":{"status":400}}}""", query),
        )
        listOf(
            """{"status":500,"error":"upstream","frames":[]}""",
            """{"status":400}""",
            """{"status":200,"error":"upstream"}""",
            """{"frames":[{}]}""",
        ).forEach { error ->
            val result = parseDashboardResponse("""{"results":{"B":$error,"C":${frame("[$end]", "[14]")}}}""", query)
            result as GrafanaDashboardResult.Data
            assertEquals(CpuData(average = MetricReading(14.0, now)), result.cpu)
            assertEquals(setOf(GrafanaQueryPart.CPU_LATEST), result.failed)
        }
    }

    @Test
    fun usesBoundedRangeQueryAtEachResolution() {
        val steps = listOf(15L, 15L, 60L, 300L)
        HistoryRange.entries.zip(steps).forEach { (range, seconds) ->
            val buffer = Buffer()
            GrafanaDashboardQuery(range, now).body().writeTo(buffer)
            val request = JSONObject(buffer.readUtf8())
            val targets = request.getJSONArray("queries")
            assertEquals(23, targets.length())
            val target = targets.getJSONObject(0)
            assertEquals(now.minus(range.duration).toEpochMilli().toString(), request.getString("from"))
            assertEquals(end.toString(), request.getString("to"))
            assertEquals(seconds * 1_000, target.getLong("intervalMs"))
            assertEquals("${seconds}s", target.getString("interval"))
            assertTrue(range.duration.seconds / seconds + 1 <= target.getInt("maxDataPoints"))
            assertTrue(target.getBoolean("range"))
            assertFalse(target.getBoolean("instant"))
            val latest = targets.getJSONObject(1)
            val average = targets.getJSONObject(2)
            val timestamp = targets.getJSONObject(3)
            val averageTimestamp = targets.getJSONObject(4)
            val idle = """node_cpu_seconds_total{job="node_exporter",instance="10.10.10.10:9100",mode="idle"}"""
            val latestExpr = "100 * (1 - avg(irate($idle[1m])))"
            assertEquals(latestExpr, latest.getString("expr"))
            assertEquals("100 * (1 - avg(rate($idle[5m])))", average.getString("expr"))
            assertEquals(
                "min(timestamp($idle) and irate($idle[1m])) and " +
                    "(count(timestamp($idle) and irate($idle[1m])) == count(irate($idle[1m])))",
                timestamp.getString("expr"),
            )
            assertEquals(
                "min(timestamp($idle) and rate($idle[5m])) and " +
                    "(count(timestamp($idle) and rate($idle[5m])) == count(rate($idle[5m])))",
                averageTimestamp.getString("expr"),
            )
            val expectedHistory = if (seconds == 15L) latestExpr else "max_over_time(($latestExpr)[${seconds}s:15s])"
            assertEquals(expectedHistory, target.getString("expr"))
            listOf(latest, average, timestamp, averageTimestamp).forEach {
                assertTrue(it.getBoolean("instant"))
                assertFalse(it.getBoolean("range"))
            }
        }
    }

    @Test
    fun keepsLatestAndAverageSeparateAndUsesUnderlyingScrapeTimestamp() {
        val result = instantResponse(latest = "54", average = "9.2", sample = (end - 7_250) / 1_000.0)
        val latest = requireNotNull(result.latest)
        assertEquals(54.0, latest.value, 0.0)
        assertEquals(9.2, requireNotNull(result.average).value, 0.0)
        assertEquals(Duration.ofMillis(7_250), latest.sampleAge(now))
        assertFalse(latest.isStale(now.plusSeconds(37)))
        assertTrue(latest.isStale(now.plusSeconds(38)))
    }

    @Test
    fun staleUnderlyingSampleIsFlaggedEvenWithAFreshEvaluation() {
        val result = instantResponse(latest = "33", average = "10", sample = (end - 46_000) / 1_000.0)
        val latest = requireNotNull(result.latest)
        assertEquals(now, latest.evaluatedAt)
        assertEquals(Duration.ofSeconds(46), latest.sampleAge(now))
        assertTrue(latest.isStale(now))
        val average = requireNotNull(result.average)
        assertEquals(Duration.ofSeconds(46), average.sampleAge(now))
        assertTrue(average.isStale(now))
    }

    @Test
    fun freshLatestAndStaleAverageKeepTheirValuesAndShowStaleStatus() {
        val state = cpuStateWithTimestamps(
            frame("[$end]", "[${end / 1_000.0}]"),
            frame("[$end]", "[${(end - 60_000) / 1_000.0}]"),
        )
        val latest = requireNotNull(state.latest)
        val average = requireNotNull(state.average)
        assertEquals(54.0, latest.value, 0.0)
        assertEquals(9.2, average.value, 0.0)
        assertEquals(Duration.ZERO, latest.sampleAge(now))
        assertEquals(Duration.ofSeconds(60), average.sampleAge(now))
        assertEquals(RefreshStatus.STALE, cpuStatus(state, now))
    }

    @Test
    fun absentGuardedTimestampKeepsBothReadingsAndLeavesFreshnessUnverified() {
        val fresh = frame("[$end]", "[${end / 1_000.0}]")
        for (empty in listOf(null, """{"status":200,"frames":[]}""", frame("[]", "[]"))) {
            val missingLatest = cpuStateWithTimestamps(empty, fresh)
            val missingAverage = cpuStateWithTimestamps(fresh, empty)
            assertNull(requireNotNull(missingLatest.latest).sampleAt)
            assertNull(requireNotNull(missingAverage.average).sampleAt)
            for (state in listOf(missingLatest, missingAverage)) {
                assertEquals(54.0, requireNotNull(state.latest).value, 0.0)
                assertEquals(9.2, requireNotNull(state.average).value, 0.0)
                assertEquals(RefreshStatus.UNVERIFIED, cpuStatus(state, now))
            }
        }
    }

    @Test
    fun missingLatestIsNotFilledFromAverageOrHistory() {
        val result = instantResponse(latest = "null", average = "9.2", sample = null)
        assertEquals(65.0, result.points.single().value)
        assertNull(result.latest)
        assertEquals(9.2, requireNotNull(result.average).value, 0.0)
    }

    @Test
    fun ageIsUnknownForMissingFutureOutOfWindowOrUnmatchedTimestamps() {
        listOf(null, (end + 1_000) / 1_000.0, (end - 60_000) / 1_000.0).forEach { timestamp ->
            val reading = requireNotNull(instantResponse(latest = "0", average = "null", sample = timestamp).latest)
            assertEquals(0.0, reading.value, 0.0)
            assertNull(reading.sampleAge(now))
            assertTrue(reading.isStale(now.plusSeconds(45)))
        }
        val unmatched = instantResponse("12", "null", (end - 7_000) / 1_000.0, end - 1_000)
        assertNull(requireNotNull(unmatched.latest).sampleAge(now))
    }

    @Test
    fun peakHistoryDropsBucketsThatStartOutsideTheRequestedRange() {
        val longQuery = GrafanaDashboardQuery(HistoryRange.SIX_HOURS, now)
        val start = longQuery.from.toEpochMilli()
        val result = parseDashboardResponse(
            responseFrame("[$start, ${start + 60_000}, ${start + 120_000}]", "[99, 54, null]"),
            longQuery,
        ) as GrafanaDashboardResult.Data
        assertEquals(listOf(54.0, null), result.cpu.points.map { it.value })
    }

    private fun cpuStateWithTimestamps(latestTimestamp: String?, averageTimestamp: String?): CpuState {
        val results = JSONObject().apply {
            put("A", JSONObject(frame("[$end]", "[65]")))
            put("B", JSONObject(frame("[$end]", "[54]")))
            put("C", JSONObject(frame("[$end]", "[9.2]")))
            latestTimestamp?.let { put("D", JSONObject(it)) }
            averageTimestamp?.let { put("E", JSONObject(it)) }
        }
        val result = parseDashboardResponse(JSONObject().put("results", results).toString(), query)
            as GrafanaDashboardResult.Data
        return CpuState(
            history = MetricHistory(query.from, query.to, query.step, query.peakBucket, result.cpu.points),
            latest = result.cpu.latest,
            average = result.cpu.average,
            updatedAt = now,
            failed = result.failed,
        )
    }

    private fun instantResponse(
        latest: String,
        average: String,
        sample: Double?,
        sampleEvaluation: Long = end,
    ): CpuData = (parseDashboardResponse(
        """{"results":{
            "A":${frame("[$end]", "[65]")},
            "B":${frame("[$end]", "[$latest]")},
            "C":${frame("[$end]", "[$average]")},
            "D":${frame("[$sampleEvaluation]", "[$sample]")},
            "E":${frame("[$sampleEvaluation]", "[$sample]")}
        }}""",
        query,
    ) as GrafanaDashboardResult.Data).cpu

    private fun responseFrame(times: String, values: String): String =
        """{"results":{"A":${frame(times, values)}}}"""

    private fun frame(times: String, values: String): String = """
        {"status":200,"frames":[{
            "schema":{"fields":[{"name":"Value","type":"number"},{"name":"Time","type":"time"}]},
            "data":{"values":[$values,$times]}
        }]}
    """.trimIndent()
}
