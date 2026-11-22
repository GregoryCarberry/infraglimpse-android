package dev.yogamonitor.data

import java.time.Instant
import okhttp3.RequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaDockerResponseTest {
    private val now = Instant.parse("2026-01-02T12:00:00.123Z")
    private val query = GrafanaDockerQuery(now)
    private val first = "a".repeat(63) + "1"
    private val second = "a".repeat(63) + "2"
    private val obsolete = "a".repeat(63) + "3"

    @Test
    fun usesInstantQueriesWithIdenticalFullIdSelectorsAndTotalCpuOnly() {
        val inventoryQueries = expressions(query.inventoryBody())
        val inventoryLabels = """job="node_exporter",instance="10.10.10.10:9100""""
        val exporterLabels = """job="cadvisor_docker",instance="cadvisor:8080""""
        assertEquals(mapOf(
            DockerQueryPart.INVENTORY to "yoga_docker_container_info{$inventoryLabels}",
            DockerQueryPart.INVENTORY_LAST_SUCCESS to "yoga_docker_inventory_last_success_timestamp_seconds{$inventoryLabels}",
            DockerQueryPart.CADVISOR_UP to "up{$exporterLabels}",
            DockerQueryPart.CADVISOR_SAMPLE_TIME to "timestamp(up{$exporterLabels})",
        ), inventoryQueries)

        val resources = expressions(query.resourceBody(listOf(first, second)))
        val paths = "/system[.]slice/docker-$first[.]scope|/system[.]slice/docker-$second[.]scope"
        val selector = """$exporterLabels,id=~"$paths""""
        val cpu = """container_cpu_usage_seconds_total{$selector,cpu="total"}"""
        val rate = "rate($cpu[2m])"
        val memory = "container_memory_working_set_bytes{$selector}"
        assertEquals(mapOf(
            DockerQueryPart.CPU to "$rate * 100",
            DockerQueryPart.CPU_SAMPLE_TIME to "timestamp($cpu) and $rate",
            DockerQueryPart.MEMORY to "$memory / 1048576",
            DockerQueryPart.MEMORY_SAMPLE_TIME to "timestamp($memory)",
        ), resources)
        assertThrows(IllegalArgumentException::class.java) { query.resourceBody(listOf(".*")) }
        assertThrows(IllegalArgumentException::class.java) { query.resourceBody(listOf(first, first)) }
        assertThrows(IllegalArgumentException::class.java) { query.resourceBody((1..33).map(::id)) }
    }

    @Test
    fun fullIdMatchingPreservesNamesStoppedContainersAndGenuineZero() {
        val snapshot = inventory(row(first, "web"), row(second, "/db", "exited"))
        assertEquals(listOf(first), snapshot.runningIds)
        val view = resources(snapshot,
            DockerQueryPart.CPU to result(cpu(first, 187.5), cpu(obsolete, 99), cpu(second, 10)),
            DockerQueryPart.CPU_SAMPLE_TIME to result(cpu(first, seconds(now.minusSeconds(8)))),
            DockerQueryPart.MEMORY to result(memory(first, 0), memory(obsolete, 22)),
            DockerQueryPart.MEMORY_SAMPLE_TIME to result(memory(first, seconds(now.minusSeconds(1)))),
        ).view(now, retained = false)
        assertEquals(emptyMap<DockerQueryPart, Set<DockerQueryIssue>>(), view.issues)
        val (db, web) = view.containers
        assertEquals("db", db.name)
        assertEquals(DockerContainerState.STOPPED, db.currentState)
        assertEquals(DockerFreshness.UNAVAILABLE, db.cpuPercentOfCore.freshness)
        assertEquals(DockerFreshness.UNAVAILABLE, db.memoryWorkingSetMiB.freshness)
        assertEquals(DockerContainerState.RUNNING, web.currentState)
        assertEquals(187.5, web.cpuPercentOfCore.currentValue)
        assertEquals(0.0, web.memoryWorkingSetMiB.currentValue)
    }

    @Test
    fun inventoryAgesAt180SecondsAndCannotBeVerifiedWithoutAValidTimestamp() {
        val snapshot = inventory(row(first, "web"), success = result(frame(seconds(now.minusSeconds(180)), inventoryLabels())))
        assertEquals(DockerInventoryStatus.FRESH, snapshot.inventoryStatus(now.minusMillis(1)))
        assertEquals(DockerInventoryStatus.STALE, snapshot.inventoryStatus(now))
        val old = snapshot.view(now, retained = false).containers.single()
        assertEquals(DockerContainerState.RUNNING, old.lastObservedState)
        assertNull(old.currentState)

        for (invalid in listOf(result(), failure(), result(frame(0, inventoryLabels())),
            result(frame(seconds(now.plusMillis(1)), inventoryLabels())))) {
            assertEquals(
                DockerInventoryStatus.UNVERIFIED, inventory(row(first, "web"), success = invalid).inventoryStatus(now),
            )
        }
    }

    @Test
    fun sourceDataAndExporterAgeAt90SecondsAndRetainedResultsNeverVerifyCurrentData() {
        val sample = now.minusSeconds(89)
        val snapshot = resources(
            inventory(row(first, "web"), upTime = result(frame(seconds(sample), cadvisorLabels()))),
            DockerQueryPart.CPU to result(cpu(first, 10)),
            DockerQueryPart.CPU_SAMPLE_TIME to result(cpu(first, seconds(sample))),
        )
        val fresh = snapshot.view(now.plusMillis(999), retained = false)
        assertEquals(10.0, fresh.containers.single().cpuPercentOfCore.currentValue)
        val stale = snapshot.view(now.plusSeconds(1), retained = false)
        assertEquals(DockerExporterAvailability.UNKNOWN, stale.cAdvisor)
        assertEquals(DockerFreshness.STALE, stale.containers.single().cpuPercentOfCore.freshness)
        assertNull(stale.containers.single().cpuPercentOfCore.currentValue)
        val retained = requireNotNull(GrafanaDockerResult.Failure(ConnectionResult.QUERY_ERROR, snapshot).view(now))
        assertTrue(retained.isRetained)
        assertEquals(DockerInventoryStatus.UNAVAILABLE, retained.inventoryStatus)
        assertEquals(DockerExporterAvailability.UNKNOWN, retained.cAdvisor)
        assertNull(retained.containers.single().currentState)
        assertEquals(10.0, retained.containers.single().cpuPercentOfCore.lastObservedValue)
        assertNull(retained.containers.single().cpuPercentOfCore.currentValue)
    }

    @Test
    fun mismatchedSeriesAndMissingSourceTimesNeverVerifyReadings() {
        val snapshot = inventory(row(first, "web"))
        for (source in listOf(
            result(cpu(first, seconds(now.minusSeconds(2)), evaluation = now.minusSeconds(1))),
            result(cpu(first, seconds(now.minusSeconds(2)), core = "cpu00")),
            result(cpu(first, seconds(now.minusSeconds(2)), additionalLabel = "different")),
            result(cpu(first, seconds(now.plusSeconds(1)))),
            failure(),
            result(),
        )) {
            val view = resources(snapshot,
                DockerQueryPart.CPU to result(cpu(first, 10)),
                DockerQueryPart.CPU_SAMPLE_TIME to source,
            ).view(now, retained = false).containers.single()
            assertEquals(DockerFreshness.UNVERIFIED, view.cpuPercentOfCore.freshness)
            assertEquals(10.0, view.cpuPercentOfCore.lastObservedValue)
            assertNull(view.cpuPercentOfCore.currentValue)
        }
    }

    @Test
    fun perCoreOnlyAndObsoleteMetricsCannotSupplyCurrentCpu() {
        val view = resources(inventory(row(first, "web")),
            DockerQueryPart.CPU to result(cpu(first, 100, core = "cpu00"), cpu(obsolete, 200)),
            DockerQueryPart.CPU_SAMPLE_TIME to result(cpu(first, seconds(now), core = "cpu00")),
        ).view(now, retained = false)
        assertEquals(DockerFreshness.UNAVAILABLE, view.containers.single().cpuPercentOfCore.freshness)
    }

    @Test
    fun deterministicSelectionUsesNameThenFullIdAndCountsUniqueRows() {
        val frames = (1..40).map { row(id(it), if (it <= 2) "aaa" else "same") }
        for (order in listOf(frames + frames.first(), frames.reversed() + frames.first())) {
            val view = inventory(*order.toTypedArray()).view(now, retained = false)
            assertEquals(DockerInventoryStatus.FRESH, view.inventoryStatus)
            assertEquals(40, view.knownTotalContainers)
            assertEquals(32, view.displayedContainers)
            assertEquals(DockerInventorySelection.TRUNCATED, view.selection)
            assertEquals((1..32).map(::id), view.containers.map { it.id })
            assertEquals(setOf(DockerQueryIssue.DUPLICATE_ID), view.issues[DockerQueryPart.INVENTORY])
        }
    }

    @Test
    fun conflictingDuplicateMalformedAndExcessiveInventoryIsIncomplete() {
        val malformed = inventory(row(first, "web"), row(first, "other"), row(second, "db"), JSONObject())
            .view(now, retained = false)
        assertEquals(DockerInventoryStatus.INCOMPLETE, malformed.inventoryStatus)
        assertEquals(DockerInventorySelection.UNKNOWN, malformed.selection)
        assertNull(malformed.knownTotalContainers)
        assertEquals(listOf(second), malformed.containers.map { it.id })
        assertNull(malformed.containers.single().currentState)
        assertEquals(setOf(DockerQueryIssue.DUPLICATE_ID, DockerQueryIssue.INVALID_FRAME),
            malformed.issues[DockerQueryPart.INVENTORY])

        val excessive = inventory(*(1..DOCKER_FRAME_LIMIT + 1).map { row(id(it), "web") }.toTypedArray())
            .view(now, retained = false)
        assertEquals(DockerInventoryStatus.INCOMPLETE, excessive.inventoryStatus)
        assertEquals(DockerInventorySelection.UNKNOWN, excessive.selection)
        assertNull(excessive.knownTotalContainers)
        assertEquals(0, excessive.displayedContainers)
        assertEquals(setOf(DockerQueryIssue.SERIES_LIMIT), excessive.issues[DockerQueryPart.INVENTORY])
    }

    @Test
    fun distinguishesSuccessfulEmptyInventoryFromMissingFailedAndMalformedInventory() {
        val success = DockerQueryPart.INVENTORY_LAST_SUCCESS to result(frame(seconds(now), inventoryLabels()))
        val empty = inventory().view(now, retained = false)
        assertEquals(DockerInventoryStatus.FRESH, empty.inventoryStatus)
        assertEquals(DockerInventorySelection.COMPLETE, empty.selection)
        assertEquals(0, empty.knownTotalContainers)
        assertEquals(DockerInventoryStatus.FRESH, parseInventory(success,
            DockerQueryPart.INVENTORY to JSONObject().put("status", 200)).inventoryStatus(now))
        assertEquals(DockerInventoryStatus.UNAVAILABLE, parseInventory(success).inventoryStatus(now))
        assertEquals(DockerInventoryStatus.UNAVAILABLE, parseInventory(success,
            DockerQueryPart.INVENTORY to failure()).inventoryStatus(now))
        assertEquals(DockerInventoryStatus.INCOMPLETE, parseInventory(success,
            DockerQueryPart.INVENTORY to JSONObject()).inventoryStatus(now))
    }

    @Test
    fun malformedResourceAndFailedCpuQueryDoNotDiscardGoodMemory() {
        val view = resources(inventory(row(first, "web"), row(second, "db")),
            DockerQueryPart.CPU to failure(),
            DockerQueryPart.MEMORY to result(memory(first, 22), memory(second, null)),
            DockerQueryPart.MEMORY_SAMPLE_TIME to result(memory(first, seconds(now))),
        ).view(now, retained = false)
        assertEquals(setOf(DockerQueryIssue.QUERY_ERROR), view.issues[DockerQueryPart.CPU])
        assertEquals(setOf(DockerQueryIssue.INVALID_FRAME), view.issues[DockerQueryPart.MEMORY])
        assertEquals(DockerFreshness.UNAVAILABLE, view.containers.first().memoryWorkingSetMiB.freshness)
        assertEquals(22.0, view.containers.last().memoryWorkingSetMiB.currentValue)
    }

    private fun expressions(request: RequestBody): Map<DockerQueryPart, String> {
        val body = JSONObject(Buffer().also { request.writeTo(it) }.readUtf8())
        assertEquals(now.minusSeconds(120).toEpochMilli().toString(), body.getString("from"))
        assertEquals(now.toEpochMilli().toString(), body.getString("to"))
        val targets = body.getJSONArray("queries")
        return (0 until targets.length()).associate { index ->
            val target = targets.getJSONObject(index)
            assertTrue(target.getBoolean("instant"))
            assertFalse(target.getBoolean("range"))
            assertEquals(1, target.getInt("maxDataPoints"))
            assertEquals("afknuv48one9sc", target.getJSONObject("datasource").getString("uid"))
            DockerQueryPart.valueOf(target.getString("refId")) to target.getString("expr")
        }
    }

    private fun inventory(
        vararg rows: JSONObject,
        success: JSONObject = result(frame(seconds(now.minusSeconds(10)), inventoryLabels())),
        upTime: JSONObject = result(frame(seconds(now), cadvisorLabels())),
    ) = parseInventory(
        DockerQueryPart.INVENTORY to result(*rows),
        DockerQueryPart.INVENTORY_LAST_SUCCESS to success,
        DockerQueryPart.CADVISOR_UP to result(frame(1, cadvisorLabels())),
        DockerQueryPart.CADVISOR_SAMPLE_TIME to upTime,
    )

    private fun parseInventory(vararg entries: Pair<DockerQueryPart, JSONObject>) =
        (parseDockerInventory(body(*entries), query) as GrafanaDockerResult.Data).snapshot

    private fun resources(snapshot: DockerSnapshot, vararg entries: Pair<DockerQueryPart, JSONObject>) =
        (parseDockerResources(body(*entries), query, snapshot) as GrafanaDockerResult.Data).snapshot

    private fun body(vararg entries: Pair<DockerQueryPart, JSONObject>): String {
        val results = JSONObject()
        entries.forEach { (part, value) -> results.put(part.name, value) }
        return JSONObject().put("results", results).toString()
    }

    private fun id(index: Int) = index.toString(16).padStart(64, '0')
    private fun failure() = JSONObject().put("status", 400).put("error", "fixture")
    private fun result(vararg frames: JSONObject) = JSONObject().put("status", 200).put("frames", JSONArray(frames.toList()))
    private fun row(id: String, name: String, state: String = "running") =
        frame(1, inventoryLabels().put("container_id", id).put("name", name).put("state", state))

    private fun cpu(id: String, value: Any?, core: String = "total", evaluation: Instant = now,
        additionalLabel: String? = null): JSONObject {
        val labels = resourceLabels(id).put("cpu", core)
        if (additionalLabel != null) labels.put("container", additionalLabel)
        return frame(value, labels, evaluation)
    }

    private fun memory(id: String, value: Any?) = frame(value, resourceLabels(id))
    private fun resourceLabels(id: String) = cadvisorLabels().put("id", "/system.slice/docker-$id.scope")

    private fun frame(value: Any?, labels: JSONObject, evaluation: Instant = now): JSONObject {
        val fields = JSONArray()
            .put(JSONObject().put("type", "time"))
            .put(JSONObject().put("type", "number").put("labels", labels))
        val columns = JSONArray().put(JSONArray().put(evaluation.toEpochMilli()))
            .put(JSONArray().put(value ?: JSONObject.NULL))
        return JSONObject().put("schema", JSONObject().put("fields", fields))
            .put("data", JSONObject().put("values", columns))
    }

    private fun inventoryLabels() = JSONObject().put("job", "node_exporter").put("instance", "10.10.10.10:9100")
    private fun cadvisorLabels() = JSONObject().put("job", "cadvisor_docker").put("instance", "cadvisor:8080")
    private fun seconds(time: Instant) = time.toEpochMilli() / 1_000.0
}
