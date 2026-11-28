package dev.yogamonitor.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.yogamonitor.data.ClientIdentity
import dev.yogamonitor.data.ConnectionResult
import dev.yogamonitor.data.DiskData
import dev.yogamonitor.data.DockerInventoryStatus
import dev.yogamonitor.data.DockerSnapshot
import dev.yogamonitor.data.DockerSnapshotView
import dev.yogamonitor.data.MetricGroup
import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.GrafanaDashboardResult
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.data.PiHoleState
import dev.yogamonitor.data.PiHoleTargetSelector
import dev.yogamonitor.data.GrafanaPiHoleQuery
import dev.yogamonitor.data.GrafanaPiHoleResult
import dev.yogamonitor.data.RamData
import dev.yogamonitor.data.GrafanaClient
import dev.yogamonitor.data.GrafanaDashboardQuery
import dev.yogamonitor.data.GrafanaDockerQuery
import dev.yogamonitor.data.GrafanaDockerResult
import dev.yogamonitor.data.MonitorSettingsStore
import dev.yogamonitor.data.RefreshInterval
import dev.yogamonitor.data.Settings
import dev.yogamonitor.data.SettingsStore
import dev.yogamonitor.data.isGrafanaToken
import dev.yogamonitor.data.loadKeyChainIdentity
import dev.yogamonitor.data.parseGrafanaUrl
import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.metrics.MetricSeries
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl

internal class CertificateSelection(val url: HttpUrl, val currentAlias: String?)

internal data class MetricHistory(
    val from: Instant,
    val to: Instant,
    val step: Duration,
    val peakBucket: Duration?,
    val points: List<MetricPoint>,
)

internal data class CpuState(
    val history: MetricHistory? = null,
    val latest: MetricReading? = null,
    val average: MetricReading? = null,
    val updatedAt: Instant? = null,
    val failed: Set<GrafanaQueryPart> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class RamState(
    val history: MetricHistory? = null,
    val data: RamData = RamData(),
    val updatedAt: Instant? = null,
    val failed: Set<GrafanaQueryPart> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class DiskState(
    val history: MetricHistory? = null,
    val data: DiskData = DiskData(),
    val updatedAt: Instant? = null,
    val failed: Set<GrafanaQueryPart> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class NetworkHistory(
    val from: Instant,
    val to: Instant,
    val step: Duration,
    val series: List<MetricSeries>,
)

internal data class NetworkState(
    val history: NetworkHistory? = null,
    val rx: MetricReading? = null,
    val tx: MetricReading? = null,
    val updatedAt: Instant? = null,
    val failed: Set<GrafanaQueryPart> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class DockerState(
    private val result: GrafanaDockerResult? = null,
    private val lastSuccessfulInventory: DockerSnapshot? = null,
    val lastSuccessfulInventoryAt: Instant? = null,
    val loading: Boolean = false,
    val error: String? = null,
) {
    fun inventoryStatus(now: Instant): DockerInventoryStatus? = when (val attempt = result) {
        is GrafanaDockerResult.Data -> attempt.snapshot.inventoryStatus(now)
        is GrafanaDockerResult.Failure -> if (attempt.reason == ConnectionResult.UNEXPECTED_RESPONSE) {
            DockerInventoryStatus.INCOMPLETE
        } else {
            DockerInventoryStatus.UNAVAILABLE
        }
        null -> DockerInventoryStatus.UNAVAILABLE.takeIf { error != null }
    }

    // Project from source timestamps whenever consumed, including after a pause in refreshes.
    fun view(now: Instant): DockerSnapshotView? {
        val status = inventoryStatus(now) ?: return null
        val latest = (result as? GrafanaDockerResult.Data)?.snapshot?.view(now, retained = false)
        val inventoryUnavailable = status == DockerInventoryStatus.UNAVAILABLE ||
            status == DockerInventoryStatus.INCOMPLETE || status == DockerInventoryStatus.UNVERIFIED
        if (latest != null && (!inventoryUnavailable || latest.containers.isNotEmpty())) return latest
        return lastSuccessfulInventory?.view(now, retained = true)?.copy(
            inventoryStatus = status, issues = latest?.issues.orEmpty(), resourceFailure = latest?.resourceFailure,
        ) ?: latest
    }

    fun updated(result: GrafanaDockerResult, now: Instant, error: String?): DockerState {
        val snapshot = (result as? GrafanaDockerResult.Data)?.snapshot
        val latest = snapshot?.retainFailedResources(lastSuccessfulInventory)
        val successful = latest?.takeIf { it.inventoryStatus(now) == DockerInventoryStatus.FRESH }
        return DockerState(
            result = latest?.let { GrafanaDockerResult.Data(it) } ?: result,
            lastSuccessfulInventory = successful ?: lastSuccessfulInventory,
            lastSuccessfulInventoryAt = if (successful == null) lastSuccessfulInventoryAt else now,
            error = error,
        )
    }

    fun inaccessible(message: String) = copy(result = null, loading = false, error = message)
}

internal data class MonitorState(
    val settings: Settings,
    val range: HistoryRange = HistoryRange.ONE_HOUR,
    val cpu: CpuState = CpuState(),
    val ram: RamState = RamState(),
    val disk: DiskState = DiskState(),
    val network: NetworkState = NetworkState(),
    val docker: DockerState = DockerState(),
    val nodeExporterSelector: PiHoleTargetSelector? = null,
    val piHole: PiHoleState = PiHoleState(),
    val piHoleSelector: PiHoleTargetSelector? = null,
    val piHoleConfigured: Boolean = false,
    val credentialsRevision: Int = 0,
    // Save routes across rotation without reusing selections in a new ViewModel or credential context.
    val containerNavigationScope: UUID = UUID.randomUUID(),
    val busy: Boolean = false,
    val message: String? = null,
)

internal const val DOCKER_REFRESH_BUDGET_MILLIS = 11_000L
internal const val PIHOLE_REFRESH_BUDGET_MILLIS = 3_000L

internal class MonitorViewModel(
    private val store: MonitorSettingsStore,
    private val grafana: GrafanaClient,
    private val loadIdentity: suspend (String) -> ClientIdentity?,
    private val now: () -> Instant,
    scope: CoroutineScope,
    private val dockerRefreshBudgetMillis: Long = DOCKER_REFRESH_BUDGET_MILLIS,
    private val piHoleSelector: PiHoleTargetSelector? = null,
    private val nodeExporterSelector: PiHoleTargetSelector? = null,
    internal val piHoleFreshness: Duration = Duration.ofSeconds(45),
    private val piHoleRefreshBudgetMillis: Long = PIHOLE_REFRESH_BUDGET_MILLIS,
) : ViewModel(scope) {
    constructor(application: Application) : this(
        SettingsStore(application),
        GrafanaClient(),
        { alias -> loadKeyChainIdentity(application, alias) },
        Instant::now,
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )

    private val grafanaRequest = Mutex()
    private var pendingSelection: CertificateSelection? = null
    private val initialSettings = store.read()
    private val initialNodeExporterSelector = nodeExporterSelector ?: initialSettings.nodeExporterSelector
    private val initialPiHoleSelector = piHoleSelector ?: initialSettings.piHoleSelector
    private val mutableState = MutableStateFlow(
        MonitorState(
            initialSettings,
            nodeExporterSelector = initialNodeExporterSelector,
            piHoleSelector = initialPiHoleSelector,
            piHoleConfigured = initialPiHoleSelector != null,
        ),
    )
    val state = mutableState.asStateFlow()

    fun selectRange(range: HistoryRange) {
        mutableState.update {
            if (it.range == range) it
            else it.copy(
                range = range,
                cpu = it.cpu.copy(history = null), ram = it.ram.copy(history = null),
                disk = it.disk.copy(history = null), network = it.network.copy(history = null),
            )
        }
    }

    suspend fun refresh(range: HistoryRange) = grafanaRequest.withLock {
        if (state.value.range != range) return@withLock
        val startingState = state.value
        val revision = startingState.credentialsRevision
        val previousCpu = startingState.cpu
        val previousRam = startingState.ram
        val previousDisk = startingState.disk
        val previousNetwork = startingState.network
        val previousDocker = startingState.docker
        val previousPiHole = startingState.piHole
        mutableState.update {
            it.copy(
                cpu = previousCpu.copy(loading = true),
                ram = previousRam.copy(loading = true), disk = previousDisk.copy(loading = true),
                network = previousNetwork.copy(loading = true),
                docker = previousDocker.copy(loading = startingState.nodeExporterSelector != null),
                piHole = if (startingState.piHoleSelector == null) previousPiHole else previousPiHole.copy(loading = true),
            )
        }
        data class LivePanels(val cpu: CpuState, val ram: RamState, val disk: DiskState, val network: NetworkState)

        fun failed(message: String) = LivePanels(
            previousCpu.copy(loading = false, error = message),
            previousRam.copy(loading = false, error = message),
            previousDisk.copy(loading = false, error = message),
            previousNetwork.copy(loading = false, error = message),
        )

        fun applyLivePanels(panels: LivePanels) {
            mutableState.update {
                if (it.range != range || it.credentialsRevision != revision) it else
                    it.copy(cpu = panels.cpu, ram = panels.ram, disk = panels.disk, network = panels.network)
            }
        }

        fun applyDocker(docker: DockerState) {
            mutableState.update {
                if (it.credentialsRevision != revision) it else it.copy(docker = docker)
            }
        }

        fun applyPiHole(piHole: PiHoleState) {
            mutableState.update {
                if (it.credentialsRevision != revision) it else it.copy(piHole = piHole)
            }
        }

        try {
            val saved = withSettingsErrors(onError = { message ->
                applyLivePanels(failed(message))
                applyDocker(previousDocker.inaccessible(message))
                null
            }) { loadGrafanaCredentials() }
            currentCoroutineContext().ensureActive()
            if (saved == null || state.value.credentialsRevision != revision) return@withLock

            val panels = if (startingState.nodeExporterSelector == null) {
                failed("Configure the Node Exporter target in Settings to load dashboard metrics.")
            } else withSettingsErrors(onError = ::failed) {
                val query = GrafanaDashboardQuery(range, now(), startingState.nodeExporterSelector)
                when (val result = grafana.queryDashboard(saved.url, saved.token, saved.identity, query)) {
                    is GrafanaDashboardResult.Data -> {
                        val updatedAt = now()
                        val cpu = if (result.allReturnedFailed(MetricGroup.CPU)) {
                            previousCpu.copy(loading = false, error = "Grafana could not run the CPU queries.")
                        } else {
                            CpuState(
                                history = MetricHistory(query.from, query.to, query.step, query.peakBucket, result.cpu.points),
                                latest = result.cpu.latest,
                                average = result.cpu.average,
                                updatedAt = updatedAt,
                                failed = result.failed,
                            )
                        }
                        val ram = if (result.allReturnedFailed(MetricGroup.RAM)) {
                            previousRam.copy(loading = false, error = "Grafana could not run the RAM queries.")
                        } else {
                            RamState(
                                history = MetricHistory(query.from, query.to, query.step, null, result.ram.points),
                                data = result.ram,
                                updatedAt = updatedAt,
                                failed = result.failed,
                            )
                        }
                        val disk = if (result.allReturnedFailed(MetricGroup.DISK)) {
                            previousDisk.copy(loading = false, error = "Grafana could not run the disk queries.")
                        } else {
                            DiskState(
                                history = MetricHistory(query.from, query.to, query.step, null, result.disk.points),
                                data = result.disk,
                                updatedAt = updatedAt,
                                failed = result.failed,
                            )
                        }
                        val network = if (result.allReturnedFailed(MetricGroup.NETWORK)) {
                            previousNetwork.copy(loading = false, error = "Grafana could not run the network queries.")
                        } else {
                            NetworkState(
                                history = NetworkHistory(
                                    query.from, query.to, query.step,
                                    listOf(
                                        MetricSeries("RX", result.network.rx.points),
                                        MetricSeries("TX", result.network.tx.points),
                                    ),
                                ),
                                rx = result.network.rx.latest,
                                tx = result.network.tx.latest,
                                updatedAt = updatedAt,
                                failed = result.failed,
                            )
                        }
                        LivePanels(cpu, ram, disk, network)
                    }
                    is GrafanaDashboardResult.Failure -> failed(result.reason.failureMessage())
                }
            }
            currentCoroutineContext().ensureActive()
            applyLivePanels(panels)
            if (state.value.credentialsRevision != revision) return@withLock

            val docker = if (startingState.nodeExporterSelector == null) {
                previousDocker.inaccessible("Configure the Node Exporter target in Settings to load Docker data.")
            } else withSettingsErrors(onError = previousDocker::inaccessible) {
                val result = withTimeoutOrNull(dockerRefreshBudgetMillis) {
                    grafana.queryDocker(saved.url, saved.token, saved.identity, GrafanaDockerQuery(now(), startingState.nodeExporterSelector)) {
                        state.value.credentialsRevision == revision
                    }
                } ?: return@withSettingsErrors previousDocker.inaccessible("Docker refresh timed out.")
                val completedAt = now()
                val error = when (result) {
                    is GrafanaDockerResult.Failure -> result.reason.failureMessage()
                    is GrafanaDockerResult.Data -> result.snapshot.resourceFailure?.failureMessage()
                        ?: when (result.snapshot.inventoryStatus(completedAt)) {
                            DockerInventoryStatus.UNAVAILABLE -> "Grafana could not load Docker inventory."
                            DockerInventoryStatus.INCOMPLETE -> "Grafana returned incomplete Docker inventory."
                            else -> null
                        }
                }
                previousDocker.updated(result, completedAt, error)
            }
            currentCoroutineContext().ensureActive()
            applyDocker(docker)
            if (startingState.piHoleSelector != null) {
                val piHole = withTimeoutOrNull(piHoleRefreshBudgetMillis) {
                    grafana.queryPiHole(
                        saved.url, saved.token, saved.identity,
                        GrafanaPiHoleQuery(now(), startingState.piHoleSelector, piHoleFreshness),
                    )
                }?.let { previousPiHole.updated(it).copy(loading = false) }
                    ?: previousPiHole.updated(GrafanaPiHoleResult.Failure(ConnectionResult.NETWORK_ERROR))
                        .copy(loading = false)
                currentCoroutineContext().ensureActive()
                applyPiHole(piHole)
            }
        } finally {
            mutableState.update {
                if (it.credentialsRevision != revision) it else it.copy(
                    cpu = it.cpu.copy(loading = false), ram = it.ram.copy(loading = false),
                    disk = it.disk.copy(loading = false), network = it.network.copy(loading = false),
                    docker = it.docker.copy(loading = false),
                    piHole = it.piHole.copy(loading = false),
                )
            }
        }
    }

    fun saveSettings(
        url: String,
        refresh: RefreshInterval,
        token: String,
        remove: Boolean,
        nodeExporterJob: String? = null,
        nodeExporterInstance: String? = null,
        piHoleJob: String = "",
        piHoleInstance: String = "",
    ) {
        val baseUrl = if (url.isBlank()) "" else parseGrafanaUrl(url)?.toString()
        val replacement = token.trim().ifEmpty { null }
        if (baseUrl == null) {
            mutableState.update { it.copy(message = "Enter an HTTPS base URL without credentials, a query, or a fragment.") }
            return
        }
        if (replacement != null && (baseUrl.isEmpty() || !isGrafanaToken(replacement))) {
            mutableState.update { it.copy(message = "A valid token requires a Grafana URL and printable characters without spaces.") }
            return
        }
        val job = piHoleJob.trim()
        val instance = piHoleInstance.trim()
        val savedNodeJob = state.value.settings.nodeExporterJob
        val savedNodeInstance = state.value.settings.nodeExporterInstance
        val nodeJob = (nodeExporterJob ?: savedNodeJob).trim()
        val nodeInstance = (nodeExporterInstance ?: savedNodeInstance).trim()
        if ((nodeJob.isEmpty()) != (nodeInstance.isEmpty())) {
            mutableState.update { it.copy(message = "Enter both Node Exporter selectors, or clear both to disable dashboard monitoring.") }
            return
        }
        val nodeSelector = if (nodeJob.isEmpty()) null else runCatching {
            PiHoleTargetSelector(nodeJob, nodeInstance)
        }.getOrElse {
            mutableState.update { it.copy(message = "Enter valid Node Exporter selectors, or clear both to disable dashboard monitoring.") }
            return
        }
        if ((job.isEmpty()) != (instance.isEmpty())) {
            mutableState.update { it.copy(message = "Enter both Pi-hole Prometheus selectors, or clear both to disable monitoring.") }
            return
        }
        val selector = if (job.isEmpty()) null else runCatching { PiHoleTargetSelector(job, instance) }.getOrElse {
            mutableState.update { it.copy(message = "Enter valid Pi-hole Prometheus selectors, or clear both to disable monitoring.") }
            return
        }
        settingsAction {
            store.save(
                baseUrl, refresh, replacement, remove,
                nodeSelector?.job, nodeSelector?.instance,
                selector?.job, selector?.instance,
            )
            val selectorChanged = state.value.piHoleSelector != selector || state.value.nodeExporterSelector != nodeSelector
            if (state.value.settings.baseUrl != baseUrl || replacement != null || remove || selectorChanged) {
                clearLiveMetrics(nodeSelector, selector)
            }
            "Settings saved."
        }
    }

    fun checkConnection() = settingsAction {
        val check = grafanaRequest.withLock {
            val saved = loadGrafanaCredentials()
            grafana.checkAccess(saved.url, saved.token, saved.identity)
        }
        when (check) {
            ConnectionResult.VERIFIED -> if (!state.value.settings.hasClientCertificate) {
                "Grafana API access verified."
            } else {
                "Client certificate and Grafana API access verified."
            }
            ConnectionResult.UNEXPECTED_RESPONSE -> "The server did not return Grafana organization details."
            else -> check.failureMessage()
        }
    }

    private suspend fun loadGrafanaCredentials(): SavedGrafanaCredentials {
        val url = parseGrafanaUrl(store.read().baseUrl)
            ?: throw GrafanaSettingsException("Save a Grafana URL in Settings to load live metrics.")
        val token = store.tokenFor(url.toString())
            ?: throw GrafanaSettingsException("Save a Grafana Viewer token in Settings to load live metrics.")
        val identity = store.certificateAliasFor(url.toString())?.let { alias ->
            loadIdentity(alias) ?: throw GrafanaSettingsException(CERTIFICATE_UNAVAILABLE)
        }
        return SavedGrafanaCredentials(url, token, identity)
    }

    private fun ConnectionResult.failureMessage(): String = when (this) {
        ConnectionResult.TOKEN_REJECTED -> "Grafana or the access gateway rejected the credentials."
        ConnectionResult.ACCESS_DENIED -> if (state.value.settings.hasClientCertificate) {
            "Access was denied. Check that the selected certificate is allowed and the token has Viewer access."
        } else {
            "Access was denied. Select a client certificate if the server requires one."
        }
        ConnectionResult.REDIRECTED -> "The server redirected the request. Check the base URL and access policy."
        ConnectionResult.UNEXPECTED_RESPONSE -> "Grafana returned an unexpected metrics response."
        ConnectionResult.QUERY_ERROR -> "Grafana could not run the metrics queries. Check the Prometheus data source."
        ConnectionResult.NETWORK_ERROR -> "Could not reach Grafana. Check the URL and network connection."
        ConnectionResult.TLS_ERROR -> "TLS failed. Check the server certificate and the gateway’s client certificate settings."
        ConnectionResult.SERVER_IDENTITY_ERROR -> "The server did not verify as the saved Grafana hostname."
        ConnectionResult.CLIENT_CERTIFICATE_NOT_USED ->
            "TLS did not use the selected client certificate. Check the hostname and gateway’s certificate settings."
        ConnectionResult.VERIFIED -> error("Expected a connection failure")
    }

    fun beginCertificateSelection(): CertificateSelection? {
        if (state.value.busy) return null
        val url = parseGrafanaUrl(store.read().baseUrl) ?: return null
        val selection = CertificateSelection(url, store.certificateAliasFor(url.toString()))
        pendingSelection = selection
        mutableState.update { it.copy(busy = true, message = null) }
        return selection
    }

    fun finishCertificateSelection(selection: CertificateSelection, alias: String?, pickerFailed: Boolean = false) {
        if (pendingSelection !== selection) return
        pendingSelection = null
        mutableState.update { it.copy(busy = false) }
        if (pickerFailed || alias == null) {
            val message = if (pickerFailed) {
                "Android could not open the certificate picker."
            } else {
                "No client certificate selected. Install one in Android settings if the picker is empty."
            }
            mutableState.update { it.copy(message = message) }
            return
        }
        settingsAction {
            loadIdentity(alias) ?: return@settingsAction CERTIFICATE_UNAVAILABLE
            store.saveCertificateAlias(selection.url.toString(), alias)
            clearLiveMetrics()
            "Client certificate saved."
        }
    }

    fun clearClientCertificate() = settingsAction {
        store.saveCertificateAlias(store.read().baseUrl, null)
        clearLiveMetrics()
        "Client certificate removed from Grafana settings."
    }

    fun clearMessage() {
        mutableState.update { it.copy(message = null) }
    }

    private fun settingsAction(action: suspend () -> String) {
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = withSettingsErrors(onError = { it }, action = action)
            mutableState.update { it.copy(settings = store.read(), busy = false, message = message) }
        }
    }

    private fun clearLiveMetrics(
        nodeExporterSelector: PiHoleTargetSelector? = state.value.nodeExporterSelector,
        piHoleSelector: PiHoleTargetSelector? = state.value.piHoleSelector,
    ) {
        mutableState.update {
            it.copy(
                cpu = CpuState(), ram = RamState(), disk = DiskState(), network = NetworkState(), docker = DockerState(),
                nodeExporterSelector = nodeExporterSelector,
                piHole = PiHoleState(),
                piHoleSelector = piHoleSelector,
                piHoleConfigured = piHoleSelector != null,
                credentialsRevision = it.credentialsRevision + 1,
                containerNavigationScope = UUID.randomUUID(),
            )
        }
    }

    private suspend fun <T> withSettingsErrors(onError: (String) -> T, action: suspend () -> T): T = try {
        action()
    } catch (error: GrafanaSettingsException) {
        onError(error.message.orEmpty())
    } catch (_: CertificateExpiredException) {
        onError("The client certificate or its chain has expired. Install and select a renewed certificate.")
    } catch (_: CertificateNotYetValidException) {
        onError("The client certificate or its chain is not yet valid. Check the device date or select a different certificate.")
    } catch (_: GeneralSecurityException) {
        onError("Credential storage is unavailable. Try replacing the saved token.")
    } catch (_: ProviderException) {
        onError("Android Keystore is unavailable. Try again after unlocking the device.")
    } catch (_: IOException) {
        onError("Could not read or save settings.")
    }

    private class GrafanaSettingsException(message: String) : Exception(message)

    private class SavedGrafanaCredentials(val url: HttpUrl, val token: String, val identity: ClientIdentity?)

    private companion object {
        const val CERTIFICATE_UNAVAILABLE =
            "Android KeyChain could not access the client certificate. Unlock the device and select the certificate again."
    }
}
