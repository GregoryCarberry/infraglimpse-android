package dev.yogamonitor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.yogamonitor.data.MetricReading
import java.time.Instant

private const val AVERAGE_LABEL = "2-minute average"

internal data class NetworkSummary(
    val rx: String,
    val tx: String,
    val status: RefreshStatus,
    val refreshing: Boolean,
    val rxWarning: String?,
    val txWarning: String?,
) {
    val contentDescription: String
        get() = listOfNotNull(
            "Network",
            AVERAGE_LABEL,
            "Incoming (RX) $rx",
            rxWarning?.let { "RX $it" },
            "Outgoing (TX) $tx",
            txWarning?.let { "TX $it" },
            status.description("Network", refreshing),
        ).joinToString(". ")
}

internal fun networkSummary(state: NetworkState, now: Instant): NetworkSummary = NetworkSummary(
    rx = formatNetworkRate(state.rx?.value),
    tx = formatNetworkRate(state.tx?.value),
    status = networkStatus(state, now),
    refreshing = state.loading,
    rxWarning = networkSummaryWarning(state.rx, now),
    txWarning = networkSummaryWarning(state.tx, now),
)

private fun networkSummaryWarning(reading: MetricReading?, now: Instant): String? = reading?.let {
    when (sourceFreshness(listOf(it), now)) {
        SourceFreshness.STALE -> "reading is stale"
        SourceFreshness.UNVERIFIED -> "source freshness unverified"
        else -> null
    }
}

@Composable
internal fun NetworkSummaryCard(state: NetworkState, onOpen: () -> Unit) {
    val summary = networkSummary(state, rememberReadingTime(state.rx, state.tx))
    MetricSummaryCard(
        metric = "Network",
        status = summary.status,
        refreshing = summary.refreshing,
        description = summary.contentDescription,
        onOpen = onOpen,
    ) {
        Text("RX · ${summary.rx}", style = MaterialTheme.typography.bodyLarge)
        Text("TX · ${summary.tx}", style = MaterialTheme.typography.bodyLarge)
        Text(AVERAGE_LABEL, style = MaterialTheme.typography.bodySmall)
    }
}
