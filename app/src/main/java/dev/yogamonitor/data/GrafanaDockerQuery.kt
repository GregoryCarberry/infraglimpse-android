package dev.yogamonitor.data

import java.time.Instant
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class GrafanaDockerQuery(val evaluatedAt: Instant) {
    fun inventoryBody() = body(
        DockerQueryPart.INVENTORY to "yoga_docker_container_info{$INVENTORY_LABELS}",
        DockerQueryPart.INVENTORY_LAST_SUCCESS to "yoga_docker_inventory_last_success_timestamp_seconds{$INVENTORY_LABELS}",
        DockerQueryPart.CADVISOR_UP to CADVISOR_UP,
        DockerQueryPart.CADVISOR_SAMPLE_TIME to "timestamp($CADVISOR_UP)",
    )

    fun resourceBody(ids: List<String>): RequestBody {
        require(ids.size in 1..DOCKER_CONTAINER_LIMIT && ids.distinct().size == ids.size && ids.all(CONTAINER_ID::matches))
        val cgroups = ids.joinToString("|") { "/system[.]slice/docker-$it[.]scope" }
        val selector = """$CADVISOR_LABELS,id=~"$cgroups""""
        val cpu = """container_cpu_usage_seconds_total{$selector,cpu="total"}"""
        val rate = "rate($cpu[2m])"
        val memory = "container_memory_working_set_bytes{$selector}"
        return body(
            DockerQueryPart.CPU to "$rate * 100",
            DockerQueryPart.CPU_SAMPLE_TIME to "timestamp($cpu) and $rate",
            DockerQueryPart.MEMORY to "$memory / 1048576",
            DockerQueryPart.MEMORY_SAMPLE_TIME to "timestamp($memory)",
        )
    }

    private fun body(vararg expressions: Pair<DockerQueryPart, String>) = JSONObject()
        .put("from", evaluatedAt.minusSeconds(120).toEpochMilli().toString())
        .put("to", evaluatedAt.toEpochMilli().toString())
        .put("queries", JSONArray().apply {
            expressions.forEach { (part, expression) ->
                put(JSONObject()
                    .put("refId", part.name)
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

internal const val DOCKER_CONTAINER_LIMIT = 32
internal const val DOCKER_FRAME_LIMIT = 128
internal val CONTAINER_ID = Regex("[0-9a-f]{64}")

internal const val INVENTORY_JOB = "node_exporter"
internal const val INVENTORY_INSTANCE = "10.10.10.10:9100"
internal const val CADVISOR_JOB = "cadvisor_docker"
internal const val CADVISOR_INSTANCE = "cadvisor:8080"

private const val INVENTORY_LABELS = """job="$INVENTORY_JOB",instance="$INVENTORY_INSTANCE""""
private const val CADVISOR_LABELS = """job="$CADVISOR_JOB",instance="$CADVISOR_INSTANCE""""
private const val CADVISOR_UP = "up{$CADVISOR_LABELS}"
