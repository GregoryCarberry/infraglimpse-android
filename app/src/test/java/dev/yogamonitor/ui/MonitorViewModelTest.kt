package dev.yogamonitor.ui

import dev.yogamonitor.data.ClientIdentity
import dev.yogamonitor.data.DockerContainerState
import dev.yogamonitor.data.DockerFreshness
import dev.yogamonitor.data.DockerInventorySelection
import dev.yogamonitor.data.DockerInventoryStatus
import dev.yogamonitor.data.DockerQueryIssue
import dev.yogamonitor.data.DockerQueryPart
import dev.yogamonitor.data.DockerSnapshotView
import dev.yogamonitor.data.ETHERNET_LABELS
import dev.yogamonitor.data.GrafanaClient
import dev.yogamonitor.data.MonitorSettingsStore
import dev.yogamonitor.data.PiHoleTargetSelector
import dev.yogamonitor.data.PiHoleState
import dev.yogamonitor.data.PiHoleMetricStatus
import dev.yogamonitor.data.ConnectionResult
import dev.yogamonitor.data.ROOT_FILESYSTEM_LABELS
import dev.yogamonitor.data.RefreshInterval
import dev.yogamonitor.data.Settings
import dev.yogamonitor.metrics.HistoryRange
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorViewModelTest {
    @Test
    fun noPiHoleSelectorLeavesFeatureUnconfiguredAndMakesNoRequest() = withMonitor {
        enqueueRefresh()
        refresh()
        assertEquals(PiHoleState(), model.state.value.piHole)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun noNodeExporterSelectorFailsClosedWithoutDashboardOrDockerRequests() =
        withMonitor(nodeExporterSelector = null) {
            refresh()
            assertNull(model.state.value.nodeExporterSelector)
            assertEquals(0, server.requestCount)
            assertTrue(model.state.value.cpu.error != null)
            assertTrue(model.state.value.docker.error != null)
        }

    @Test
    fun invalidNodeExporterUpdatePreservesAcceptedPairAndLiveState() = withMonitor {
        enqueueRefresh()
        refresh()
        val before = model.state.value
        val revision = before.credentialsRevision

        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            nodeExporterJob = "target_b", nodeExporterInstance = "",
        )

        assertEquals(
            "Enter both Node Exporter selectors, or clear both to disable dashboard monitoring.",
            model.state.value.message,
        )
        assertEquals(PiHoleTargetSelector("node_exporter", "fixture:9100"), store.settings.nodeExporterSelector)
        assertEquals(before.cpu.latest, model.state.value.cpu.latest)
        assertEquals(revision, model.state.value.credentialsRevision)

        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            nodeExporterJob = "target\"", nodeExporterInstance = "fixture-b:9100",
        )
        assertEquals(
            "Enter valid Node Exporter selectors, or clear both to disable dashboard monitoring.",
            model.state.value.message,
        )
        assertEquals(PiHoleTargetSelector("node_exporter", "fixture:9100"), store.settings.nodeExporterSelector)
        assertEquals(revision, model.state.value.credentialsRevision)
    }

    @Test
    fun selectorChangeInvalidatesLateOldTargetAndLoadsNewTargetWhilePiholeRemainsIndependent() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            server.enqueue(dashboard(17).setBodyDelay(300, TimeUnit.MILLISECONDS))
            val refreshJob = scope.launch { refresh() }
            awaitRequest()

            model.saveSettings(
                store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
                nodeExporterJob = "target_b", nodeExporterInstance = "fixture-b:9100",
                piHoleJob = "fixture_pihole", piHoleInstance = "fixture:9100",
            )
            awaitSettings()
            refreshJob.join()
            assertEquals(PiHoleTargetSelector("target_b", "fixture-b:9100"), model.state.value.nodeExporterSelector)
            assertNull(model.state.value.cpu.latest)
            assertNull(model.state.value.docker.view(now))
            assertEquals(PiHoleTargetSelector("fixture_pihole", "fixture:9100"), model.state.value.piHoleSelector)

            enqueueRefresh()
            server.enqueue(piHoleResponse())
            refresh()
            assertEquals(17.0, model.state.value.cpu.latest?.value)
            assertEquals(12.0, model.state.value.piHole.current?.queriesToday?.value)
        }

    @Test
    fun clearingNodeExporterSelectorInvalidatesPanelsButLeavesPiholeConfigured() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            enqueueRefresh()
            server.enqueue(piHoleResponse())
            refresh()
            model.saveSettings(
                store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
                nodeExporterJob = "", nodeExporterInstance = "",
                piHoleJob = "fixture_pihole", piHoleInstance = "fixture:9100",
            )
            awaitSettings()
            assertNull(model.state.value.nodeExporterSelector)
            assertEquals(PiHoleTargetSelector("fixture_pihole", "fixture:9100"), model.state.value.piHoleSelector)
            assertNull(model.state.value.cpu.latest)
            assertNull(model.state.value.docker.view(now))
        }

    @Test
    fun clearingNodeExporterSelectorBlocksLateInFlightResponse() = withMonitor {
        server.enqueue(dashboard(17).setBodyDelay(300, TimeUnit.MILLISECONDS))
        val refreshJob = scope.launch { refresh() }
        awaitRequest()

        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            nodeExporterJob = "", nodeExporterInstance = "",
        )
        awaitSettings()
        refreshJob.join()
        assertNull(model.state.value.nodeExporterSelector)
        assertNull(model.state.value.cpu.latest)
        assertNull(model.state.value.docker.view(now))
    }

    @Test
    fun piHoleSelectorSettingsAreValidatedAtomicallyAndCanBeCleared() = withMonitor {
        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            piHoleJob = "fixture_pihole", piHoleInstance = "fixture:9100",
        )
        awaitSettings()
        assertEquals(PiHoleTargetSelector("fixture_pihole", "fixture:9100"), model.state.value.piHoleSelector)
        assertTrue(model.state.value.piHoleConfigured)
        val revision = model.state.value.credentialsRevision

        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            piHoleJob = "fixture_pihole", piHoleInstance = "",
        )
        assertEquals("Enter both Pi-hole Prometheus selectors, or clear both to disable monitoring.", model.state.value.message)
        assertEquals(PiHoleTargetSelector("fixture_pihole", "fixture:9100"), store.settings.piHoleSelector)

        model.saveSettings(
            store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "", false,
            piHoleJob = "", piHoleInstance = "",
        )
        awaitSettings()
        assertNull(model.state.value.piHoleSelector)
        assertFalse(model.state.value.piHoleConfigured)
        assertTrue(model.state.value.credentialsRevision > revision)
        assertEquals(PiHoleState(), model.state.value.piHole)
    }

    @Test
    fun injectedPiHoleSelectorAddsOneBoundedRequestAndPublishesFreshData() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            enqueueRefresh()
            server.enqueue(piHoleResponse())
            refresh()
            val piHole = model.state.value.piHole
            assertEquals(true, piHole.current?.enabled?.value)
            assertEquals(12.0, piHole.current?.queriesToday?.value)
            assertEquals(81.5, piHole.current?.adsPercentageToday?.value)
            assertEquals(PiHoleMetricStatus.CURRENT, piHole.current?.queriesToday?.status)
            val piholeRequest = (1..4).map { awaitRequest() }.last()
            assertTrue(piholeRequest.body.readUtf8().contains("PH_STATUS"))
        }

    @Test
    fun PiHoleFailureRetainsOnlyExplicitPreviousDataAndLeavesOtherPanelsValid() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            enqueueRefresh()
            server.enqueue(piHoleResponse())
            refresh()
            now = now.plusSeconds(15)
            server.enqueue(dashboard(43))
            server.enqueue(inventory())
            server.enqueue(resources(43))
            server.enqueue(MockResponse().setResponseCode(503))
            refresh()
            assertEquals(43.0, model.state.value.cpu.latest?.value)
            assertEquals(null, model.state.value.piHole.current)
            assertTrue(model.state.value.piHole.previous != null)
            assertEquals(ConnectionResult.QUERY_ERROR, model.state.value.piHole.error)
        }

    @Test
    fun cancellationDuringPiHoleRefreshClearsPiHoleLoading() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            enqueueRefresh()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val canceled = scope.launch { refresh() }
            repeat(4) { awaitRequest() }
            assertTrue(model.state.value.piHole.loading)
            canceled.cancelAndJoin()
            assertFalse(model.state.value.piHole.loading)
        }

    @Test
    fun credentialRevisionChangeDiscardsInFlightPiHoleResult() =
        withMonitor(piHoleSelector = PiHoleTargetSelector("fixture_pihole", "fixture:9100")) {
            enqueueRefresh()
            server.enqueue(piHoleResponse().setBodyDelay(300, TimeUnit.MILLISECONDS))
            val refreshJob = scope.launch { refresh() }
            repeat(4) { awaitRequest() }
            model.saveSettings("", RefreshInterval.FIFTEEN_SECONDS, "", false)
            withTimeout(3_000) { model.state.first { it.credentialsRevision > 0 } }
            refreshJob.join()
            assertEquals(PiHoleState(), model.state.value.piHole)
        }

    @Test
    fun exposesInitialLoadingCurrentMetricsAndSubsequentDockerRefresh() = withMonitor {
        assertNull(model.state.value.docker.inventoryStatus(now))
        assertNull(model.state.value.docker.view(now))
        enqueueRefresh()
        val first = scope.launch(start = CoroutineStart.UNDISPATCHED) { refresh() }
        assertTrue(model.state.value.docker.loading)
        first.join()
        val view = dockerView()
        assertFalse(model.state.value.docker.loading)
        assertEquals(now, model.state.value.docker.lastSuccessfulInventoryAt)
        assertEquals(DockerInventoryStatus.FRESH, view.inventoryStatus)
        assertEquals(DockerInventorySelection.COMPLETE, view.selection)
        assertEquals(2, view.displayedContainers)
        assertEquals(2, view.knownTotalContainers)
        val (stopped, running) = view.containers
        assertEquals(DockerContainerState.STOPPED, stopped.currentState)
        assertEquals(DockerFreshness.UNAVAILABLE, stopped.cpuPercentOfCore.freshness)
        assertEquals(DockerFreshness.UNAVAILABLE, stopped.memoryWorkingSetMiB.freshness)
        assertEquals(DockerContainerState.RUNNING, running.currentState)
        assertEquals(140.0, running.cpuPercentOfCore.currentValue)
        assertEquals(24.0, running.memoryWorkingSetMiB.currentValue)
        assertDashboard(17.0)

        now = now.plusSeconds(15)
        enqueueRefresh(cpu = 0, memory = 25)
        refresh()
        assertEquals(now, model.state.value.docker.lastSuccessfulInventoryAt)
        assertEquals(0.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
        assertEquals(25.0, dockerView().containers.last().memoryWorkingSetMiB.currentValue)
    }

    @Test
    fun dockerFailureRetainsPreviousObservationsUntilSuccessfulReconnection() = withMonitor {
        enqueueRefresh()
        refresh()
        val success = now
        now = now.plusSeconds(10)
        server.enqueue(dashboard(43))
        server.enqueue(MockResponse().setResponseCode(503))
        refresh()

        val docker = model.state.value.docker
        assertNotNull(docker.error)
        assertEquals(success, docker.lastSuccessfulInventoryAt)
        assertEquals(DockerInventoryStatus.UNAVAILABLE, docker.inventoryStatus(now))
        val retained = dockerView()
        assertTrue(retained.isRetained)
        assertNull(retained.containers.last().currentState)
        assertEquals(DockerContainerState.STOPPED, retained.containers.first().lastObservedState)
        assertEquals(140.0, retained.containers.last().cpuPercentOfCore.lastObservedValue)
        assertNull(retained.containers.last().cpuPercentOfCore.currentValue)
        assertDashboard(43.0)

        now = success.plusSeconds(90)
        assertEquals(DockerFreshness.STALE, dockerView().containers.last().cpuPercentOfCore.freshness)
        assertNull(dockerView().containers.last().cpuPercentOfCore.currentValue)

        enqueueRefresh(cpu = 25, memory = 42)
        refresh()
        val recovered = dockerView()
        assertFalse(recovered.isRetained)
        assertEquals(DockerInventoryStatus.FRESH, recovered.inventoryStatus)
        assertEquals(DockerContainerState.RUNNING, recovered.containers.last().currentState)
        assertEquals(25.0, recovered.containers.last().cpuPercentOfCore.currentValue)
        assertEquals(42.0, recovered.containers.last().memoryWorkingSetMiB.currentValue)
        assertNull(model.state.value.docker.error)
        assertEquals(now, model.state.value.docker.lastSuccessfulInventoryAt)
    }

    @Test
    fun slowDockerPhasesShareOneBudgetAndTimeoutRetainsPreviousObservations() = withMonitor(dockerBudgetMillis = 1_400) {
        enqueueRefresh()
        refresh()
        val success = now
        repeat(3) { awaitRequest() }

        now = now.plusSeconds(15)
        server.enqueue(dashboard(43))
        server.enqueue(inventory().setHeadersDelay(950, TimeUnit.MILLISECONDS))
        server.enqueue(resources(cpu = 80).setHeadersDelay(950, TimeUnit.MILLISECONDS))
        val slowRefresh = scope.launch { refresh() }
        awaitRequest()
        awaitRequest()
        assertDashboard(43.0)
        awaitRequest()
        withTimeout(4_000) { slowRefresh.join() }

        val docker = model.state.value.docker
        assertFalse(docker.loading)
        assertEquals("Docker refresh timed out.", docker.error)
        assertEquals(success, docker.lastSuccessfulInventoryAt)
        val retained = dockerView()
        assertTrue(retained.isRetained)
        assertEquals(DockerInventoryStatus.UNAVAILABLE, retained.inventoryStatus)
        val running = retained.containers.last()
        assertEquals(140.0, running.cpuPercentOfCore.lastObservedValue)
        assertNull(running.cpuPercentOfCore.currentValue)
        assertNull(running.currentState)

        enqueueRefresh(cpu = 62)
        withTimeout(4_000) { refresh() }
        assertEquals(62.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
    }

    @Test
    fun inventoryTimeoutWithoutPreviousDataDoesNotStartResourceQuery() = withMonitor(dockerBudgetMillis = 700) {
        server.enqueue(dashboard(43))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        withTimeout(4_000) { refresh() }

        val docker = model.state.value.docker
        assertFalse(docker.loading)
        assertEquals("Docker refresh timed out.", docker.error)
        assertEquals(DockerInventoryStatus.UNAVAILABLE, docker.inventoryStatus(now))
        assertNull(docker.view(now))
        assertEquals(2, server.requestCount)
        assertDashboard(43.0)
    }

    @Test
    fun malformedInventoryEnvelopeRetainsPreviousObservationsAsIncomplete() = withMonitor {
        enqueueRefresh()
        refresh()
        val success = now

        now = now.plusSeconds(15)
        server.enqueue(dashboard(43))
        server.enqueue(MockResponse().setBody("<html>Unexpected response</html>"))
        refresh()

        val view = dockerView()
        assertTrue(view.isRetained)
        assertEquals(DockerInventoryStatus.INCOMPLETE, view.inventoryStatus)
        assertEquals(success, model.state.value.docker.lastSuccessfulInventoryAt)
        assertTrue(view.containers.all { it.currentState == null })
        assertNull(view.containers.last().memoryWorkingSetMiB.currentValue)
        assertEquals(24.0, view.containers.last().memoryWorkingSetMiB.lastObservedValue)
        assertDashboard(43.0)
    }

    @Test
    fun sourceFreshnessUsesExplicitTimeAcrossPauseAndRefreshBoundaries() = withMonitor {
        enqueueRefresh()
        refresh()
        val original = now
        val cached = model.state.value
        now = original.plusSeconds(90).minusMillis(1)
        assertEquals(140.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
        now = original.plusSeconds(90)
        assertEquals(DockerFreshness.STALE, dockerView().containers.last().cpuPercentOfCore.freshness)
        assertNull(dockerView().containers.last().cpuPercentOfCore.currentValue)
        now = original.plusSeconds(180).minusMillis(1)
        assertEquals(DockerContainerState.RUNNING, dockerView().containers.last().currentState)
        now = original.plusSeconds(180)
        assertEquals(DockerInventoryStatus.STALE, dockerView().inventoryStatus)
        assertNull(dockerView().containers.last().currentState)
        assertEquals(cached, model.state.value)
        assertEquals(3, server.requestCount)

        enqueueRefresh(cpu = 8)
        refresh()
        assertEquals(8.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
    }

    @Test
    fun retainedFailedResourcesAgeAcrossRepeatedPartialRefreshes() = withMonitor {
        enqueueRefresh()
        refresh()
        val firstSample = now
        repeat(2) {
            now = now.plusSeconds(15)
            server.enqueue(dashboard(17))
            server.enqueue(inventory())
            server.enqueue(resources(memory = 30 + it, cpuQueryFailed = true))
            refresh()
            val view = dockerView()
            val running = view.containers.last()
            assertFalse(view.isRetained)
            assertEquals(setOf(DockerQueryIssue.QUERY_ERROR), view.issues[DockerQueryPart.CPU])
            assertEquals(DockerContainerState.RUNNING, running.currentState)
            assertEquals(140.0, running.cpuPercentOfCore.lastObservedValue)
            assertEquals(firstSample, running.cpuPercentOfCore.sampleAt)
            assertTrue(running.cpuPercentOfCore.isRetained)
            assertNull(running.cpuPercentOfCore.currentValue)
            assertEquals((30 + it).toDouble(), running.memoryWorkingSetMiB.currentValue)
        }
        now = firstSample.plusSeconds(90)
        assertEquals(DockerFreshness.STALE, dockerView().containers.last().cpuPercentOfCore.freshness)

        enqueueRefresh(cpu = null, memory = 40)
        refresh()
        assertEquals(DockerFreshness.UNAVAILABLE, dockerView().containers.last().cpuPercentOfCore.freshness)
        assertFalse(dockerView().containers.last().cpuPercentOfCore.isRetained)
    }

    @Test
    fun memoryQueryFailureRetainsOnlyMemoryWhileCurrentCpuContinuesUpdating() = withMonitor {
        enqueueRefresh()
        refresh()
        val firstSample = now

        now = now.plusSeconds(15)
        server.enqueue(dashboard(17))
        server.enqueue(inventory())
        server.enqueue(resources(cpu = 75, memoryQueryFailed = true))
        refresh()

        val view = dockerView()
        assertFalse(view.isRetained)
        assertEquals(setOf(DockerQueryIssue.QUERY_ERROR), view.issues[DockerQueryPart.MEMORY])
        val running = view.containers.last()
        assertEquals(75.0, running.cpuPercentOfCore.currentValue)
        assertFalse(running.cpuPercentOfCore.isRetained)
        assertTrue(running.memoryWorkingSetMiB.isRetained)
        assertEquals(24.0, running.memoryWorkingSetMiB.lastObservedValue)
        assertEquals(firstSample, running.memoryWorkingSetMiB.sampleAt)
        assertNull(running.memoryWorkingSetMiB.currentValue)

        now = now.plusSeconds(15)
        enqueueRefresh(cpu = 70, memory = 45)
        refresh()
        assertEquals(45.0, dockerView().containers.last().memoryWorkingSetMiB.currentValue)
        assertFalse(dockerView().containers.last().memoryWorkingSetMiB.isRetained)
    }

    @Test
    fun freshEmptyInventoryReplacesCachedDataWhileUnavailableAndMalformedInventoryAreDistinct() = withMonitor {
        enqueueRefresh()
        refresh()
        val success = now
        now = now.plusSeconds(15)
        server.enqueue(dashboard(17))
        server.enqueue(response("INVENTORY" to JSONObject().put("frames", 10)))
        refresh()
        assertTrue(dockerView().isRetained)
        assertEquals(DockerInventoryStatus.INCOMPLETE, dockerView().inventoryStatus)
        assertEquals(setOf(DockerQueryIssue.INVALID_FRAME), dockerView().issues[DockerQueryPart.INVENTORY])
        assertEquals(success, model.state.value.docker.lastSuccessfulInventoryAt)

        server.enqueue(dashboard(17))
        server.enqueue(response("INVENTORY" to queryFailure()))
        refresh()
        assertEquals(DockerInventoryStatus.UNAVAILABLE, dockerView().inventoryStatus)
        assertTrue(dockerView().isRetained)

        now = now.plusSeconds(15)
        server.enqueue(dashboard(17))
        server.enqueue(inventory(empty = true))
        refresh()
        assertEquals(0, dockerView().displayedContainers)
        assertEquals(0, dockerView().knownTotalContainers)
        assertEquals(DockerInventoryStatus.FRESH, dockerView().inventoryStatus)
        assertFalse(dockerView().isRetained)
        assertEquals(now, model.state.value.docker.lastSuccessfulInventoryAt)
        assertEquals(9, server.requestCount)
    }

    @Test
    fun verifiesTruncationAndUnverifiedSourceTimeFromPartialResults() = withMonitor {
        server.enqueue(dashboard(17))
        server.enqueue(inventory(count = 37))
        server.enqueue(resources(cpu = 9, cpuTimeFailed = true))
        refresh()

        val view = dockerView()
        assertEquals(DockerInventorySelection.TRUNCATED, view.selection)
        assertEquals(37, view.knownTotalContainers)
        assertEquals(32, view.displayedContainers)
        val cpu = view.containers.first().cpuPercentOfCore
        assertEquals(DockerFreshness.UNVERIFIED, cpu.freshness)
        assertEquals(9.0, cpu.lastObservedValue)
        assertNull(cpu.currentValue)
        assertEquals(24.0, view.containers.first().memoryWorkingSetMiB.currentValue)
    }

    @Test
    fun dockerUpdatesWhenDashboardQueryFails() = withMonitor {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(inventory())
        server.enqueue(resources(cpu = 110))
        refresh()
        val state = model.state.value
        assertNotNull(state.cpu.error)
        assertNotNull(state.ram.error)
        assertNotNull(state.disk.error)
        assertNotNull(state.network.error)
        assertEquals(110.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
    }

    @Test
    fun aFailedCpuGroupLeavesOtherDashboardPanelsAndDockerAvailable() = withMonitor {
        server.enqueue(dashboard(17, cpuQueryFailed = true).setResponseCode(400))
        server.enqueue(inventory())
        server.enqueue(resources(cpu = 10))
        refresh()

        val state = model.state.value
        assertNotNull(state.cpu.error)
        assertEquals(60.0, state.ram.data.utilisation?.value)
        assertEquals(1_000.0, state.disk.data.total?.value)
        assertEquals(0.125, state.network.rx?.value)
        assertEquals(10.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
    }

    @Test
    fun rangeChangesClearOnlyHistoryAndDockerRemainsInstantOnly() = withMonitor {
        enqueueRefresh()
        refresh()
        val before = model.state.value
        assertNotNull(before.cpu.history)
        model.selectRange(HistoryRange.ONE_DAY)
        assertEquals(HistoryRange.ONE_DAY, model.state.value.range)
        assertEquals(before.cpu.latest, model.state.value.cpu.latest)
        assertEquals(before.cpu.average, model.state.value.cpu.average)
        assertNull(model.state.value.cpu.history)
        assertNull(model.state.value.ram.history)
        assertNull(model.state.value.disk.history)
        assertNull(model.state.value.network.history)
        assertEquals(before.docker, model.state.value.docker)
        enqueueRefresh()
        refresh()
        val history = requireNotNull(model.state.value.cpu.history)
        assertEquals(HistoryRange.ONE_DAY.duration, java.time.Duration.between(history.from, history.to))
        val state = model.state.value
        assertEquals(history.from, state.ram.history?.from)
        assertEquals(history.from, state.disk.history?.from)
        assertEquals(history.from, state.network.history?.from)
        repeat(6) { index ->
            val request = JSONObject(requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).body.readUtf8())
            if (index % 3 != 0) {
                val queries = request.getJSONArray("queries")
                assertTrue((0 until queries.length()).all {
                    queries.getJSONObject(it).getBoolean("instant") && !queries.getJSONObject(it).getBoolean("range")
                })
            }
        }
    }

    @Test
    fun reselectingTheSharedRangeKeepsLoadedHistoryWithNoNewRequests() = withMonitor {
        model.selectRange(HistoryRange.SIX_HOURS)
        enqueueRefresh()
        refresh()
        val before = model.state.value
        val history = requireNotNull(before.cpu.history)
        val requestCount = server.requestCount

        model.selectRange(HistoryRange.SIX_HOURS)

        assertEquals(HistoryRange.SIX_HOURS, model.state.value.range)
        assertEquals(history, model.state.value.cpu.history)
        assertEquals(before, model.state.value)
        assertEquals(requestCount, server.requestCount)
    }

    @Test
    fun credentialChangesClearDockerAndSkipObsoleteResourceRequest() = withMonitor {
        enqueueRefresh()
        refresh()
        val savedSelection = MonitorDestination.DockerContainerDetails(
            dockerView().containers.first().id, model.state.value.containerNavigationScope,
        )
        repeat(3) { awaitRequest() }
        server.enqueue(dashboard(17))
        server.enqueue(inventory().setHeadersDelay(1, TimeUnit.SECONDS))
        val obsolete = scope.launch { refresh() }
        awaitRequest()
        awaitRequest()
        assertTrue(model.state.value.docker.loading)

        model.saveSettings(store.settings.baseUrl, RefreshInterval.FIFTEEN_SECONDS, "replacement-token", false)
        awaitSettings()
        assertEquals(1, model.state.value.credentialsRevision)
        assertEquals("replacement-token", store.tokenFor(store.settings.baseUrl))
        assertEquals(MonitorDestination.DockerInventory, savedSelection.forCredentialScope(model.state.value.containerNavigationScope))
        assertNull(model.state.value.docker.view(now))
        withTimeout(4_000) { obsolete.join() }
        assertEquals(5, server.requestCount)
        assertEquals(DockerState(), model.state.value.docker)
        assertNull(model.state.value.cpu.latest)

        server.enqueue(dashboard(17))
        server.enqueue(MockResponse().setResponseCode(503))
        refresh()
        assertEquals(DockerInventoryStatus.UNAVAILABLE, model.state.value.docker.inventoryStatus(now))
        assertNull(model.state.value.docker.view(now))
        assertNull(model.state.value.docker.lastSuccessfulInventoryAt)
        repeat(2) { assertEquals("Bearer replacement-token", awaitRequest().getHeader("Authorization")) }

        enqueueRefresh()
        refresh()
        repeat(3) { assertEquals("Bearer replacement-token", awaitRequest().getHeader("Authorization")) }
        val selection = requireNotNull(model.beginCertificateSelection())
        model.finishCertificateSelection(selection, "fixture-alias")
        awaitSettings()
        assertEquals(2, model.state.value.credentialsRevision)
        assertEquals(DockerState(), model.state.value.docker)
        assertTrue(model.state.value.settings.hasClientCertificate)

        model.clearClientCertificate()
        awaitSettings()
        assertEquals(3, model.state.value.credentialsRevision)
        assertEquals(DockerState(), model.state.value.docker)
        assertFalse(model.state.value.settings.hasClientCertificate)

        enqueueRefresh()
        refresh()
        model.saveSettings(server.url("/new").toString(), RefreshInterval.FIFTEEN_SECONDS, "", false)
        awaitSettings()
        assertEquals(4, model.state.value.credentialsRevision)
        assertNull(store.tokenFor(store.settings.baseUrl))
        assertEquals(DockerState(), model.state.value.docker)
    }

    @Test
    fun savedTokenRemovalIsAppliedOnlyWhenSettingsAreSaved() = withMonitor {
        val savedUrl = store.settings.baseUrl
        assertEquals("fixture-token", store.tokenFor(savedUrl))

        model.saveSettings(savedUrl, RefreshInterval.FIFTEEN_SECONDS, "", remove = false)
        awaitSettings()
        assertEquals("fixture-token", store.tokenFor(savedUrl))
        assertTrue(model.state.value.settings.hasToken)

        model.saveSettings(savedUrl, RefreshInterval.FIFTEEN_SECONDS, "", remove = true)
        awaitSettings()

        assertNull(store.tokenFor(savedUrl))
        assertFalse(model.state.value.settings.hasToken)
    }

    @Test
    fun cancellationDuringDockerRefreshClearsLoadingAndAllowsAnotherRefresh() = withMonitor {
        server.enqueue(dashboard(17))
        server.enqueue(inventory().setHeadersDelay(1, TimeUnit.SECONDS))
        val canceled = scope.launch { refresh() }
        awaitRequest()
        awaitRequest()
        assertTrue(model.state.value.docker.loading)
        assertFalse(model.state.value.cpu.loading)
        canceled.cancelAndJoin()

        assertEquals(DockerState(), model.state.value.docker)
        enqueueRefresh(cpu = 37)
        refresh()
        assertEquals(37.0, dockerView().containers.last().cpuPercentOfCore.currentValue)
    }

    private fun withMonitor(
        dockerBudgetMillis: Long = DOCKER_REFRESH_BUDGET_MILLIS,
        piHoleSelector: PiHoleTargetSelector? = null,
        nodeExporterSelector: PiHoleTargetSelector? = PiHoleTargetSelector("node_exporter", "fixture:9100"),
        test: suspend Fixture.() -> Unit,
    ) {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = GrafanaClient(
            OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build(),
        )
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start()
            val identity = ClientIdentity(certificate.keyPair.private, arrayOf(certificate.certificate))
            runBlocking { Fixture(server, client, this, identity, dockerBudgetMillis, piHoleSelector, nodeExporterSelector).test() }
        }
    }

    private class Fixture(
        val server: MockWebServer, client: GrafanaClient, val scope: CoroutineScope, identity: ClientIdentity,
        dockerBudgetMillis: Long,
        piHoleSelector: PiHoleTargetSelector?,
        nodeExporterSelector: PiHoleTargetSelector?,
    ) {
        var now: Instant = Instant.parse("2026-01-02T12:00:00Z")
        val store = TestSettingsStore(server.url("/").toString(), nodeExporterSelector)
        val model = MonitorViewModel(
            store, client, { identity }, { now }, scope,
            dockerRefreshBudgetMillis = dockerBudgetMillis, piHoleSelector = piHoleSelector,
        )

        private val runningId = "a".repeat(64)
        private val nodeLabels: Map<String, String>
            get() = mapOf("job" to store.settings.nodeExporterJob, "instance" to store.settings.nodeExporterInstance)
        private val exporter = mapOf("job" to "cadvisor_docker", "instance" to "cadvisor:8080")
        private val docker = exporter + ("id" to "/system.slice/docker-$runningId.scope")

        fun dockerView(): DockerSnapshotView = requireNotNull(model.state.value.docker.view(now))

        suspend fun awaitRequest() = withContext(Dispatchers.IO) {
            requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        }

        suspend fun awaitSettings() = withTimeout(3_000) { model.state.first { !it.busy } }

        suspend fun refresh() = model.refresh(model.state.value.range)

        fun enqueueRefresh(cpu: Int? = 140, memory: Int = 24) {
            server.enqueue(dashboard(17))
            server.enqueue(inventory())
            server.enqueue(resources(cpu, memory))
        }

        fun piHoleResponse(status: Int = 1, queries: Int = 12, percentage: Double = 81.5): MockResponse {
            val labels = mapOf("job" to "fixture_pihole", "instance" to "fixture:9100")
            return response(
                "PH_STATUS" to result(frame(status, labels)),
                "PH_STATUS_TIME" to result(frame(now.epochSecond, labels)),
                "PH_QUERIES_TODAY" to result(frame(queries, labels)),
                "PH_QUERIES_TODAY_TIME" to result(frame(now.epochSecond, labels)),
                "PH_ADS_PERCENTAGE" to result(frame(percentage, labels)),
                "PH_ADS_PERCENTAGE_TIME" to result(frame(now.epochSecond, labels)),
                "PH_EXPORTER_UP" to result(frame(1, labels)),
                "PH_EXPORTER_UP_TIME" to result(frame(now.epochSecond, labels)),
            )
        }

        fun assertDashboard(cpu: Double) {
            val state = model.state.value
            assertEquals(cpu, state.cpu.latest?.value)
            assertEquals(60.0, state.ram.data.utilisation?.value)
            assertEquals(1_000.0, state.disk.data.total?.value)
            assertEquals(0.125, state.network.rx?.value)
            assertNull(state.cpu.error)
            assertNull(state.ram.error)
            assertNull(state.disk.error)
            assertNull(state.network.error)
        }

        fun dashboard(cpu: Int, cpuQueryFailed: Boolean = false) = response(
            "B" to if (cpuQueryFailed) queryFailure() else result(frame(cpu)),
            "G" to result(frame(60)),
            "N" to result(frame(1_000, ROOT_FILESYSTEM_LABELS)),
            "T" to result(frame(0.125, ETHERNET_LABELS)),
        )

        fun inventory(empty: Boolean = false, count: Int = 2): MockResponse {
            val frames = when {
                empty -> emptyList()
                count == 2 -> listOf(inventoryRow(runningId, "web"), inventoryRow("b".repeat(64), "db", "exited"))
                else -> listOf(inventoryRow(runningId, "aaa")) +
                    (1 until count).map { inventoryRow(it.toString(16).padStart(64, '0'), "web") }
            }
            return response(
                "INVENTORY" to result(*frames.toTypedArray()),
                "INVENTORY_LAST_SUCCESS" to result(frame(now.epochSecond, nodeLabels)),
                "CADVISOR_UP" to result(frame(1, exporter)),
                "CADVISOR_SAMPLE_TIME" to result(frame(now.epochSecond, exporter)),
            )
        }

        fun resources(
            cpu: Int? = 140,
            memory: Int = 24,
            cpuQueryFailed: Boolean = false,
            cpuTimeFailed: Boolean = false,
            memoryQueryFailed: Boolean = false,
        ): MockResponse {
            val cpuLabels = docker + ("cpu" to "total")
            val cpuValues = cpu?.let { result(frame(it, cpuLabels)) } ?: result()
            return response(
                "CPU" to if (cpuQueryFailed) queryFailure() else cpuValues,
                "CPU_SAMPLE_TIME" to if (cpuTimeFailed) queryFailure() else result(frame(now.epochSecond, cpuLabels)),
                "MEMORY" to if (memoryQueryFailed) queryFailure() else result(frame(memory, docker)),
                "MEMORY_SAMPLE_TIME" to result(frame(now.epochSecond, docker)),
            ).setResponseCode(if (cpuQueryFailed || cpuTimeFailed || memoryQueryFailed) 400 else 200)
        }

        private fun inventoryRow(id: String, name: String, state: String = "running") =
            frame(1, nodeLabels + mapOf("container_id" to id, "name" to name, "state" to state))

        private fun frame(value: Number, labels: Map<String, String> = emptyMap()): JSONObject {
            val fields = JSONArray()
                .put(JSONObject().put("type", "time"))
                .put(JSONObject().put("type", "number").put("labels", JSONObject(labels)))
            val columns = JSONArray().put(JSONArray().put(now.toEpochMilli())).put(JSONArray().put(value))
            return JSONObject().put("schema", JSONObject().put("fields", fields))
                .put("data", JSONObject().put("values", columns))
        }
    }

    private class TestSettingsStore(url: String, nodeExporterSelector: PiHoleTargetSelector?) : MonitorSettingsStore {
        var settings = Settings(
            baseUrl = url, hasToken = true,
            nodeExporterJob = nodeExporterSelector?.job.orEmpty(), nodeExporterInstance = nodeExporterSelector?.instance.orEmpty(),
        )
            private set

        private var token: String? = "fixture-token"
        override fun read() = settings
        private var savedAlias: String? = null
        override fun certificateAliasFor(url: String): String? = savedAlias.takeIf { url == settings.baseUrl }
        override suspend fun saveCertificateAlias(url: String, alias: String?) {
            savedAlias = alias
            settings = settings.copy(hasClientCertificate = alias != null)
        }
        override suspend fun tokenFor(url: String) = token.takeIf { url == settings.baseUrl }
        override suspend fun save(
            url: String,
            refresh: RefreshInterval,
            replacement: String?,
            remove: Boolean,
            nodeExporterJob: String?,
            nodeExporterInstance: String?,
            piHoleJob: String?,
            piHoleInstance: String?,
        ) {
            token = replacement ?: token.takeUnless { url != settings.baseUrl || remove }
            settings = Settings(
                baseUrl = url,
                refresh = refresh,
                hasToken = token != null,
                nodeExporterJob = nodeExporterJob.orEmpty(),
                nodeExporterInstance = nodeExporterInstance.orEmpty(),
                piHoleJob = piHoleJob.orEmpty(),
                piHoleInstance = piHoleInstance.orEmpty(),
            )
        }
    }

    private companion object {
        fun result(vararg frames: JSONObject): JSONObject = JSONObject().put("frames", JSONArray(frames.toList()))
        fun queryFailure(): JSONObject = JSONObject().put("status", 400).put("error", "fixture")
        fun response(vararg results: Pair<String, JSONObject>): MockResponse =
            MockResponse().setBody(JSONObject().put("results", JSONObject(results.toMap())).toString())
    }
}
