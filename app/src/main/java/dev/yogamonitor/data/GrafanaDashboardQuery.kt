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
            .put(target(GrafanaQueryPart.RAM_SAMPLE_TIME, RAM_SAMPLE_TIME, false, SCRAPE_INTERVAL)),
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

internal enum class GrafanaQueryPart(val ref: String, val isRam: Boolean = false) {
    CPU_HISTORY("A"), CPU_LATEST("B"), CPU_AVERAGE("C"), CPU_SAMPLE_TIME("D"), CPU_AVERAGE_SAMPLE_TIME("E"),
    RAM_HISTORY("F", true), RAM_LATEST("G", true), RAM_TOTAL("H", true),
    RAM_AVAILABLE("I", true), RAM_SAMPLE_TIME("J", true),
}

internal const val GRAFANA_MAX_POINTS = 512
internal val SCRAPE_INTERVAL = Duration.ofSeconds(15)
private const val YOGA = "job=\"node_exporter\",instance=\"10.10.10.10:9100\""
private const val IDLE = """node_cpu_seconds_total{$YOGA,mode="idle"}"""
private const val FAST_IDLE = "irate($IDLE[1m])"
private const val AVERAGE_IDLE = "rate($IDLE[5m])"
private const val LATEST = "100 * (1 - avg($FAST_IDLE))"
private const val AVERAGE = "100 * (1 - avg($AVERAGE_IDLE))"
private const val SAMPLE_TIME = "max(timestamp($IDLE) and $FAST_IDLE)"
private const val AVERAGE_SAMPLE_TIME = "max(timestamp($IDLE) and $AVERAGE_IDLE)"
private const val RAM_TOTAL = "node_memory_MemTotal_bytes{$YOGA}"
private const val RAM_AVAILABLE = "node_memory_MemAvailable_bytes{$YOGA}"
private const val RAM_UTILISATION = "100 * (1 - $RAM_AVAILABLE / $RAM_TOTAL)"
private const val RAM_SAMPLE_TIME = "timestamp($RAM_AVAILABLE) == timestamp($RAM_TOTAL)"
