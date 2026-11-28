package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import java.time.Duration
import java.time.Instant
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class GrafanaDashboardQuery(
    range: HistoryRange,
    val to: Instant,
    val target: PiHoleTargetSelector = PiHoleTargetSelector("node_exporter", "fixture:9100"),
) {
    val from: Instant = to.minus(range.duration)
    val step: Duration = Duration.ofSeconds(
        when (range) {
            HistoryRange.FIFTEEN_MINUTES, HistoryRange.ONE_HOUR -> 15
            HistoryRange.SIX_HOURS -> 60
            HistoryRange.ONE_DAY -> 300
        },
    )
    val peakBucket: Duration? = step.takeIf { it > SCRAPE_INTERVAL }

    private val yoga = "job=\"${target.job}\",instance=\"${target.instance}\""
    private val idle = "node_cpu_seconds_total{$yoga,mode=\"idle\"}"
    private val fastIdle = "irate($idle[1m])"
    private val averageIdle = "rate($idle[5m])"
    private val latest = "100 * (1 - avg($fastIdle))"
    private val average = "100 * (1 - avg($averageIdle))"
    private val sampleTime = cpuSampleTime(fastIdle)
    private val averageSampleTime = cpuSampleTime(averageIdle)
    private val ramTotal = "node_memory_MemTotal_bytes{$yoga}"
    private val ramAvailable = "node_memory_MemAvailable_bytes{$yoga}"
    private val ramUtilisation = "100 * (1 - $ramAvailable / $ramTotal)"
    private val ramSampleTime = "timestamp($ramAvailable) == timestamp($ramTotal)"
    private val root = "$yoga,device=\"$DEVICE\",mountpoint=\"$MOUNTPOINT\",fstype=\"$FSTYPE\""
    private val diskSize = "node_filesystem_size_bytes{$root}"
    private val diskFree = "node_filesystem_free_bytes{$root}"
    private val diskAvailable = "node_filesystem_avail_bytes{$root}"
    private val diskSampleTime = "(timestamp($diskSize) == timestamp($diskFree)) == timestamp($diskAvailable)"
    private val ethernet = "$yoga,device=\"$NETWORK_DEVICE\""
    private val rxCounter = "node_network_receive_bytes_total{$ethernet}"
    private val txCounter = "node_network_transmit_bytes_total{$ethernet}"
    private val rxRate = "rate($rxCounter[2m])"
    private val txRate = "rate($txCounter[2m])"
    private val networkRx = "$rxRate * 8 / 1000000"
    private val networkTx = "$txRate * 8 / 1000000"
    private val networkRxTime = "timestamp($rxCounter) and $rxRate"
    private val networkTxTime = "timestamp($txCounter) and $txRate"

    fun body() = JSONObject()
        .put("from", from.toEpochMilli().toString())
        .put("to", to.toEpochMilli().toString())
        .put("queries", JSONArray()
            .put(target(GrafanaQueryPart.CPU_HISTORY, cpuHistoryExpression(), true, step))
            .put(target(GrafanaQueryPart.CPU_LATEST, latest, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_AVERAGE, average, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_SAMPLE_TIME, sampleTime, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_AVERAGE_SAMPLE_TIME, averageSampleTime, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_HISTORY, ramUtilisation, true, step))
            .put(target(GrafanaQueryPart.RAM_LATEST, ramUtilisation, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_TOTAL, ramTotal, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_AVAILABLE, ramAvailable, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_SAMPLE_TIME, ramSampleTime, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_SIZE_HISTORY, diskSize, true, step))
            .put(target(GrafanaQueryPart.DISK_FREE_HISTORY, diskFree, true, step))
            .put(target(GrafanaQueryPart.DISK_AVAILABLE_HISTORY, diskAvailable, true, step))
            .put(target(GrafanaQueryPart.DISK_SIZE, diskSize, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_FREE, diskFree, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_AVAILABLE, diskAvailable, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_SAMPLE_TIME, diskSampleTime, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_RX_HISTORY, networkRx, true, step))
            .put(target(GrafanaQueryPart.NETWORK_TX_HISTORY, networkTx, true, step))
            .put(target(GrafanaQueryPart.NETWORK_RX_LATEST, networkRx, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_TX_LATEST, networkTx, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_RX_SAMPLE_TIME, networkRxTime, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_TX_SAMPLE_TIME, networkTxTime, false, SCRAPE_INTERVAL)),
        )
        .toString()
        .toRequestBody("application/json".toMediaType())

    private fun cpuHistoryExpression(): String = peakBucket?.let {
        "max_over_time(($latest)[${it.seconds}s:15s])"
    } ?: latest

    private fun cpuSampleTime(contributors: String): String {
        val matched = "timestamp($idle) and $contributors"
        return "min($matched) and (count($matched) == count($contributors))"
    }

    private fun target(part: GrafanaQueryPart, expression: String, range: Boolean, interval: Duration) =
        JSONObject()
            .put("refId", part.ref)
            .put("datasource", JSONObject().put("type", "prometheus").put("uid", "afknuv48one9sc"))
            .put("expr", expression)
            .put("range", range)
            .put("instant", !range)
            .put("format", "time_series")
            .put("interval", "${interval.seconds}s")
            .put("intervalMs", interval.toMillis())
            .put("maxDataPoints", if (range) GRAFANA_MAX_POINTS else 1)
}

internal enum class MetricGroup { CPU, RAM, DISK, NETWORK }

internal enum class GrafanaQueryPart(val ref: String, val group: MetricGroup = MetricGroup.CPU) {
    CPU_HISTORY("A"), CPU_LATEST("B"), CPU_AVERAGE("C"), CPU_SAMPLE_TIME("D"), CPU_AVERAGE_SAMPLE_TIME("E"),
    RAM_HISTORY("F", MetricGroup.RAM), RAM_LATEST("G", MetricGroup.RAM), RAM_TOTAL("H", MetricGroup.RAM),
    RAM_AVAILABLE("I", MetricGroup.RAM), RAM_SAMPLE_TIME("J", MetricGroup.RAM),
    DISK_SIZE_HISTORY("K", MetricGroup.DISK), DISK_FREE_HISTORY("L", MetricGroup.DISK),
    DISK_AVAILABLE_HISTORY("M", MetricGroup.DISK), DISK_SIZE("N", MetricGroup.DISK),
    DISK_FREE("O", MetricGroup.DISK), DISK_AVAILABLE("P", MetricGroup.DISK), DISK_SAMPLE_TIME("Q", MetricGroup.DISK),
    NETWORK_RX_HISTORY("R", MetricGroup.NETWORK), NETWORK_TX_HISTORY("S", MetricGroup.NETWORK),
    NETWORK_RX_LATEST("T", MetricGroup.NETWORK), NETWORK_TX_LATEST("U", MetricGroup.NETWORK),
    NETWORK_RX_SAMPLE_TIME("V", MetricGroup.NETWORK), NETWORK_TX_SAMPLE_TIME("W", MetricGroup.NETWORK),
}

internal const val GRAFANA_MAX_POINTS = 512
internal val SCRAPE_INTERVAL = Duration.ofSeconds(15)
private const val DEVICE = "/dev/sda1"
private const val MOUNTPOINT = "/"
private const val FSTYPE = "ext4"

internal val GrafanaDashboardQuery.rootFilesystemLabels: Map<String, String>
    get() = mapOf(
        "job" to target.job, "instance" to target.instance, "device" to DEVICE,
        "mountpoint" to MOUNTPOINT, "fstype" to FSTYPE,
    )

// Synthetic compatibility fixtures for JVM response tests; production queries receive an explicit target.
internal val ROOT_FILESYSTEM_LABELS = GrafanaDashboardQuery(
    HistoryRange.FIFTEEN_MINUTES, Instant.EPOCH,
).rootFilesystemLabels

internal const val NETWORK_DEVICE = "enp3s0"

internal val GrafanaDashboardQuery.ethernetLabels: Map<String, String>
    get() = mapOf("job" to target.job, "instance" to target.instance, "device" to NETWORK_DEVICE)

internal val ETHERNET_LABELS = GrafanaDashboardQuery(
    HistoryRange.FIFTEEN_MINUTES, Instant.EPOCH,
).ethernetLabels
