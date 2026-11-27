package dev.yogamonitor.ui

import dev.yogamonitor.data.CONTAINER_ID
import java.util.UUID

internal sealed interface MonitorDestination {
    sealed interface Monitoring : MonitorDestination {
        val routeKey: String
    }

    data object Dashboard : Monitoring {
        override val routeKey = "dashboard"
    }

    data object CpuDetails : Monitoring {
        override val routeKey = "cpu"
    }

    data object RamDetails : Monitoring {
        override val routeKey = "ram"
    }

    data object DiskDetails : Monitoring {
        override val routeKey = "disk"
    }

    data object NetworkDetails : Monitoring {
        override val routeKey = "network"
    }

    data object DockerInventory : Monitoring {
        override val routeKey = "docker"
    }

    data class DockerContainerDetails(val id: String, val credentialScope: UUID) : Monitoring {
        init {
            require(CONTAINER_ID.matches(id))
        }

        override val routeKey = "$CONTAINER_PREFIX$credentialScope/$id"
    }

    data class Settings(val returnTo: Monitoring) : MonitorDestination

    fun backDestination(): Monitoring? = when (this) {
        Dashboard -> null
        CpuDetails, RamDetails, DiskDetails, NetworkDetails, DockerInventory -> Dashboard
        is DockerContainerDetails -> DockerInventory
        is Settings -> returnTo
    }

    fun forCredentialScope(scope: UUID): MonitorDestination = when (this) {
        is Monitoring -> validatedSelection(scope)
        is Settings -> Settings(returnTo.validatedSelection(scope))
    }

    private fun Monitoring.validatedSelection(scope: UUID): Monitoring =
        if (this is DockerContainerDetails && credentialScope != scope) DockerInventory else this

    fun savedRoute(): String = when (this) {
        is Monitoring -> routeKey
        is Settings -> SETTINGS_PREFIX + returnTo.routeKey
    }

    companion object {
        private const val SETTINGS_PREFIX = "settings/"
        private const val CONTAINER_PREFIX = "docker/container/"

        fun restore(route: String): MonitorDestination {
            val monitoring = when (route.removePrefix(SETTINGS_PREFIX)) {
                Dashboard.routeKey -> Dashboard
                CpuDetails.routeKey -> CpuDetails
                RamDetails.routeKey -> RamDetails
                DiskDetails.routeKey -> DiskDetails
                NetworkDetails.routeKey -> NetworkDetails
                DockerInventory.routeKey -> DockerInventory
                else -> restoreContainer(route.removePrefix(SETTINGS_PREFIX)) ?: return Dashboard
            }
            return if (route.startsWith(SETTINGS_PREFIX)) Settings(monitoring) else monitoring
        }

        private fun restoreContainer(route: String): Monitoring? {
            if (!route.startsWith(CONTAINER_PREFIX)) return null
            val parts = route.removePrefix(CONTAINER_PREFIX).split('/')
            if (parts.size != 2 || !CONTAINER_ID.matches(parts[1])) return DockerInventory
            val scope = runCatching { UUID.fromString(parts[0]) }.getOrNull() ?: return DockerInventory
            return DockerContainerDetails(parts[1], scope)
        }
    }
}
