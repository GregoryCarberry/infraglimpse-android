package dev.yogamonitor.ui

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

    data class Settings(val returnTo: Monitoring) : MonitorDestination

    fun backDestination(): Monitoring? = when (this) {
        Dashboard -> null
        CpuDetails, RamDetails, DiskDetails, NetworkDetails, DockerInventory -> Dashboard
        is Settings -> returnTo
    }

    fun savedRoute(): String = when (this) {
        is Monitoring -> routeKey
        is Settings -> SETTINGS_PREFIX + returnTo.routeKey
    }

    companion object {
        private const val SETTINGS_PREFIX = "settings/"

        fun restore(route: String): MonitorDestination {
            val monitoring = when (route.removePrefix(SETTINGS_PREFIX)) {
                Dashboard.routeKey -> Dashboard
                CpuDetails.routeKey -> CpuDetails
                RamDetails.routeKey -> RamDetails
                DiskDetails.routeKey -> DiskDetails
                NetworkDetails.routeKey -> NetworkDetails
                DockerInventory.routeKey -> DockerInventory
                else -> return Dashboard
            }
            return if (route.startsWith(SETTINGS_PREFIX)) Settings(monitoring) else monitoring
        }
    }
}
