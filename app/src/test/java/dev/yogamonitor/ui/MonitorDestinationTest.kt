package dev.yogamonitor.ui

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorDestinationTest {
    private val scope = UUID(0, 1)
    private val container = MonitorDestination.DockerContainerDetails("a".repeat(64), scope)

    @Test
    fun fullContainerIdAndSettingsReturnSurviveSaveAndRestore() {
        assertEquals("docker/container/$scope/${container.id}", container.savedRoute())
        assertEquals(container, MonitorDestination.restore(container.savedRoute()).forCredentialScope(scope))
        assertEquals(MonitorDestination.DockerInventory, container.backDestination())
        val settings = MonitorDestination.Settings(container)
        assertEquals(container, MonitorDestination.restore(settings.savedRoute()).forCredentialScope(scope).backDestination())
    }

    @Test
    fun invalidContainerRoutesFallBackToInventory() {
        for (key in listOf("$scope/abc123", "$scope/${"z".repeat(64)}", "invalid/${container.id}", "$scope/${container.id}/extra")) {
            assertEquals(MonitorDestination.DockerInventory, MonitorDestination.restore("docker/container/$key"))
        }
    }

    @Test
    fun restoredContainerCannotCarryOverToAnotherCredentialScope() {
        val newScope = UUID(0, 2)
        assertEquals(MonitorDestination.DockerInventory, MonitorDestination.restore(container.savedRoute()).forCredentialScope(newScope))
        val settings = MonitorDestination.Settings(container)
        assertEquals(
            MonitorDestination.Settings(MonitorDestination.DockerInventory),
            MonitorDestination.restore(settings.savedRoute()).forCredentialScope(newScope),
        )
    }
    @Test
    fun rootDashboardLeavesSystemBackToAndroid() {
        assertNull(MonitorDestination.Dashboard.backDestination())
    }

    @Test
    fun settingsReturnsToItsMonitoringDestination() {
        val settings = MonitorDestination.Settings(MonitorDestination.Dashboard)
        assertEquals(MonitorDestination.Dashboard, settings.backDestination())
    }

    @Test
    fun savedRoutesRestoreTheDestinationAndSettingsReturnTarget() {
        val dashboard = MonitorDestination.Dashboard
        val settings = MonitorDestination.Settings(dashboard)
        assertEquals("dashboard", dashboard.savedRoute())
        assertEquals("settings/dashboard", settings.savedRoute())
        assertEquals(dashboard, MonitorDestination.restore(dashboard.savedRoute()))
        val restored = MonitorDestination.restore(settings.savedRoute())
        assertEquals(settings, restored)
        assertEquals(dashboard, restored.backDestination())
    }

    @Test
    fun invalidSavedRoutesFallBackToRootDashboard() {
        for (route in listOf("", "settings", "settings/", "settings/settings/dashboard", "settings/missing", "missing")) {
            val restored = MonitorDestination.restore(route)
            assertEquals(MonitorDestination.Dashboard, restored)
            assertNull(restored.backDestination())
        }
    }

    @Test
    fun cpuDetailsRestoreAndReturnToDashboard() {
        val cpu = MonitorDestination.CpuDetails
        assertEquals("cpu", cpu.savedRoute())
        assertEquals(cpu, MonitorDestination.restore(cpu.savedRoute()))
        assertEquals(MonitorDestination.Dashboard, cpu.backDestination())
    }

    @Test
    fun restoringSettingsFromCpuReturnsToCpuThenDashboard() {
        val settings = MonitorDestination.Settings(MonitorDestination.CpuDetails)
        assertEquals("settings/cpu", settings.savedRoute())
        val restored = MonitorDestination.restore(settings.savedRoute())
        assertEquals(settings, restored)
        val cpu = restored.backDestination()
        assertEquals(MonitorDestination.CpuDetails, cpu)
        assertEquals(MonitorDestination.Dashboard, cpu?.backDestination())
    }

    @Test
    fun ramDetailsAndItsSettingsReturnTargetSurviveRouteRestoration() {
        val ram = MonitorDestination.RamDetails
        assertEquals("ram", ram.savedRoute())
        assertEquals(ram, MonitorDestination.restore(ram.savedRoute()))
        assertEquals(MonitorDestination.Dashboard, ram.backDestination())

        val settings = MonitorDestination.Settings(ram)
        assertEquals("settings/ram", settings.savedRoute())
        assertEquals(ram, MonitorDestination.restore(settings.savedRoute()).backDestination())
    }

    @Test
    fun rootDiskDetailsAndItsSettingsReturnTargetSurviveRouteRestoration() {
        val disk = MonitorDestination.DiskDetails
        assertEquals("disk", disk.savedRoute())
        assertEquals(disk, MonitorDestination.restore(disk.savedRoute()))
        assertEquals(MonitorDestination.Dashboard, disk.backDestination())

        val settings = MonitorDestination.Settings(disk)
        assertEquals("settings/disk", settings.savedRoute())
        val restored = MonitorDestination.restore(settings.savedRoute())
        assertEquals(settings, restored)
        assertEquals(disk, restored.backDestination())
    }

    @Test
    fun networkDetailsAndItsSettingsReturnTargetSurviveRouteRestoration() {
        val network = MonitorDestination.NetworkDetails
        assertEquals("network", network.savedRoute())
        assertEquals(network, MonitorDestination.restore(network.savedRoute()))
        assertEquals(MonitorDestination.Dashboard, network.backDestination())
        val settings = MonitorDestination.Settings(network)
        assertEquals("settings/network", settings.savedRoute())
        val restored = MonitorDestination.restore(settings.savedRoute())
        assertEquals(settings, restored)
        assertEquals(network, restored.backDestination())
    }

    @Test
    fun dockerInventoryAndItsSettingsReturnTargetSurviveRouteRestoration() {
        val inventory = MonitorDestination.DockerInventory
        assertEquals("docker", inventory.savedRoute())
        assertEquals(inventory, MonitorDestination.restore(inventory.savedRoute()))
        assertEquals(MonitorDestination.Dashboard, inventory.backDestination())
        val settings = MonitorDestination.Settings(inventory)
        assertEquals("settings/docker", settings.savedRoute())
        val restored = MonitorDestination.restore(settings.savedRoute())
        assertEquals(settings, restored)
        assertEquals(inventory, restored.backDestination())
    }
}
