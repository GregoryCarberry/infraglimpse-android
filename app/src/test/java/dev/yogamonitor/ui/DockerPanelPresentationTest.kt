package dev.yogamonitor.ui

import dev.yogamonitor.data.ConnectionResult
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DockerPanelPresentationTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val web = DockerContainerObservation(
        "b".repeat(64), "web", DockerContainerState.RUNNING,
        cpu = DockerResourceReading(142.5, now),
        memory = DockerResourceReading(38.2, now),
    )
    private val database = DockerContainerObservation("a".repeat(64), "Database", DockerContainerState.STOPPED)

    @Test
    fun freshInventoryShowsAlphabeticalRowsCountsAndResourceUnits() {
        val updatedAt = now.minusSeconds(30)
        val panel = present(state(snapshot(web, database, lastInventoryAt = updatedAt)))
        assertEquals("Inventory current", panel.status)
        assertEquals(RefreshStatus.CURRENT, panel.refreshStatus)
        assertFalse(panel.statusIsWarning)
        assertEquals("2 known · 2 displayed", panel.counts)
        assertEquals("1 running · 1 stopped", panel.stateCounts)
        assertEquals("Complete inventory", panel.completeness)
        assertEquals(updatedAt, panel.inventorySourceUpdatedAt)
        assertEquals(now, panel.lastSuccessfulInventoryAt)
        assertEquals(listOf("Database", "web"), panel.rows.map { it.name })
        assertEquals(listOf(database.id, web.id), panel.rows.map { it.id })
        val (db, running) = panel.rows
        assertEquals("Stopped", db.state)
        assertEquals(DockerPanelReading("—", "Unavailable"), db.cpu)
        assertEquals(DockerPanelReading("—", "Unavailable"), db.memory)
        assertEquals("Running", running.state)
        assertEquals(DockerPanelReading("142.5%", null), running.cpu)
        assertEquals(DockerPanelReading("38.2 MiB", null), running.memory)
    }

    @Test
    fun initialLoadingDoesNotLookLikeAnEmptyInventoryAndRefreshKeepsRows() {
        val initial = present(DockerState(loading = true))
        assertEquals(RefreshStatus.WAITING, initial.refreshStatus)
        assertEquals(present(DockerState()), initial)
        assertEquals("Refreshing Docker", initial.refreshStatus.description("Docker", refreshing = true))
        assertNull(initial.counts)
        assertNull(initial.emptyMessage)
        val refreshing = present(state(snapshot(web)).copy(loading = true))
        assertEquals(RefreshStatus.CURRENT, refreshing.refreshStatus)
        assertEquals(present(state(snapshot(web))), refreshing)
        assertEquals("Inventory current", refreshing.status)
        assertEquals(1, refreshing.rows.size)
    }

    @Test
    fun successfulEmptyInventoryIsDistinctFromFailedAndMalformedInventory() {
        val empty = present(state(snapshot()))
        assertEquals("Inventory current", empty.status)
        assertEquals(RefreshStatus.CURRENT, empty.refreshStatus)
        assertEquals("0 known · 0 displayed", empty.counts)
        assertEquals("0 running · 0 stopped", empty.stateCounts)
        assertEquals("No containers in the current inventory.", empty.emptyMessage)
        val failed = present(DockerState().inaccessible("Grafana unavailable."))
        assertEquals("Inventory unavailable", failed.status)
        assertEquals(RefreshStatus.ERROR, failed.refreshStatus)
        assertEquals("Grafana unavailable.", failed.error)
        assertNull(failed.emptyMessage)
        val malformed = present(state(snapshot(knownTotal = null, selection = DockerInventorySelection.UNKNOWN)))
        assertEquals("Inventory incomplete", malformed.status)
        assertEquals(RefreshStatus.UNAVAILABLE, malformed.refreshStatus)
        assertEquals("Total unknown · 0 displayed", malformed.counts)
        assertNull(malformed.emptyMessage)
    }

    @Test
    fun cAdvisorReadingsAndInventoryBecomeStaleAtSeparateBoundaries() {
        val docker = state(snapshot(web))
        val current = present(docker, now.plusSeconds(90).minusMillis(1))
        assertEquals(RefreshStatus.CURRENT, current.refreshStatus)
        assertNull(current.rows.single().cpu.status)
        val staleReadings = present(docker, now.plusSeconds(90))
        assertEquals("Inventory current", staleReadings.status)
        assertEquals(RefreshStatus.STALE, staleReadings.refreshStatus)
        assertEquals("Running", staleReadings.rows.single().state)
        assertEquals("Stale", staleReadings.rows.single().cpu.status)
        assertEquals("Stale", staleReadings.rows.single().memory.status)
        assertTrue(staleReadings.rows.single().cpu.statusIsWarning)
        assertTrue(staleReadings.rows.single().memory.statusIsWarning)
        val staleInventory = present(docker, now.plusSeconds(180))
        assertEquals("Inventory stale", staleInventory.status)
        assertEquals(RefreshStatus.STALE, staleInventory.refreshStatus)
        assertTrue(staleInventory.statusIsWarning)
        assertEquals("1 last known · 1 displayed", staleInventory.counts)
        assertNull(staleInventory.stateCounts)
        assertEquals("Running · last observed", staleInventory.rows.single().state)
    }

    @Test
    fun retainedDataShowsPreviousLabelsAndContinuesAging() {
        val failed = state(snapshot(web, database)).updated(
            GrafanaDockerResult.Failure(ConnectionResult.NETWORK_ERROR), now.plusSeconds(1), "Could not reach Grafana.",
        )
        val panel = present(failed, now.plusSeconds(20))
        assertEquals("Inventory unavailable · Previous data", panel.status)
        assertEquals(RefreshStatus.PREVIOUS, panel.refreshStatus)
        val refreshing = present(failed.copy(loading = true), now.plusSeconds(20))
        assertEquals(panel, refreshing)
        assertEquals("Refreshing Docker · Previous data", refreshing.refreshStatus.description("Docker", refreshing = true))
        assertTrue(panel.statusIsWarning)
        assertEquals("2 last known · 2 displayed", panel.counts)
        assertEquals(now, panel.lastSuccessfulInventoryAt)
        assertNull(panel.stateCounts)
        assertEquals("Stopped · last observed", panel.rows.first().state)
        assertEquals(DockerPanelReading("142.5%", "Previous reading", statusIsWarning = true), panel.rows.last().cpu)
        assertEquals("Previous · stale", present(failed, now.plusSeconds(90)).rows.last().cpu.status)
    }

    @Test
    fun truncatedAndIncompleteInventoriesDoNotImplyGlobalStateTotals() {
        val truncated = present(state(snapshot(web, knownTotal = 40, selection = DockerInventorySelection.TRUNCATED)))
        assertEquals(RefreshStatus.PARTIAL, truncated.refreshStatus)
        assertEquals("40 known · 1 displayed", truncated.counts)
        assertEquals("Container list truncated", truncated.completeness)
        assertNull(truncated.stateCounts)
        val incomplete = present(state(snapshot(web, knownTotal = null, selection = DockerInventorySelection.UNKNOWN)))
        assertEquals(RefreshStatus.PARTIAL, incomplete.refreshStatus)
        assertEquals("Inventory incomplete", incomplete.status)
        assertEquals("Total unknown · 1 displayed", incomplete.counts)
        assertEquals("Running · last observed", incomplete.rows.single().state)
        assertNull(incomplete.stateCounts)
        assertEquals("Inventory completeness unverified", incomplete.completeness)
        assertTrue("Grafana returned an incomplete or invalid inventory." in incomplete.notices)
    }

    @Test
    fun partialQueryFailureKeepsUsableSiblingAndNeverFillsMissingValueWithZero() {
        val panel = present(state(snapshot(
            web.copy(cpu = null, memory = DockerResourceReading(0.0, now)),
            issues = mapOf(DockerQueryPart.CPU to setOf(DockerQueryIssue.QUERY_ERROR)),
        )))
        assertEquals("Inventory current", panel.status)
        assertEquals(RefreshStatus.PARTIAL, panel.refreshStatus)
        assertTrue("CPU query failed." in panel.notices)
        assertFalse("Memory query returned incomplete results." in panel.notices)
        assertEquals(DockerPanelReading("—", "Unavailable"), panel.rows.single().cpu)
        assertEquals(DockerPanelReading("0 MiB", null), panel.rows.single().memory)
    }

    @Test
    fun unverifiedSourceTimeAndPreviousResourceHaveIndependentLabels() {
        val panel = present(state(snapshot(
            web.copy(cpu = DockerResourceReading(0.02, null), memory = DockerResourceReading(32.0, now, isRetained = true)),
            issues = mapOf(DockerQueryPart.CPU_SAMPLE_TIME to setOf(DockerQueryIssue.MISSING_RESULT)),
        )))
        assertTrue("CPU source timestamps are incomplete." in panel.notices)
        assertEquals(RefreshStatus.PARTIAL, panel.refreshStatus)
        assertEquals(DockerPanelReading("<0.1%", "Source time unverified"), panel.rows.single().cpu)
        assertEquals(DockerPanelReading("32 MiB", "Previous reading", statusIsWarning = true), panel.rows.single().memory)
    }

    @Test
    fun unverifiedInventoryAndExporterCannotMakeObservedValuesLookCurrent() {
        val unverifiedInventory = present(state(snapshot(web, lastInventoryAt = null)))
        assertEquals("Inventory freshness unverified", unverifiedInventory.status)
        assertEquals(RefreshStatus.UNVERIFIED, unverifiedInventory.refreshStatus)
        assertEquals("Running · last observed", unverifiedInventory.rows.single().state)
        assertEquals("Current reading unverified", unverifiedInventory.rows.single().cpu.status)
        val clockMovedBack = present(state(snapshot(web)), now.minusSeconds(1))
        assertEquals("Inventory freshness unverified", clockMovedBack.status)
        assertNull(clockMovedBack.inventorySourceUpdatedAt)
        assertNull(clockMovedBack.lastSuccessfulInventoryAt)
        val exporterDown = present(state(snapshot(web, exporter = DockerExporterAvailability.DOWN)))
        assertEquals(RefreshStatus.PARTIAL, exporterDown.refreshStatus)
        assertEquals("Running", exporterDown.rows.single().state)
        assertEquals("Current reading unverified", exporterDown.rows.single().cpu.status)
        assertTrue("cAdvisor is unavailable." in exporterDown.notices)
    }

    @Test
    fun stoppedContainersAndVerifiedEmptyInventoryDoNotRequireResourceQueries() {
        val stopped = present(state(snapshot(database, exporter = DockerExporterAvailability.DOWN)))
        assertEquals(RefreshStatus.CURRENT, stopped.refreshStatus)
        assertEquals("Stopped", stopped.rows.single().state)
        assertEquals(DockerPanelReading("—", "Unavailable"), stopped.rows.single().cpu)
        val empty = present(state(snapshot(exporter = DockerExporterAvailability.UNKNOWN)))
        assertEquals(RefreshStatus.CURRENT, empty.refreshStatus)
        val noState = present(state(snapshot(database.copy(state = DockerContainerState.UNKNOWN))))
        assertEquals(RefreshStatus.PARTIAL, noState.refreshStatus)
    }

    @Test
    fun retainedEmptyInventoryIsPreviousAndStaleEmptyInventoryIsStale() {
        val empty = state(snapshot())
        assertEquals(RefreshStatus.STALE, present(empty, now.plusSeconds(180)).refreshStatus)
        val failed = present(empty.inaccessible("Could not reach Grafana."))
        assertEquals(RefreshStatus.PREVIOUS, failed.refreshStatus)
        assertEquals("No containers in the last inventory.", failed.emptyMessage)
    }

    @Test
    fun incompleteResourceResultsKeepCurrentInventoryVisibleDuringRefresh() {
        val missingMemory = state(snapshot(web.copy(memory = null))).copy(loading = true)
        val panel = present(missingMemory)
        assertEquals(RefreshStatus.PARTIAL, panel.refreshStatus)
        assertEquals("Refreshing Docker · Partial data", panel.refreshStatus.description("Docker", refreshing = true))
        val queryIssue = state(snapshot(web, issues = mapOf(DockerQueryPart.CPU to setOf(DockerQueryIssue.INVALID_FRAME))))
        assertEquals(RefreshStatus.PARTIAL, present(queryIssue).refreshStatus)
        val oldCpu = state(snapshot(web.copy(cpu = DockerResourceReading(3.0, now.minusSeconds(90))))).copy(loading = true)
        val stale = present(oldCpu)
        assertEquals("Inventory current", stale.status)
        assertEquals("Refreshing Docker · Stale measurements", stale.refreshStatus.description("Docker", refreshing = true))
    }

    @Test
    fun summaryDescriptionQualifiesPartialStaleAndPreviousCounts() {
        val current = present(state(snapshot(web, database)))
        assertEquals(
            "Docker inventory. 2 known · 2 displayed. 1 running · 1 stopped. Complete inventory. " +
                "Inventory current. Docker · Current measurements",
            current.summaryDescription(refreshing = false),
        )
        val partial = present(state(snapshot(web, knownTotal = 40, selection = DockerInventorySelection.TRUNCATED)))
        assertEquals(
            "Docker inventory. 40 known · 1 displayed. Container list truncated. Inventory current. Docker · Partial data",
            partial.summaryDescription(refreshing = false),
        )
        val stale = present(state(snapshot(web)), now.plusSeconds(180))
        assertEquals("1 last known · 1 displayed", stale.counts)
        assertEquals("Last reported list complete", stale.completeness)
        assertTrue(stale.summaryDescription(refreshing = true).endsWith("Inventory stale. Refreshing Docker · Stale measurements"))
        val retained = present(state(snapshot(web)).inaccessible("Grafana unavailable."))
        assertEquals("1 last known · 1 displayed", retained.counts)
        assertNull(retained.stateCounts)
        assertTrue(retained.summaryDescription(refreshing = true).endsWith("Refreshing Docker · Previous data"))
    }

    @Test
    fun summaryDistinguishesUnverifiedAndUnavailableInventoryFromVerifiedEmpty() {
        val empty = present(state(snapshot()))
        assertTrue(empty.summaryDescription(refreshing = false).contains("0 known · 0 displayed"))
        val unavailable = present(DockerState().inaccessible("Grafana unavailable."))
        assertNull(unavailable.counts)
        assertEquals("Docker inventory. Inventory unavailable. Docker · Refresh failed", unavailable.summaryDescription(false))
        val unverified = present(state(snapshot(web, lastInventoryAt = null)))
        assertEquals("1 last known · 1 displayed", unverified.counts)
        assertNull(unverified.stateCounts)
        assertEquals(RefreshStatus.UNVERIFIED, unverified.refreshStatus)
        assertTrue(unverified.summaryDescription(false).contains("Inventory freshness unverified"))
    }

    @Test
    fun rowIdentitySurvivesRenameAndDistinguishesSameNameReplacements() {
        val sameName = database.copy(name = web.name)
        val rows = present(state(snapshot(web, sameName))).rows
        assertEquals(listOf(database.id, web.id), rows.map { it.id })
        val renamed = present(state(snapshot(web.copy(name = "api"), sameName))).rows
        assertEquals(listOf("api", "web"), renamed.map { it.name })
        assertEquals(listOf(web.id, database.id), renamed.map { it.id })
        val replacement = web.copy(id = "c".repeat(64))
        assertEquals(replacement.id, present(state(snapshot(replacement))).rows.single().id)
    }

    @Test
    fun zeroCpuAndMemoryStayAvailableAndFreshResourcesDoNotOverrideOldInventory() {
        val zero = web.copy(cpu = DockerResourceReading(0.0, now), memory = DockerResourceReading(0.0, now))
        val panel = present(state(snapshot(zero)))
        assertEquals(DockerPanelReading("0%", null), panel.rows.single().cpu)
        assertEquals(DockerPanelReading("0 MiB", null), panel.rows.single().memory)
        val stale = present(state(snapshot(zero, lastInventoryAt = now.minusSeconds(180))))
        assertEquals("Inventory stale", stale.status)
        assertEquals(RefreshStatus.STALE, stale.refreshStatus)
        assertNull(stale.stateCounts)
        assertEquals("Current reading unverified", stale.rows.single().cpu.status)
    }

    private fun present(state: DockerState, time: Instant = now) = dockerPanelPresentation(state, time, Locale.ROOT)

    private fun state(snapshot: DockerSnapshot) = DockerState().updated(GrafanaDockerResult.Data(snapshot), now, null)

    private fun snapshot(
        vararg rows: DockerContainerObservation,
        knownTotal: Int? = rows.size,
        selection: DockerInventorySelection = DockerInventorySelection.COMPLETE,
        issues: Map<DockerQueryPart, Set<DockerQueryIssue>> = emptyMap(),
        lastInventoryAt: Instant? = now,
        exporter: DockerExporterAvailability = DockerExporterAvailability.UP,
    ) = DockerSnapshot(now, lastInventoryAt, exporter, now, rows.toList(), knownTotal, selection, issues)
}
