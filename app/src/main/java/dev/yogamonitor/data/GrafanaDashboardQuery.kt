package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import java.time.Duration
import java.time.Instant
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class GrafanaDashboardQuery(range: HistoryRange, val to: Instant) {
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
            .put(target(GrafanaQueryPart.CPU_HISTORY, cpuHistoryExpression(), true, step))
            .put(target(GrafanaQueryPart.CPU_LATEST, LATEST, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_AVERAGE, AVERAGE, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_SAMPLE_TIME, SAMPLE_TIME, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.CPU_AVERAGE_SAMPLE_TIME, AVERAGE_SAMPLE_TIME, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_HISTORY, RAM_UTILISATION, true, step))
            .put(target(GrafanaQueryPart.RAM_LATEST, RAM_UTILISATION, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_TOTAL, RAM_TOTAL, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_AVAILABLE, RAM_AVAILABLE, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.RAM_SAMPLE_TIME, RAM_SAMPLE_TIME, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_SIZE_HISTORY, DISK_SIZE, true, step))
            .put(target(GrafanaQueryPart.DISK_FREE_HISTORY, DISK_FREE, true, step))
            .put(target(GrafanaQueryPart.DISK_AVAILABLE_HISTORY, DISK_AVAILABLE, true, step))
            .put(target(GrafanaQueryPart.DISK_SIZE, DISK_SIZE, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_FREE, DISK_FREE, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_AVAILABLE, DISK_AVAILABLE, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.DISK_SAMPLE_TIME, DISK_SAMPLE_TIME, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_RX_HISTORY, NETWORK_RX, true, step))
            .put(target(GrafanaQueryPart.NETWORK_TX_HISTORY, NETWORK_TX, true, step))
            .put(target(GrafanaQueryPart.NETWORK_RX_LATEST, NETWORK_RX, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_TX_LATEST, NETWORK_TX, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_RX_SAMPLE_TIME, NETWORK_RX_TIME, false, SCRAPE_INTERVAL))
            .put(target(GrafanaQueryPart.NETWORK_TX_SAMPLE_TIME, NETWORK_TX_TIME, false, SCRAPE_INTERVAL)),
        )
        .toString()
        .toRequestBody("application/json".toMediaType())

    private fun cpuHistoryExpression(): String = peakBucket?.let {
        "max_over_time(($LATEST)[${it.seconds}s:15s])"
    } ?: LATEST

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
private const val JOB = "node_exporter"
private const val INSTANCE = "10.10.10.10:9100"
private const val DEVICE = "/dev/sda1"
private const val MOUNTPOINT = "/"
private const val FSTYPE = "ext4"
private const val YOGA = "job=\"$JOB\",instance=\"$INSTANCE\""
private const val IDLE = """node_cpu_seconds_total{$YOGA,mode="idle"}"""
private const val FAST_IDLE = "irate($IDLE[1m])"
private const val AVERAGE_IDLE = "rate($IDLE[5m])"
private const val LATEST = "100 * (1 - avg($FAST_IDLE))"
private const val AVERAGE = "100 * (1 - avg($AVERAGE_IDLE))"
private val SAMPLE_TIME = cpuSampleTime(FAST_IDLE)
private val AVERAGE_SAMPLE_TIME = cpuSampleTime(AVERAGE_IDLE)

private fun cpuSampleTime(contributors: String): String {
    val matched = "timestamp($IDLE) and $contributors"
    return "min($matched) and (count($matched) == count($contributors))"
}

private const val RAM_TOTAL = "node_memory_MemTotal_bytes{$YOGA}"
private const val RAM_AVAILABLE = "node_memory_MemAvailable_bytes{$YOGA}"
private const val RAM_UTILISATION = "100 * (1 - $RAM_AVAILABLE / $RAM_TOTAL)"
private const val RAM_SAMPLE_TIME = "timestamp($RAM_AVAILABLE) == timestamp($RAM_TOTAL)"

private const val ROOT = "$YOGA,device=\"$DEVICE\",mountpoint=\"$MOUNTPOINT\",fstype=\"$FSTYPE\""
private const val DISK_SIZE = "node_filesystem_size_bytes{$ROOT}"
private const val DISK_FREE = "node_filesystem_free_bytes{$ROOT}"
private const val DISK_AVAILABLE = "node_filesystem_avail_bytes{$ROOT}"
private const val DISK_SAMPLE_TIME = "(timestamp($DISK_SIZE) == timestamp($DISK_FREE)) == timestamp($DISK_AVAILABLE)"

internal val ROOT_FILESYSTEM_LABELS = mapOf(
    "job" to JOB, "instance" to INSTANCE, "device" to DEVICE, "mountpoint" to MOUNTPOINT, "fstype" to FSTYPE,
)

internal const val NETWORK_DEVICE = "enp3s0"
private const val ETHERNET = "$YOGA,device=\"$NETWORK_DEVICE\""
private const val RX_COUNTER = "node_network_receive_bytes_total{$ETHERNET}"
private const val TX_COUNTER = "node_network_transmit_bytes_total{$ETHERNET}"
private const val RX_RATE = "rate($RX_COUNTER[2m])"
private const val TX_RATE = "rate($TX_COUNTER[2m])"
private const val NETWORK_RX = "$RX_RATE * 8 / 1000000"
private const val NETWORK_TX = "$TX_RATE * 8 / 1000000"
private const val NETWORK_RX_TIME = "timestamp($RX_COUNTER) and $RX_RATE"
private const val NETWORK_TX_TIME = "timestamp($TX_COUNTER) and $TX_RATE"

internal val ETHERNET_LABELS = mapOf("job" to JOB, "instance" to INSTANCE, "device" to NETWORK_DEVICE)
