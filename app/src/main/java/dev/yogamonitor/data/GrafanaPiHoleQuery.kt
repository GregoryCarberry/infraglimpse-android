package dev.yogamonitor.data

import java.time.Duration
import java.time.Instant
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * The production target mapping is intentionally supplied by a later integration layer.
 * Keeping it as an explicit validated input avoids committing private infrastructure labels.
 */
internal data class PiHoleTargetSelector(val job: String, val instance: String) {
    init {
        require(job.matches(SAFE_SELECTOR)) { "Invalid Pi-hole job selector" }
        require(instance.matches(SAFE_SELECTOR)) { "Invalid Pi-hole instance selector" }
    }

    internal fun labels(): String = "job=\"$job\",instance=\"$instance\""

    private companion object {
        val SAFE_SELECTOR = Regex("[A-Za-z0-9_.:/-]+")
    }
}

internal enum class PiHoleQueryPart(val ref: String) {
    STATUS("PH_STATUS"), STATUS_TIME("PH_STATUS_TIME"),
    QUERIES_TODAY("PH_QUERIES_TODAY"), QUERIES_TODAY_TIME("PH_QUERIES_TODAY_TIME"),
    ADS_PERCENTAGE_TODAY("PH_ADS_PERCENTAGE"), ADS_PERCENTAGE_TODAY_TIME("PH_ADS_PERCENTAGE_TIME"),
    EXPORTER_UP("PH_EXPORTER_UP"), EXPORTER_UP_TIME("PH_EXPORTER_UP_TIME"),
}

internal class GrafanaPiHoleQuery(
    val evaluatedAt: Instant,
    val target: PiHoleTargetSelector,
    val freshness: Duration,
) {
    init {
        require(!freshness.isZero && !freshness.isNegative) { "Pi-hole freshness duration must be positive" }
    }

    fun body(): RequestBody {
        val labels = target.labels()
        val status = "pihole_status{$labels}"
        val queries = "pihole_dns_queries_today{$labels}"
        val percentage = "pihole_ads_percentage_today{$labels}"
        val exporter = "up{$labels}"
        return JSONObject()
            .put("from", evaluatedAt.minusSeconds(60).toEpochMilli().toString())
            .put("to", evaluatedAt.toEpochMilli().toString())
            .put("queries", JSONArray().apply {
                listOf(
                    PiHoleQueryPart.STATUS to status,
                    PiHoleQueryPart.STATUS_TIME to "timestamp($status)",
                    PiHoleQueryPart.QUERIES_TODAY to queries,
                    PiHoleQueryPart.QUERIES_TODAY_TIME to "timestamp($queries)",
                    PiHoleQueryPart.ADS_PERCENTAGE_TODAY to percentage,
                    PiHoleQueryPart.ADS_PERCENTAGE_TODAY_TIME to "timestamp($percentage)",
                    PiHoleQueryPart.EXPORTER_UP to exporter,
                    PiHoleQueryPart.EXPORTER_UP_TIME to "timestamp($exporter)",
                ).forEach { (part, expression) ->
                    put(JSONObject()
                        .put("refId", part.ref)
                        .put("datasource", JSONObject().put("type", "prometheus").put("uid", "afknuv48one9sc"))
                        .put("expr", expression)
                        .put("range", false)
                        .put("instant", true)
                        .put("format", "time_series")
                        .put("intervalMs", SCRAPE_INTERVAL.toMillis())
                        .put("maxDataPoints", 1),
                    )
                }
            })
            .toString()
            .toRequestBody("application/json".toMediaType())
    }
}
