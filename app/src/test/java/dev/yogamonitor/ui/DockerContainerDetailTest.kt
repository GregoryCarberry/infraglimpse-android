package dev.yogamonitor.ui

import dev.yogamonitor.data.DockerContainerObservation
import dev.yogamonitor.data.DockerContainerState
import dev.yogamonitor.data.DockerExporterAvailability
import dev.yogamonitor.data.DockerInventorySelection
import dev.yogamonitor.data.DockerQueryIssue
import dev.yogamonitor.data.DockerQueryPart
import dev.yogamonitor.data.DockerResourceReading
import dev.yogamonitor.data.DockerSnapshot
import dev.yogamonitor.data.GrafanaDockerResult
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DockerContainerDetailTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val id = "a".repeat(64)
    private val cpu = DockerResourceReading(12.5, now.minusSeconds(10))
    private val memory = DockerResourceReading(42.0, now.minusSeconds(15))
    private val running = DockerContainerObservation(id, "app", DockerContainerState.RUNNING, cpu, memory)

    @Test
    fun selectsByFullIdAndFollowsRenamesWithoutFollowingSameNameReplacements() {
        val replacement = running.copy(id = "b".repeat(64))
        val renamed = requireNotNull(present(state(running.copy(name = "renamed"), replacement)).row)
        assertEquals("renamed", renamed.name)
        assertEquals(id, renamed.id)
        val removed = present(state(replacement))
        assertNull(removed.row)
        assertEquals("Container is no longer in the current inventory.", removed.absenceMessage)
        assertEquals(RefreshStatus.UNAVAILABLE, removed.status)
    }

    @Test
    fun incompleteTruncatedStaleUnverifiedAndRetainedInventoryCannotConfirmAbsence() {
        val other = running.copy(id = "b".repeat(64))
        for (inventory in listOf(
            state(other, known = null, selection = DockerInventorySelection.UNKNOWN),
            state(other, known = 40, selection = DockerInventorySelection.TRUNCATED),
            state(other, sourceAt = now.minusSeconds(180)),
            state(other, sourceAt = null),
            state(other).inaccessible("Grafana unavailable."),
            state(other, evaluatedAt = now.plusSeconds(1)),
        )) {
            val detail = present(inventory)
            assertNull(detail.row)
            assertEquals("Container could not be verified in the current inventory.", detail.absenceMessage)
            assertEquals(RefreshStatus.UNVERIFIED, detail.status)
        }
        assertEquals(RefreshStatus.WAITING, present(DockerState()).status)
    }

    @Test
    fun disappearingAfterRefreshDoesNotRetainTheRemovedContainersReadings() {
        val original = state(running)
        assertEquals(id, present(original.copy(loading = true)).row?.id)
        val result = present(state(previous = original))
        assertNull(result.row)
        assertNull(result.cpuSampleAt)
        assertNull(result.memorySampleAt)
        assertEquals("Container is no longer in the current inventory.", result.absenceMessage)
    }

    @Test
    fun stoppedAndObservedZeroUseDifferentResourceStates() {
        val stopped = present(state(running.copy(state = DockerContainerState.STOPPED, cpu = null, memory = null)))
        assertEquals("Stopped", stopped.row?.state)
        assertEquals("Unavailable", stopped.row?.cpu?.description)
        assertEquals("Unavailable", stopped.row?.memory?.description)
        val zero = present(state(running.copy(cpu = cpu.copy(value = 0.0), memory = memory.copy(value = 0.0))))
        assertEquals("0%", zero.row?.cpu?.value)
        assertEquals("0 MiB", zero.row?.memory?.value)
        assertEquals(RefreshStatus.CURRENT, zero.status)
    }

    @Test
    fun cpuAndMemoryKeepIndependentTimestampsAndStaleMissingAndRetainedLabels() {
        val staleAt = now.minusSeconds(90)
        val stale = present(state(running.copy(memory = memory.copy(sampleAt = staleAt))))
        assertEquals(cpu.sampleAt, stale.cpuSampleAt)
        assertEquals(staleAt, stale.memorySampleAt)
        assertNull(stale.row?.cpu?.status)
        assertEquals("Stale", stale.row?.memory?.status)
        assertEquals(RefreshStatus.STALE, stale.status)

        val missing = present(state(running.copy(cpu = null)))
        assertEquals("Unavailable", missing.row?.cpu?.status)
        assertNull(missing.row?.memory?.status)
        assertEquals(RefreshStatus.PARTIAL, missing.status)

        val previous = state(running)
        val retained = present(state(
            running.copy(cpu = null), previous = previous,
            issues = mapOf(DockerQueryPart.CPU to setOf(DockerQueryIssue.QUERY_ERROR)),
        ))
        assertEquals(cpu.sampleAt, retained.cpuSampleAt)
        assertEquals("Previous reading", retained.row?.cpu?.status)
        assertNull(retained.row?.memory?.status)
        assertEquals(RefreshStatus.PREVIOUS, retained.status)
        assertTrue("CPU query failed." in retained.notices)
    }

    @Test
    fun retainedInventoryKeepsSourceProvenanceAndAnAccessibleRowDescription() {
        val error = "Grafana unavailable."
        val retained = present(state(running).inaccessible(error))
        assertEquals("Running · last observed", retained.row?.state)
        assertEquals("Previous reading", retained.row?.cpu?.status)
        assertEquals(now, retained.inventoryEvaluatedAt)
        assertEquals(now.minusSeconds(5), retained.inventorySourceAt)
        assertEquals(error, retained.error)
        assertEquals(RefreshStatus.PREVIOUS, retained.status)
        assertEquals(
            "app. Running · last observed. CPU per core: 12.5% · Previous reading. Memory working set: 42 MiB · Previous reading.",
            retained.row?.contentDescription,
        )
    }

    private fun present(state: DockerState) = dockerContainerDetail(id, state, now, Locale.ROOT)

    private fun state(
        vararg rows: DockerContainerObservation,
        known: Int? = rows.size,
        selection: DockerInventorySelection = DockerInventorySelection.COMPLETE,
        sourceAt: Instant? = now.minusSeconds(5),
        evaluatedAt: Instant = now,
        previous: DockerState = DockerState(),
        issues: Map<DockerQueryPart, Set<DockerQueryIssue>> = emptyMap(),
    ): DockerState {
        val snapshot = DockerSnapshot(
            evaluatedAt, sourceAt, DockerExporterAvailability.UP, now, rows.toList(), known, selection, issues,
        )
        return previous.updated(GrafanaDockerResult.Data(snapshot), now, null)
    }
}
