package dev.yogamonitor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorDestinationTest {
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
