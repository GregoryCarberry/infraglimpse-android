package dev.yogamonitor.data

import java.time.Duration
import java.time.Instant
import okhttp3.RequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaPiHoleTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val target = PiHoleTargetSelector("fixture_pihole", "fixture:9100")
    private val query = GrafanaPiHoleQuery(now, target, Duration.ofSeconds(45))

    @Test
    fun buildsOnlyFixedInstantQueriesWithExplicitSelectorAndSourceTimes() {
        val body = JSONObject(requestBody(query.body()).readUtf8())
        val queries = body.getJSONArray("queries")
        assertEquals(8, queries.length())
        assertTrue((0 until queries.length()).all { queries.getJSONObject(it).getBoolean("instant") })
        assertTrue((0 until queries.length()).all { !queries.getJSONObject(it).getBoolean("range") })
        val expressions = (0 until queries.length()).associate {
            queries.getJSONObject(it).getString("refId") to queries.getJSONObject(it).getString("expr")
        }
        assertEquals("pihole_status{job=\"fixture_pihole\",instance=\"fixture:9100\"}", expressions["PH_STATUS"])
        assertEquals("timestamp(pihole_dns_queries_today{job=\"fixture_pihole\",instance=\"fixture:9100\"})",
            expressions["PH_QUERIES_TODAY_TIME"])
        assertTrue(expressions.values.all { it.contains("pihole_") || it.startsWith("up{") || it.startsWith("timestamp(") })
    }

    @Test
    fun parsesFreshValuesIncludingGenuineZeroAndDisabledState() {
        val sample = now.minusSeconds(5)
        val result = parse(response(
            value(PiHoleQueryPart.STATUS, 0.0, sample),
            value(PiHoleQueryPart.QUERIES_TODAY, 0.0, sample),
            value(PiHoleQueryPart.ADS_PERCENTAGE_TODAY, 0.0, sample),
            value(PiHoleQueryPart.EXPORTER_UP, 1.0, sample),
            timestamp(PiHoleQueryPart.STATUS_TIME, sample),
            timestamp(PiHoleQueryPart.QUERIES_TODAY_TIME, sample),
            timestamp(PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME, sample),
            timestamp(PiHoleQueryPart.EXPORTER_UP_TIME, sample),
        )) as GrafanaPiHoleResult.Data
        assertEquals(false, result.snapshot.enabled.value)
        assertEquals(0.0, result.snapshot.queriesToday.value)
        assertEquals(0.0, result.snapshot.adsPercentageToday.value)
        assertEquals(true, result.snapshot.exporterUp.value)
        assertEquals(PiHoleMetricStatus.CURRENT, result.snapshot.queriesToday.status)
    }

    @Test
    fun marksStaleFutureMissingAndMalformedValuesWithoutCallingThemHealthy() {
        val stale = now.minusSeconds(46)
        val staleResult = parse(response(
            value(PiHoleQueryPart.QUERIES_TODAY, 12.0, stale),
            timestamp(PiHoleQueryPart.QUERIES_TODAY_TIME, stale),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.STALE, staleResult.snapshot.queriesToday.status)

        val future = now.plusSeconds(1)
        val futureResult = parse(response(
            value(PiHoleQueryPart.QUERIES_TODAY, 12.0, now),
            timestamp(PiHoleQueryPart.QUERIES_TODAY_TIME, future),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNVERIFIED, futureResult.snapshot.queriesToday.status)

        val missing = parse(response()) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNAVAILABLE, missing.snapshot.queriesToday.status)

        val malformed = parse(response(
            value(PiHoleQueryPart.QUERIES_TODAY, -1.0, now),
            timestamp(PiHoleQueryPart.QUERIES_TODAY_TIME, now),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNVERIFIED, malformed.snapshot.queriesToday.status)

        val malformedTimestamp = parse(response(
            value(PiHoleQueryPart.QUERIES_TODAY, 12.0, now),
            PiHoleQueryPart.QUERIES_TODAY_TIME to frame(
                JSONArray().put(now.toEpochMilli()), JSONArray().put("not-a-timestamp"),
            ),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNVERIFIED, malformedTimestamp.snapshot.queriesToday.status)
    }

    @Test
    fun missingSourcePartnerIsUnverifiedEvenWhenValueExists() {
        val result = parse(response(value(PiHoleQueryPart.QUERIES_TODAY, 12.0, now))) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNVERIFIED, result.snapshot.queriesToday.status)
    }

    @Test
    fun freshnessReevaluatesAsTheClockAdvances() {
        val sample = now.minusSeconds(10)
        val result = parse(response(
            value(PiHoleQueryPart.QUERIES_TODAY, 12.0, sample),
            timestamp(PiHoleQueryPart.QUERIES_TODAY_TIME, sample),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.CURRENT, result.snapshot.queriesToday.status)
        assertEquals(PiHoleMetricStatus.CURRENT, result.snapshot.at(now.plusSeconds(20), Duration.ofSeconds(45)).queriesToday.status)
        assertEquals(PiHoleMetricStatus.STALE, result.snapshot.at(now.plusSeconds(40), Duration.ofSeconds(45)).queriesToday.status)
        assertEquals(sample, result.snapshot.at(now.plusSeconds(40), Duration.ofSeconds(45)).queriesToday.sampleAt)
    }

    @Test
    fun preservesValidPartialResultsAndRejectsAmbiguousSeries() {
        val sample = now.minusSeconds(2)
        val partial = parse(response(
            value(PiHoleQueryPart.ADS_PERCENTAGE_TODAY, 81.5, sample),
            timestamp(PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME, sample),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.CURRENT, partial.snapshot.adsPercentageToday.status)
        assertEquals(PiHoleMetricStatus.UNAVAILABLE, partial.snapshot.enabled.status)

        val duplicate = response(
            value(PiHoleQueryPart.ADS_PERCENTAGE_TODAY, 81.5, sample, count = 2),
            timestamp(PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME, sample),
        )
        val duplicateResult = parse(duplicate) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.UNVERIFIED, duplicateResult.snapshot.adsPercentageToday.status)

        val additionalLabel = parse(response(
            PiHoleQueryPart.ADS_PERCENTAGE_TODAY to frame(
                JSONArray().put(now.toEpochMilli()), JSONArray().put(81.5), extraLabel = true,
            ),
            timestamp(PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME, sample),
        )) as GrafanaPiHoleResult.Data
        assertEquals(PiHoleMetricStatus.CURRENT, additionalLabel.snapshot.adsPercentageToday.status)
    }

    @Test
    fun mapsGrafanaQueryFailureWithoutTurningItIntoHealthyData() {
        val result = parse(JSONObject().put("status", "error").put("error", "fixture").toString())
        assertEquals(GrafanaPiHoleResult.Failure(ConnectionResult.QUERY_ERROR), result)
    }

    @Test
    fun retainsPreviousSnapshotOnlyWhenARefreshFails() {
        val sample = now.minusSeconds(2)
        val first = parse(response(
            value(PiHoleQueryPart.STATUS, 1.0, sample), timestamp(PiHoleQueryPart.STATUS_TIME, sample),
        ))
        val state = PiHoleState().updated(first)
        val failed = state.updated(GrafanaPiHoleResult.Failure(ConnectionResult.NETWORK_ERROR))
        assertNull(failed.current)
        assertTrue(failed.previous != null)
        assertEquals(ConnectionResult.NETWORK_ERROR, failed.error)
    }

    @Test
    fun rejectsUnsafeSelectors() {
        assertThrowsIllegal { GrafanaPiHoleQuery(now, target, Duration.ZERO) }
        assertThrowsIllegal { GrafanaPiHoleQuery(now, target, Duration.ofSeconds(-1)) }
        assertThrowsIllegal { PiHoleTargetSelector("fixture\"", "fixture:9100") }
        assertThrowsIllegal { PiHoleTargetSelector("fixture", "fixture,other") }
    }

    private fun parse(body: String) = parseGrafanaPiHoleResponse(body, query)

    private fun response(vararg entries: Pair<PiHoleQueryPart, JSONObject>): String {
        val results = JSONObject()
        entries.forEach { (part, frame) -> results.put(part.ref, JSONObject().put("frames", JSONArray().put(frame))) }
        return JSONObject().put("results", results).toString()
    }

    private fun value(part: PiHoleQueryPart, value: Double, sample: Instant, count: Int = 1): Pair<PiHoleQueryPart, JSONObject> {
        val times = JSONArray(); val values = JSONArray(); repeat(count) { times.put(now.toEpochMilli()); values.put(value) }
        return part to frame(times, values)
    }

    private fun timestamp(part: PiHoleQueryPart, sample: Instant): Pair<PiHoleQueryPart, JSONObject> =
        part to frame(JSONArray().put(now.toEpochMilli()), JSONArray().put(sample.epochSecond.toDouble()))

    private fun frame(times: JSONArray, values: JSONArray, extraLabel: Boolean = false): JSONObject {
        val labels = JSONObject().put("job", target.job).put("instance", target.instance)
        if (extraLabel) labels.put("exporter", "fixture")
        return JSONObject()
        .put("schema", JSONObject().put("fields", JSONArray()
            .put(JSONObject().put("name", "Time").put("type", "time"))
            .put(JSONObject().put("name", "Value").put("type", "number")
                .put("labels", labels))))
        .put("data", JSONObject().put("values", JSONArray().put(times).put(values)))
    }

    private fun requestBody(body: RequestBody): Buffer = Buffer().also { body.writeTo(it) }

    private fun assertThrowsIllegal(block: () -> Unit) {
        try { block(); throw AssertionError("Expected IllegalArgumentException") }
        catch (_: IllegalArgumentException) { }
    }
}
