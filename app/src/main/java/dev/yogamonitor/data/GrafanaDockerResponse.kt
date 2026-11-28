package dev.yogamonitor.data

import java.time.Instant
import java.util.Locale
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal fun parseDockerInventory(body: String, query: GrafanaDockerQuery): GrafanaDockerResult =
    parseDockerResponse(body, query) { inventory() }

internal fun parseDockerResources(
    body: String,
    query: GrafanaDockerQuery,
    inventory: DockerSnapshot,
): GrafanaDockerResult = parseDockerResponse(body, query) { resources(inventory) }

private fun parseDockerResponse(
    body: String,
    query: GrafanaDockerQuery,
    parse: DockerFrames.() -> DockerSnapshot,
): GrafanaDockerResult = try {
    val root = JSONObject(body)
    if (root.hasDockerError()) {
        GrafanaDockerResult.Failure(ConnectionResult.QUERY_ERROR)
    } else {
        val results = root.getJSONObject("results")
        GrafanaDockerResult.Data(DockerFrames(results, query.evaluatedAt, query.nodeExporterTarget).parse())
    }
} catch (_: JSONException) {
    GrafanaDockerResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE)
}

private class DockerFrames(
    private val results: JSONObject,
    private val evaluatedAt: Instant,
    private val nodeExporterTarget: PiHoleTargetSelector,
) {
    private val issues = mutableMapOf<DockerQueryPart, MutableSet<DockerQueryIssue>>()

    fun inventory(): DockerSnapshot {
        val part = DockerQueryPart.INVENTORY
        val entries = readById(part, acceptIdentical = true) { frame ->
            val id = frame.labels.equivalentLabels("container_id", "id", ::fullId)
            val name = frame.labels.equivalentLabels("container_name", "name", ::friendlyName)
            if (id == null || name == null || frame.value != 1.0) return@readById null
            val state = when ((frame.labels.label("state") ?: frame.labels.label("container_state")
                ?: frame.labels.label("status"))?.lowercase(Locale.ROOT)) {
                "running" -> DockerContainerState.RUNNING
                "stopped", "exited", "created", "dead" -> DockerContainerState.STOPPED
                "paused", "restarting", "removing" -> DockerContainerState.UNKNOWN
                else -> return@readById null
            }
            id to DockerContainerObservation(id, name, state)
        }.values.sortedWith(compareBy({ it.name }, { it.id }))
        val complete = issues[part].orEmpty().all { it == DockerQueryIssue.DUPLICATE_ID }
        val selection = when {
            entries.size > DOCKER_CONTAINER_LIMIT -> DockerInventorySelection.TRUNCATED
            complete -> DockerInventorySelection.COMPLETE
            else -> DockerInventorySelection.UNKNOWN
        }
        val success = readSingle(DockerQueryPart.INVENTORY_LAST_SUCCESS)
            ?.let { sourceTime(DockerQueryPart.INVENTORY_LAST_SUCCESS, it) }
        val up = readSingle(DockerQueryPart.CADVISOR_UP)
        val upTime = readSingle(DockerQueryPart.CADVISOR_SAMPLE_TIME)
            ?.takeIf { up != null && it.evaluatedAt == up.evaluatedAt && it.seriesLabels == up.seriesLabels }
            ?.let { sourceTime(DockerQueryPart.CADVISOR_SAMPLE_TIME, it) }
        val availability = when (up?.value) {
            1.0 -> DockerExporterAvailability.UP
            0.0 -> DockerExporterAvailability.DOWN
            null -> DockerExporterAvailability.UNKNOWN
            else -> {
                issue(DockerQueryPart.CADVISOR_UP, DockerQueryIssue.INVALID_FRAME)
                DockerExporterAvailability.UNKNOWN
            }
        }

        return DockerSnapshot(
            evaluatedAt, success, availability, upTime, entries.take(DOCKER_CONTAINER_LIMIT),
            entries.size.takeIf { complete }, selection, issues.mapValues { it.value.toSet() },
        )
    }

    fun resources(inventory: DockerSnapshot): DockerSnapshot {
        val selected = inventory.runningIds.toSet()
        val cpu = readings(DockerQueryPart.CPU, DockerQueryPart.CPU_SAMPLE_TIME, selected)
        val memory = readings(DockerQueryPart.MEMORY, DockerQueryPart.MEMORY_SAMPLE_TIME, selected)
        return inventory.withResources(cpu, memory, issues.mapValues { it.value.toSet() })
    }

    private fun readings(
        valuePart: DockerQueryPart,
        timePart: DockerQueryPart,
        selected: Set<String>,
    ): Map<String, DockerResourceReading> {
        val values = readResources(valuePart, selected)
        val times = readResources(timePart, selected)
        return values.mapValues { (id, sample) ->
            val time = times[id]
                ?.takeIf { it.evaluatedAt == sample.evaluatedAt && it.seriesLabels == sample.seriesLabels }
                ?.let { sourceTime(timePart, it) }
            DockerResourceReading(sample.value, time)
        }
    }

    private fun readResources(part: DockerQueryPart, selected: Set<String>): Map<String, Sample> =
        readById(part, include = selected::contains) { frame ->
            val id = resource(frame) ?: return@readById null
            if (part in cpuParts && frame.labels.label("cpu") != "total") return@readById null
            id to frame
        }

    private fun readSingle(part: DockerQueryPart): Sample? {
        val samples = read(part)
        if (samples.size > 1) issue(part, DockerQueryIssue.INVALID_FRAME)
        return samples.singleOrNull()?.takeUnless { part in issues }
    }

    private fun <T> readById(
        part: DockerQueryPart,
        acceptIdentical: Boolean = false,
        include: (String) -> Boolean = { true },
        convert: (Sample) -> Pair<String, T>?,
    ): Map<String, T> {
        val records = mutableMapOf<String, T>()
        val rejectedIds = mutableSetOf<String>()
        for (sample in read(part)) {
            val parsed = convert(sample)
            if (parsed == null) {
                issue(part, DockerQueryIssue.INVALID_FRAME)
                continue
            }
            val (id, record) = parsed
            if (!include(id) || id in rejectedIds) continue
            val existing = records[id]
            if (existing == null) {
                records[id] = record
            } else {
                issue(part, DockerQueryIssue.DUPLICATE_ID)
                if (!acceptIdentical || existing != record) {
                    records.remove(id)
                    rejectedIds.add(id)
                    if (acceptIdentical) issue(part, DockerQueryIssue.INVALID_FRAME)
                }
            }
        }
        return records
    }

    private fun read(part: DockerQueryPart): List<Sample> {
        if (!results.has(part.name)) {
            issue(part, DockerQueryIssue.MISSING_RESULT)
            return emptyList()
        }
        val frames = try {
            val result = results.getJSONObject(part.name)
            if (result.hasDockerError()) {
                issue(part, DockerQueryIssue.QUERY_ERROR)
                return emptyList()
            }
            // Grafana omits frames for an explicitly successful empty result.
            if (!result.has("frames") && result.optInt("status") == 200) JSONArray()
            else result.getJSONArray("frames")
        } catch (_: JSONException) {
            issue(part, DockerQueryIssue.INVALID_FRAME)
            return emptyList()
        }
        if (frames.length() > DOCKER_FRAME_LIMIT) {
            issue(part, DockerQueryIssue.SERIES_LIMIT)
            return emptyList()
        }
        return (0 until frames.length()).mapNotNull { index ->
            try {
                readFrame(frames.getJSONObject(index), part)
            } catch (_: JSONException) {
                issue(part, DockerQueryIssue.INVALID_FRAME)
                null
            }
        }
    }

    private fun readFrame(frame: JSONObject, part: DockerQueryPart): Sample? {
        val fields = frame.getJSONObject("schema").getJSONArray("fields")
        val columns = frame.getJSONObject("data").getJSONArray("values")
        if (fields.length() == 0 && columns.length() == 0) return null
        if (fields.length() != 2 || columns.length() != 2) throw JSONException("Expected time and value fields")
        val time = columns.getJSONArray(fields.dockerFieldIndex("time"))
        val valueIndex = fields.dockerFieldIndex("number")
        val values = columns.getJSONArray(valueIndex)
        if (time.length() == 0 && values.length() == 0) return null
        if (time.length() != 1 || values.length() != 1) throw JSONException("Expected one instant sample")
        val timestamp = (time.opt(0) as? Number)?.toDouble() ?: throw JSONException("Invalid evaluation timestamp")
        val millis = timestamp.toLong()
        if (timestamp != millis.toDouble() ||
            millis !in evaluatedAt.minus(SCRAPE_INTERVAL).toEpochMilli()..evaluatedAt.toEpochMilli()
        ) {
            throw JSONException("Evaluation timestamp is out of range")
        }
        val value = (values.opt(0) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
            ?: throw JSONException("Invalid sample value")
        val labels = fields.getJSONObject(valueIndex).getJSONObject("labels")
        if (labels.keys().asSequence().any { labels.label(it) == null }) {
            throw JSONException("Invalid series labels")
        }
        val inventory = part == DockerQueryPart.INVENTORY || part == DockerQueryPart.INVENTORY_LAST_SUCCESS
        val job = if (inventory) nodeExporterTarget.job else CADVISOR_JOB
        val instance = if (inventory) nodeExporterTarget.instance else CADVISOR_INSTANCE
        if (labels.label("job") != job || labels.label("instance") != instance) {
            throw JSONException("Unexpected target labels")
        }
        return Sample(Instant.ofEpochMilli(millis), value, labels)
    }

    private fun sourceTime(part: DockerQueryPart, sample: Sample): Instant? {
        if (sample.value <= 0 || sample.value > sample.evaluatedAt.toEpochMilli() / 1_000.0) {
            issue(part, DockerQueryIssue.INVALID_FRAME)
            return null
        }
        return sample.asSourceTime()
    }

    private fun issue(part: DockerQueryPart, issue: DockerQueryIssue) {
        issues.getOrPut(part, ::mutableSetOf).add(issue)
    }
}

private data class Sample(val evaluatedAt: Instant, val value: Double, val labels: JSONObject) {
    val seriesLabels: Map<String, String?>
        get() = labels.keys().asSequence().filter { it != "__name__" }.associateWith(labels::label)

    fun asSourceTime(): Instant = Instant.ofEpochMilli((value * 1_000).roundToLong())
}

private fun resource(sample: Sample): String? =
    cgroupId.matchEntire(sample.labels.label("id").orEmpty())?.groupValues?.get(1)

private fun JSONObject.label(key: String): String? = opt(key) as? String

private fun JSONObject.equivalentLabels(
    preferred: String, alternate: String, normalize: (String) -> String?,
): String? {
    val first = if (has(preferred)) label(preferred)?.let(normalize) ?: return null else null
    val second = if (has(alternate)) label(alternate)?.let(normalize) ?: return null else null
    if (first != null && second != null && first != second) return null
    return first ?: second
}

private fun fullId(raw: String): String? =
    raw.lowercase(Locale.ROOT).takeIf(CONTAINER_ID::matches)

private fun friendlyName(raw: String): String? =
    raw.removePrefix("/").takeIf { it.isNotBlank() && it.length <= 255 && it.none(Char::isISOControl) }

private fun JSONObject.hasDockerError(): Boolean =
    (!isNull("error") && optString("error").isNotBlank()) ||
        (!isNull("status") && optInt("status", 0) !in 200..299)

private fun JSONArray.dockerFieldIndex(type: String): Int =
    (0 until length()).singleOrNull { getJSONObject(it).optString("type") == type }
        ?: throw JSONException("Unexpected Docker data frame fields")

private val cpuParts = setOf(DockerQueryPart.CPU, DockerQueryPart.CPU_SAMPLE_TIME)
private val cgroupId = Regex("/system[.]slice/docker-([0-9a-f]{64})[.]scope")
