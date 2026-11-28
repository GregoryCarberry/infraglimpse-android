package dev.yogamonitor.data

import java.time.Instant
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal fun parseGrafanaPiHoleResponse(body: String, query: GrafanaPiHoleQuery): GrafanaPiHoleResult = try {
    val root = JSONObject(body)
    if (root.hasError()) {
        GrafanaPiHoleResult.Failure(ConnectionResult.QUERY_ERROR)
    } else {
        val results = root.getJSONObject("results")
        GrafanaPiHoleResult.Data(
            PiHoleSnapshot(
                query.evaluatedAt,
                readBoolean(results, PiHoleQueryPart.STATUS, PiHoleQueryPart.STATUS_TIME, query),
                readMetric(results, PiHoleQueryPart.QUERIES_TODAY, PiHoleQueryPart.QUERIES_TODAY_TIME, query) {
                    it >= 0.0
                },
                readMetric(results, PiHoleQueryPart.ADS_PERCENTAGE_TODAY, PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME, query) {
                    it in 0.0..100.0
                },
                readBoolean(results, PiHoleQueryPart.EXPORTER_UP, PiHoleQueryPart.EXPORTER_UP_TIME, query),
            ),
        )
    }
} catch (_: JSONException) {
    GrafanaPiHoleResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE)
}

private fun readBoolean(
    results: JSONObject,
    valuePart: PiHoleQueryPart,
    timePart: PiHoleQueryPart,
    query: GrafanaPiHoleQuery,
): PiHoleMetric<Boolean> {
    val metric = readMetric(results, valuePart, timePart, query) { it == 0.0 || it == 1.0 }
    return PiHoleMetric(metric.value?.let { it == 1.0 }, metric.sampleAt, metric.status)
}

private fun readMetric(
    results: JSONObject,
    valuePart: PiHoleQueryPart,
    timePart: PiHoleQueryPart,
    query: GrafanaPiHoleQuery,
    valid: (Double) -> Boolean,
): PiHoleMetric<Double> {
    val value = when (val result = readSingle(results, valuePart, query.target)) {
        ReadResult.Missing -> return PiHoleMetric(null, null, PiHoleMetricStatus.UNAVAILABLE)
        ReadResult.Invalid -> return PiHoleMetric(null, null, PiHoleMetricStatus.UNVERIFIED)
        is ReadResult.Sample -> result.sample
    }
    val source = when (val result = readSingle(results, timePart, query.target)) {
        ReadResult.Missing, ReadResult.Invalid -> return PiHoleMetric(null, null, PiHoleMetricStatus.UNVERIFIED)
        is ReadResult.Sample -> result.sample
    }
    val sampleAt = source.value.takeIf { it.isFinite() && it > 0.0 }
        ?.let { Instant.ofEpochMilli((it * 1_000.0).roundToLong()) }
    if (sampleAt == null || source.time != value.time) {
        return PiHoleMetric(null, sampleAt, PiHoleMetricStatus.UNVERIFIED)
    }
    return classifyPiHoleMetric(value.value, sampleAt, query.evaluatedAt, query.evaluatedAt, query.freshness, valid)
}

private data class FrameSample(val time: Instant, val value: Double)
private sealed interface ReadResult {
    data object Missing : ReadResult
    data object Invalid : ReadResult
    data class Sample(val sample: FrameSample) : ReadResult
}

private fun readSingle(results: JSONObject, part: PiHoleQueryPart, target: PiHoleTargetSelector): ReadResult {
    if (!results.has(part.ref)) return ReadResult.Missing
    val result = results.getJSONObject(part.ref)
    if (result.hasError()) return ReadResult.Invalid
    return try {
        val frames = if (result.isNull("frames")) JSONArray() else result.getJSONArray("frames")
        if (frames.length() != 1) return ReadResult.Invalid
        val frame = frames.getJSONObject(0)
        val fields = frame.getJSONObject("schema").getJSONArray("fields")
        val columns = frame.getJSONObject("data").getJSONArray("values")
        val timeIndex = fields.indexOfType("time")
        val valueIndex = fields.indexOfType("number")
        val times = columns.getJSONArray(timeIndex)
        val values = columns.getJSONArray(valueIndex)
        if (times.length() != 1 || values.length() != 1) return ReadResult.Invalid
        val labels = fields.getJSONObject(valueIndex).optJSONObject("labels") ?: return ReadResult.Invalid
        if (labels.optString("job") != target.job || labels.optString("instance") != target.instance) {
            return ReadResult.Invalid
        }
        val timestamp = (times.opt(0) as? Number)?.toLong() ?: return ReadResult.Invalid
        val value = (values.opt(0) as? Number)?.toDouble() ?: return ReadResult.Invalid
        if (!value.isFinite()) return ReadResult.Invalid
        ReadResult.Sample(FrameSample(Instant.ofEpochMilli(timestamp), value))
    } catch (_: JSONException) {
        ReadResult.Invalid
    }
}

private fun JSONObject.hasError(): Boolean =
    (!isNull("error") && optString("error").isNotBlank()) ||
        (!isNull("status") && optInt("status", 0) !in 200..299)

private fun JSONArray.indexOfType(type: String): Int =
    (0 until length()).singleOrNull { getJSONObject(it).optString("type") == type }
        ?: throw JSONException("Unexpected Pi-hole frame fields")
