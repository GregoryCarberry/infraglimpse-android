package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.MetricPoint
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class GrafanaCpuQuery(range: HistoryRange, val to: Instant) {
    val from: Instant = to.minus(range.duration)
    val step: Duration = Duration.ofSeconds(
        when (range) {
            HistoryRange.FIFTEEN_MINUTES, HistoryRange.ONE_HOUR -> 15
            HistoryRange.SIX_HOURS -> 60
            HistoryRange.ONE_DAY -> 300
        },
    )
    val peakBucket: Duration? = step.takeIf { it > SCRAPE_INTERVAL }

    fun body() = JSONObject()
        .put("from", from.toEpochMilli().toString())
        .put("to", to.toEpochMilli().toString())
        .put("queries", JSONArray()
            .put(target(CpuQueryPart.HISTORY, historyExpression(), true, step))
            .put(target(CpuQueryPart.LATEST, LATEST, false, SCRAPE_INTERVAL))
            .put(target(CpuQueryPart.AVERAGE, AVERAGE, false, SCRAPE_INTERVAL))
            .put(target(CpuQueryPart.SAMPLE_TIME, SAMPLE_TIME, false, SCRAPE_INTERVAL))
            .put(target(CpuQueryPart.AVERAGE_SAMPLE_TIME, AVERAGE_SAMPLE_TIME, false, SCRAPE_INTERVAL)),
        )
        .toString()
        .toRequestBody("application/json".toMediaType())

    private fun historyExpression(): String = peakBucket?.let {
        "max_over_time(($LATEST)[${it.seconds}s:15s])"
    } ?: LATEST

    private fun target(part: CpuQueryPart, expression: String, range: Boolean, interval: Duration) =
        JSONObject()
            .put("refId", part.ref)
            .put("datasource", JSONObject().put("type", "prometheus").put("uid", "afknuv48one9sc"))
            .put("expr", expression)
            .put("range", range)
            .put("instant", !range)
            .put("format", "time_series")
            .put("interval", "${interval.seconds}s")
            .put("intervalMs", interval.toMillis())
            .put("maxDataPoints", if (range) CPU_MAX_POINTS else 1)
}

internal enum class CpuQueryPart(val ref: String) {
    HISTORY("A"), LATEST("B"), AVERAGE("C"), SAMPLE_TIME("D"), AVERAGE_SAMPLE_TIME("E"),
}

internal data class CpuReading(val value: Double, val evaluatedAt: Instant, val sampleAt: Instant? = null) {
    fun sampleAge(now: Instant): Duration? =
        sampleAt?.let { Duration.between(it, now) }?.takeUnless { it.isNegative }

    fun isStale(now: Instant): Boolean =
        Duration.between(sampleAt ?: evaluatedAt, now) >= SCRAPE_INTERVAL.multipliedBy(3)
}

internal sealed interface CpuQueryResult {
    data class Data(
        val points: List<MetricPoint> = emptyList(),
        val latest: CpuReading? = null,
        val average: CpuReading? = null,
        val failed: Set<CpuQueryPart> = emptySet(),
    ) : CpuQueryResult
    data class Failure(val reason: ConnectionResult) : CpuQueryResult
}

internal fun parseCpuResponse(body: String, query: GrafanaCpuQuery): CpuQueryResult = try {
    val root = JSONObject(body)
    if (root.hasError()) {
        CpuQueryResult.Failure(ConnectionResult.QUERY_ERROR)
    } else {
        val results = root.getJSONObject("results")
        val data = parseCpuResults(results, query)
        val returned = CpuQueryPart.entries.filter { results.has(it.ref) }
        if (returned.isNotEmpty() && data.failed.containsAll(returned)) {
            CpuQueryResult.Failure(ConnectionResult.QUERY_ERROR)
        } else {
            data
        }
    }
} catch (_: JSONException) {
    CpuQueryResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE)
}

private fun parseCpuResults(results: JSONObject, query: GrafanaCpuQuery): CpuQueryResult.Data {
    val failed = mutableSetOf<CpuQueryPart>()
    fun read(part: CpuQueryPart): List<MetricPoint> {
        if (!results.has(part.ref)) return emptyList()
        return try {
            val result = results.getJSONObject(part.ref)
            if (result.hasError()) {
                failed += part
                emptyList()
            } else {
                val from = if (part == CpuQueryPart.HISTORY) {
                    query.peakBucket?.let { query.from.plus(it) } ?: query.from
                } else {
                    query.to.minusSeconds(60)
                }
                val timestamp = part == CpuQueryPart.SAMPLE_TIME || part == CpuQueryPart.AVERAGE_SAMPLE_TIME
                readSeries(result, from, query.to, percentage = !timestamp)
            }
        } catch (_: JSONException) {
            failed += part
            emptyList()
        }
    }

    fun readInstant(part: CpuQueryPart): MetricPoint? {
        val points = read(part)
        if (points.size > 1) failed += part
        return points.singleOrNull()
    }

    val history = read(CpuQueryPart.HISTORY)
    val latest = readInstant(CpuQueryPart.LATEST)
    val average = readInstant(CpuQueryPart.AVERAGE)
    val sample = readInstant(CpuQueryPart.SAMPLE_TIME)
    val averageSample = readInstant(CpuQueryPart.AVERAGE_SAMPLE_TIME)
    return CpuQueryResult.Data(
        points = history,
        latest = latest?.value?.let { CpuReading(it, latest.time, sourceSampleTime(latest, sample, 60)) },
        average = average?.value?.let { CpuReading(it, average.time, sourceSampleTime(average, averageSample, 300)) },
        failed = failed,
    )
}

private fun sourceSampleTime(latest: MetricPoint, timestamp: MetricPoint?, windowSeconds: Long): Instant? {
    if (timestamp == null || timestamp.time != latest.time) return null
    val seconds = timestamp.value ?: return null
    if (seconds <= 0) return null
    val sample = Instant.ofEpochMilli((seconds * 1_000).roundToLong())
    return sample.takeIf { it > latest.time.minusSeconds(windowSeconds) && it <= latest.time }
}

private fun JSONObject.hasError(): Boolean =
    (!isNull("error") && optString("error").isNotBlank()) ||
        (!isNull("status") && optInt("status", 0) !in 200..299)

private fun readSeries(result: JSONObject, from: Instant, to: Instant, percentage: Boolean): List<MetricPoint> {
    val frames = if (result.isNull("frames")) JSONArray() else result.getJSONArray("frames")
    var points = emptyList<MetricPoint>()
    for (index in 0 until frames.length()) {
        val framePoints = readFrame(frames.getJSONObject(index), from, to, percentage)
        if (framePoints.isEmpty()) continue
        if (points.isNotEmpty()) throw JSONException("Expected one CPU series")
        points = framePoints
    }
    return points
}

private fun readFrame(frame: JSONObject, from: Instant, to: Instant, percentage: Boolean): List<MetricPoint> {
    val fields = frame.getJSONObject("schema").getJSONArray("fields")
    val columns = frame.getJSONObject("data").getJSONArray("values")
    if (fields.length() == 0 && columns.length() == 0) return emptyList()
    val time = columns.getJSONArray(fields.indexOfType("time"))
    val values = columns.getJSONArray(fields.indexOfType("number"))
    if (time.length() > CPU_MAX_POINTS) throw JSONException("Too many CPU samples")

    val bounds = from.toEpochMilli()..to.toEpochMilli()
    return (0 until time.length()).mapNotNull { index ->
        val timestamp = (time.opt(index) as? Number)?.toLong() ?: return@mapNotNull null
        if (timestamp !in bounds) return@mapNotNull null
        val value = (values.opt(index) as? Number)?.toDouble()
            ?.takeIf { it.isFinite() && (!percentage || it in 0.0..100.0) }
        MetricPoint(Instant.ofEpochMilli(timestamp), value)
    }.distinctBy { it.time }.sortedBy { it.time }
}

private fun JSONArray.indexOfType(type: String): Int =
    (0 until length()).singleOrNull { getJSONObject(it).optString("type") == type }
        ?: throw JSONException("Unexpected CPU frame fields")

private const val CPU_MAX_POINTS = 512
private val SCRAPE_INTERVAL = Duration.ofSeconds(15)
private const val IDLE = """node_cpu_seconds_total{job="node_exporter",instance="10.10.10.10:9100",mode="idle"}"""
private const val FAST_IDLE = "irate($IDLE[1m])"
private const val AVERAGE_IDLE = "rate($IDLE[5m])"
private const val LATEST = "100 * (1 - avg($FAST_IDLE))"
private const val AVERAGE = "100 * (1 - avg($AVERAGE_IDLE))"
private const val SAMPLE_TIME = "max(timestamp($IDLE) and $FAST_IDLE)"
private const val AVERAGE_SAMPLE_TIME = "max(timestamp($IDLE) and $AVERAGE_IDLE)"
