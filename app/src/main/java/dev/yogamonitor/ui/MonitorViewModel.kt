package dev.yogamonitor.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.yogamonitor.data.ClientIdentity
import dev.yogamonitor.data.ConnectionResult
import dev.yogamonitor.data.DiskData
import dev.yogamonitor.data.MetricGroup
import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.GrafanaDashboardResult
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.data.RamData
import dev.yogamonitor.data.GrafanaClient
import dev.yogamonitor.data.GrafanaDashboardQuery
import dev.yogamonitor.data.RefreshInterval
import dev.yogamonitor.data.Settings
import dev.yogamonitor.data.SettingsStore
import dev.yogamonitor.data.isGrafanaToken
import dev.yogamonitor.data.loadKeyChainIdentity
import dev.yogamonitor.data.parseGrafanaUrl
import dev.yogamonitor.metrics.DashboardSnapshot
import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.metrics.MetricSeries
import dev.yogamonitor.metrics.MetricsRepository
import dev.yogamonitor.metrics.SampleMetricsRepository
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

internal data class MonitorState(
    val settings: Settings,
    val range: HistoryRange = HistoryRange.ONE_HOUR,
    val snapshot: DashboardSnapshot? = null,
    val cpu: CpuState = CpuState(),
    val ram: RamState = RamState(),
    val disk: DiskState = DiskState(),
    val network: NetworkState = NetworkState(),
    val credentialsRevision: Int = 0,
    val busy: Boolean = false,
    val message: String? = null,
)

internal class MonitorViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val grafana = GrafanaClient()
    private val grafanaRequest = Mutex()
    private val metrics: MetricsRepository = SampleMetricsRepository()
    private var pendingSelection: CertificateSelection? = null
    private val mutableState = MutableStateFlow(MonitorState(store.read()))
    val state = mutableState.asStateFlow()

    fun selectRange(range: HistoryRange) {
        mutableState.update {
            if (it.range == range) it
            else it.copy(
                range = range, snapshot = null,
                cpu = it.cpu.copy(history = null), ram = it.ram.copy(history = null),
                disk = it.disk.copy(history = null), network = it.network.copy(history = null),
            )
        }
    }

    suspend fun refresh(range: HistoryRange) = grafanaRequest.withLock {
        if (state.value.range != range) return@withLock
        val snapshot = metrics.load(range)
        val revision = state.value.credentialsRevision
        val previousCpu = state.value.cpu
        val previousRam = state.value.ram
        val previousDisk = state.value.disk
        val previousNetwork = state.value.network
        mutableState.update {
            it.copy(
                snapshot = snapshot, cpu = previousCpu.copy(loading = true),
                ram = previousRam.copy(loading = true), disk = previousDisk.copy(loading = true),
                network = previousNetwork.copy(loading = true),
            )
        }
        data class LivePanels(val cpu: CpuState, val ram: RamState, val disk: DiskState, val network: NetworkState)

        fun failed(message: String) = LivePanels(
            previousCpu.copy(loading = false, error = message),
            previousRam.copy(loading = false, error = message),
            previousDisk.copy(loading = false, error = message),
            previousNetwork.copy(loading = false, error = message),
        )

        val (cpu, ram, disk, network) = withSettingsErrors(onError = ::failed) {
            val saved = loadGrafanaCredentials()
            val query = GrafanaDashboardQuery(range, Instant.now())
            when (val result = grafana.queryDashboard(saved.url, saved.token, saved.identity, query)) {
                is GrafanaDashboardResult.Data -> {
                    val updatedAt = Instant.now()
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
        mutableState.update {
            if (it.range == range && it.credentialsRevision == revision) {
                it.copy(cpu = cpu, ram = ram, disk = disk, network = network)
            } else {
                it
            }
        }
    }

    fun saveSettings(url: String, refresh: RefreshInterval, token: String, remove: Boolean) {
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
        settingsAction {
            store.save(baseUrl, refresh, replacement, remove)
            if (state.value.settings.baseUrl != baseUrl || replacement != null || remove) clearLiveMetrics()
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
            loadKeyChainIdentity(getApplication(), alias) ?: throw GrafanaSettingsException(CERTIFICATE_UNAVAILABLE)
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
            loadKeyChainIdentity(getApplication(), alias) ?: return@settingsAction CERTIFICATE_UNAVAILABLE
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

    private fun clearLiveMetrics() {
        mutableState.update {
            it.copy(
                cpu = CpuState(), ram = RamState(), disk = DiskState(), network = NetworkState(),
                credentialsRevision = it.credentialsRevision + 1,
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
