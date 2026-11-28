package dev.yogamonitor.data

import dev.yogamonitor.metrics.MetricPoint
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class MetricReading(val value: Double, val evaluatedAt: Instant, val sampleAt: Instant? = null) {
    fun sampleAge(now: Instant): Duration? =
        sampleAt?.let { Duration.between(it, now) }?.takeUnless { it.isNegative }

    fun isStale(now: Instant): Boolean =
        Duration.between(sampleAt ?: evaluatedAt, now) >= SCRAPE_INTERVAL.multipliedBy(3)
}

internal data class CpuData(
    val points: List<MetricPoint> = emptyList(),
    val latest: MetricReading? = null,
    val average: MetricReading? = null,
)

internal data class RamData(
    val points: List<MetricPoint> = emptyList(),
    val utilisation: MetricReading? = null,
    val total: MetricReading? = null,
    val available: MetricReading? = null,
) {
    val totalGiB: Double? get() = total?.value?.div(BYTES_PER_GIB)
    val availableGiB: Double? get() = available?.value?.div(BYTES_PER_GIB)
    val effectiveUsedGiB: Double?
        get() {
            val capacity = total ?: return null
            val remaining = available ?: return null
            if (capacity.evaluatedAt != remaining.evaluatedAt || remaining.value > capacity.value) return null
            return (capacity.value - remaining.value) / BYTES_PER_GIB
        }

    fun isStale(now: Instant): Boolean =
        utilisation?.isStale(now) == true || total?.isStale(now) == true || available?.isStale(now) == true
}

internal sealed interface GrafanaDashboardResult {
    data class Data(
        val cpu: CpuData = CpuData(),
        val ram: RamData = RamData(),
        val disk: DiskData = DiskData(),
        val network: NetworkData = NetworkData(),
        val failed: Set<GrafanaQueryPart> = emptySet(),
        val returned: Set<GrafanaQueryPart> = emptySet(),
    ) : GrafanaDashboardResult {
        fun allReturnedFailed(group: MetricGroup): Boolean {
            val parts = returned.filter { it.group == group }
            return parts.isNotEmpty() && failed.containsAll(parts)
        }
    }

    data class Failure(val reason: ConnectionResult) : GrafanaDashboardResult
}

internal fun parseDashboardResponse(body: String, query: GrafanaDashboardQuery): GrafanaDashboardResult = try {
    val root = JSONObject(body)
    if (root.hasError()) {
        GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR)
    } else {
        val data = readDashboardResults(root.getJSONObject("results"), query)
        if (data.returned.isNotEmpty() && data.failed.containsAll(data.returned)) {
            GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR)
        } else {
            data
        }
    }
} catch (_: JSONException) {
    GrafanaDashboardResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE)
}

private fun readDashboardResults(results: JSONObject, query: GrafanaDashboardQuery): GrafanaDashboardResult.Data {
    val returned = GrafanaQueryPart.entries.filter { results.has(it.ref) }.toSet()
    val failed = mutableSetOf<GrafanaQueryPart>()

    fun read(
        part: GrafanaQueryPart, from: Instant = query.to.minusSeconds(60), values: ClosedFloatingPointRange<Double> = PERCENT,
    ): List<MetricPoint> {
        if (part !in returned) return emptyList()
        return try {
            val result = results.getJSONObject(part.ref)
            if (result.hasError()) {
                failed += part
                emptyList()
            } else {
                val requiredLabels = when (part.group) {
                    MetricGroup.DISK -> query.rootFilesystemLabels
                    MetricGroup.NETWORK -> query.ethernetLabels
                    MetricGroup.CPU, MetricGroup.RAM -> emptyMap()
                }
                readSeries(result, from, query.to, values, requiredLabels)
            }
        } catch (_: JSONException) {
            failed += part
            emptyList()
        }
    }

    fun instant(part: GrafanaQueryPart, values: ClosedFloatingPointRange<Double> = PERCENT): MetricPoint? {
        val points = read(part, values = values)
        if (points.size > 1) failed += part
        return points.singleOrNull()
    }

    val cpuFrom = query.peakBucket?.let { query.from.plus(it) } ?: query.from
    val cpu = CpuData(
        points = read(GrafanaQueryPart.CPU_HISTORY, cpuFrom),
        latest = instant(GrafanaQueryPart.CPU_LATEST)
            .toReading(instant(GrafanaQueryPart.CPU_SAMPLE_TIME, POSITIVE), 60),
        average = instant(GrafanaQueryPart.CPU_AVERAGE)
            .toReading(instant(GrafanaQueryPart.CPU_AVERAGE_SAMPLE_TIME, POSITIVE), 300),
    )
    val ramSampleTime = instant(GrafanaQueryPart.RAM_SAMPLE_TIME, POSITIVE)
    val ram = RamData(
        points = read(GrafanaQueryPart.RAM_HISTORY, query.from),
        utilisation = instant(GrafanaQueryPart.RAM_LATEST).toReading(ramSampleTime, 300),
        total = instant(GrafanaQueryPart.RAM_TOTAL, POSITIVE).toReading(ramSampleTime, 300),
        available = instant(GrafanaQueryPart.RAM_AVAILABLE, NON_NEGATIVE).toReading(ramSampleTime, 300),
    )
    val diskSample = instant(GrafanaQueryPart.DISK_SAMPLE_TIME, POSITIVE)
    val disk = DiskData(
        points = diskHistory(
            read(GrafanaQueryPart.DISK_SIZE_HISTORY, query.from, POSITIVE),
            read(GrafanaQueryPart.DISK_FREE_HISTORY, query.from, NON_NEGATIVE),
            read(GrafanaQueryPart.DISK_AVAILABLE_HISTORY, query.from, NON_NEGATIVE),
        ),
        total = instant(GrafanaQueryPart.DISK_SIZE, POSITIVE).toReading(diskSample, 300),
        free = instant(GrafanaQueryPart.DISK_FREE, NON_NEGATIVE).toReading(diskSample, 300),
        available = instant(GrafanaQueryPart.DISK_AVAILABLE, NON_NEGATIVE).toReading(diskSample, 300),
    )
    val network = NetworkData(
        rx = NetworkDirectionData(
            points = read(GrafanaQueryPart.NETWORK_RX_HISTORY, query.from, NON_NEGATIVE),
            latest = instant(GrafanaQueryPart.NETWORK_RX_LATEST, NON_NEGATIVE)
                .toReading(instant(GrafanaQueryPart.NETWORK_RX_SAMPLE_TIME, POSITIVE), 120),
        ),
        tx = NetworkDirectionData(
            points = read(GrafanaQueryPart.NETWORK_TX_HISTORY, query.from, NON_NEGATIVE),
            latest = instant(GrafanaQueryPart.NETWORK_TX_LATEST, NON_NEGATIVE)
                .toReading(instant(GrafanaQueryPart.NETWORK_TX_SAMPLE_TIME, POSITIVE), 120),
        ),
    )
    return GrafanaDashboardResult.Data(cpu, ram, disk, network, failed, returned)
}

private fun MetricPoint?.toReading(timestamp: MetricPoint?, windowSeconds: Long): MetricReading? {
    val measurement = this ?: return null
    val value = measurement.value ?: return null
    val sample = timestamp?.value?.takeIf { timestamp.time == measurement.time }
        ?.let { Instant.ofEpochMilli((it * 1_000).roundToLong()) }
        ?.takeIf { it > measurement.time.minusSeconds(windowSeconds) && it <= measurement.time }
    return MetricReading(value, measurement.time, sample)
}

private fun JSONObject.hasError(): Boolean =
    (!isNull("error") && optString("error").isNotBlank()) ||
        (!isNull("status") && optInt("status", 0) !in 200..299)

private fun readSeries(
    result: JSONObject, from: Instant, to: Instant, validValues: ClosedFloatingPointRange<Double>, requiredLabels: Map<String, String>,
): List<MetricPoint> {
    val frames = if (result.isNull("frames")) JSONArray() else result.getJSONArray("frames")
    var points = emptyList<MetricPoint>()
    for (index in 0 until frames.length()) {
        val framePoints = readFrame(frames.getJSONObject(index), from, to, validValues, requiredLabels)
        if (framePoints.isEmpty()) continue
        if (points.isNotEmpty()) throw JSONException("Expected one time series")
        points = framePoints
    }
    return points
}

private fun readFrame(
    frame: JSONObject, from: Instant, to: Instant, validValues: ClosedFloatingPointRange<Double>, requiredLabels: Map<String, String>,
): List<MetricPoint> {
    val fields = frame.getJSONObject("schema").getJSONArray("fields")
    val columns = frame.getJSONObject("data").getJSONArray("values")
    if (fields.length() == 0 && columns.length() == 0) return emptyList()
    val time = columns.getJSONArray(fields.indexOfType("time"))
    val valueIndex = fields.indexOfType("number")
    val values = columns.getJSONArray(valueIndex)
    if (time.length() == 0 && values.length() == 0) return emptyList()
    if (requiredLabels.isNotEmpty()) {
        val labels = fields.getJSONObject(valueIndex).getJSONObject("labels")
        if (requiredLabels.any { (key, value) -> labels.optString(key) != value }) {
            throw JSONException("Unexpected series labels")
        }
    }
    if (time.length() > GRAFANA_MAX_POINTS) throw JSONException("Too many samples")

    val bounds = from.toEpochMilli()..to.toEpochMilli()
    return (0 until time.length()).mapNotNull { index ->
        val timestamp = (time.opt(index) as? Number)?.toLong() ?: return@mapNotNull null
        if (timestamp !in bounds) return@mapNotNull null
        val value = (values.opt(index) as? Number)?.toDouble()?.takeIf { it in validValues }
        MetricPoint(Instant.ofEpochMilli(timestamp), value)
    }.distinctBy { it.time }.sortedBy { it.time }
}

private fun JSONArray.indexOfType(type: String): Int =
    (0 until length()).singleOrNull { getJSONObject(it).optString("type") == type }
        ?: throw JSONException("Unexpected data frame fields")

internal const val BYTES_PER_GIB = 1_073_741_824.0
private val PERCENT = 0.0..100.0
private val POSITIVE = 1.0..Double.MAX_VALUE
private val NON_NEGATIVE = 0.0..Double.MAX_VALUE
