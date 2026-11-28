package dev.yogamonitor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.yogamonitor.data.PiHoleMetric
import dev.yogamonitor.data.PiHoleMetricStatus
import dev.yogamonitor.data.PiHoleSnapshot
import dev.yogamonitor.data.PiHoleState
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant

internal data class PiHolePanelPresentation(
    val enabled: String,
    val queriesToday: String,
    val adsPercentageToday: String,
    val exporter: String,
    val status: RefreshStatus,
    val retained: Boolean,
    val refreshing: Boolean,
) {
    val description: String
        get() = listOf(
            "Pi-hole",
            "Status $enabled",
            "DNS queries today $queriesToday",
            "Ads blocked today $adsPercentageToday",
            "Exporter scrape $exporter",
            status.description("Pi-hole", refreshing),
            if (retained) "Previous data retained" else null,
        ).filterNotNull().joinToString(". ")
}

internal fun piHolePanelPresentation(state: PiHoleState, now: Instant, freshness: Duration): PiHolePanelPresentation {
    val current = state.currentAt(now, freshness)
    val previous = state.previousAt(now, freshness)
    val snapshot = current ?: previous
    val retained = current == null && previous != null
    if (snapshot == null) {
        return PiHolePanelPresentation(
            "Unavailable", "Unavailable", "Unavailable", "Unavailable",
            if (state.loading) RefreshStatus.WAITING else RefreshStatus.UNAVAILABLE,
            retained = false,
            refreshing = state.loading,
        )
    }
    val status = if (retained) RefreshStatus.PREVIOUS else summaryStatus(snapshot)
    return PiHolePanelPresentation(
        enabled = snapshot.enabled.display { if (it) "Enabled" else "Disabled" },
        queriesToday = snapshot.queriesToday.display { formatNumber(it) },
        adsPercentageToday = snapshot.adsPercentageToday.display { "${formatNumber(it)}%" },
        exporter = snapshot.exporterUp.display { if (it) "Scrape available" else "Scrape unavailable" },
        status = status,
        retained = retained,
        refreshing = state.loading,
    )
}

@Composable
internal fun PiHoleSummaryCard(
    state: PiHoleState,
    freshness: Duration,
    now: Instant? = null,
) {
    val clockNow = now ?: rememberDashboardTime(state.current != null || state.previous != null, state)
    val panel = remember(state, clockNow, freshness) { piHolePanelPresentation(state, clockNow, freshness) }
    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clearAndSetSemantics {
            contentDescription = panel.description
        },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Pi-hole", style = MaterialTheme.typography.titleLarge)
                Text(panel.status.compactLabel, style = MaterialTheme.typography.labelMedium)
            }
            PiHoleReading("Enabled state", panel.enabled)
            PiHoleReading("DNS queries today", panel.queriesToday)
            PiHoleReading("Ads blocked percentage", panel.adsPercentageToday)
            PiHoleReading("Exporter scrape", panel.exporter)
            if (panel.retained) Text("Previous data retained", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PiHoleReading(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun summaryStatus(snapshot: PiHoleSnapshot): RefreshStatus {
    val metrics = listOf(snapshot.enabled, snapshot.queriesToday, snapshot.adsPercentageToday, snapshot.exporterUp)
    return when {
        metrics.all { it.status == PiHoleMetricStatus.UNAVAILABLE } -> RefreshStatus.UNAVAILABLE
        metrics.any { it.status == PiHoleMetricStatus.UNVERIFIED } -> RefreshStatus.UNVERIFIED
        metrics.any { it.status == PiHoleMetricStatus.STALE } -> RefreshStatus.STALE
        metrics.any { it.status == PiHoleMetricStatus.UNAVAILABLE } -> RefreshStatus.PARTIAL
        !snapshot.exporterUp.value.orFalse() -> RefreshStatus.PARTIAL
        else -> RefreshStatus.CURRENT
    }
}

private fun <T> PiHoleMetric<T>.display(format: (T) -> String): String =
    if (value == null || status == PiHoleMetricStatus.UNAVAILABLE || status == PiHoleMetricStatus.UNVERIFIED) {
        when (status) {
            PiHoleMetricStatus.UNAVAILABLE -> "Unavailable"
            PiHoleMetricStatus.UNVERIFIED -> "Unverified"
            else -> "Unavailable"
        }
    } else {
        val suffix = if (status == PiHoleMetricStatus.STALE) " · stale" else ""
        format(value) + suffix
    }

private fun Boolean?.orFalse() = this == true

private fun formatNumber(value: Double): String = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = 1
}.format(value)
