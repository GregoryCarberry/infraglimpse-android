package dev.yogamonitor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.yogamonitor.data.GrafanaQueryPart
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.data.NETWORK_DEVICE
import dev.yogamonitor.data.RefreshInterval
import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.Metric
import dev.yogamonitor.metrics.MetricSeries
import dev.yogamonitor.metrics.MetricUnit
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MonitorScreen(model: MonitorViewModel, selectClientCertificate: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var showSettings by rememberSaveable { mutableStateOf(false) }

    var refreshRequest by remember { mutableIntStateOf(0) }
    val range = state.range
    val interval = state.settings.refresh

    LaunchedEffect(lifecycle, showSettings, range, interval, refreshRequest, state.credentialsRevision) {
        if (!showSettings) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.refresh(range)
            val seconds = interval.seconds ?: return@repeatOnLifecycle
            while (true) {
                delay(seconds * 1_000)
                model.refresh(range)
            }
        }
    }

    fun toggleSettings() {
        model.clearMessage()
        showSettings = !showSettings
    }

    BackHandler(showSettings) { toggleSettings() }
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFF80DBBF), tertiary = Color(0xFFBFC5FF))
    } else {
        lightColorScheme(primary = Color(0xFF006B56), tertiary = Color(0xFF4C55A1))
    }
    MaterialTheme(colorScheme = colors) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (showSettings) "Settings" else "Yoga Monitor") },
                    actions = {
                        TextButton(onClick = ::toggleSettings) {
                            Text(if (showSettings) "Dashboard" else "Settings")
                        }
                    },
                )
            },
        ) { padding ->
            val modifier = Modifier.fillMaxSize().padding(padding)
            if (showSettings) {
                SettingsScreen(state, model, selectClientCertificate, modifier)
            } else {
                Dashboard(state, model::selectRange, onRefresh = { refreshRequest++ }, modifier = modifier)
            }
        }
    }
}

@Composable
private fun Dashboard(
    state: MonitorState,
    onRangeSelected: (HistoryRange) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Yoga", style = MaterialTheme.typography.headlineMedium)
                }
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HistoryRange.entries.forEach { range ->
                    FilterChip(
                        selected = state.range == range,
                        onClick = { onRangeSelected(range) },
                        label = { Text(range.label) },
                    )
                }
            }
        }
        item(key = "CPU") { CpuCard(state.cpu) }
        item(key = "RAM") { RamCard(state.ram) }
        item(key = "Disk") { DiskCard(state.disk) }
        item(key = "Network") { NetworkCard(state.network) }
        state.snapshot?.let { snapshot ->
            items(snapshot.metrics, key = { it.name }) { metric ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(metric.name, style = MaterialTheme.typography.titleLarge)
                        Text("Sample data", style = MaterialTheme.typography.labelMedium)
                        MetricChart(metric, snapshot.from, snapshot.to)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    state: MonitorState,
    model: MonitorViewModel,
    selectClientCertificate: () -> Unit,
    modifier: Modifier,
) {
    var url by remember(state.settings.baseUrl) { mutableStateOf(state.settings.baseUrl) }
    var token by remember { mutableStateOf("") }
    var remove by remember(state.settings.hasToken) { mutableStateOf(false) }
    var refresh by remember(state.settings.refresh) { mutableStateOf(state.settings.refresh) }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Grafana base URL") },
            placeholder = { Text("https://grafana.example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            enabled = !state.busy,
            singleLine = true,
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it; remove = false },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Grafana Viewer token") },
            supportingText = {
                val status = if (state.settings.hasToken) "A token is saved. Changing the URL clears it unless you enter a replacement."
                else "Use a dedicated Grafana Viewer service account."
                Text(status)
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            enabled = !state.busy,
            singleLine = true,
        )
        if (state.settings.hasToken && token.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = remove, onCheckedChange = { remove = it }, enabled = !state.busy)
                Text("Remove saved token")
            }
        }
        Text("Client certificate", style = MaterialTheme.typography.titleMedium)
        val savedUrlIsCurrent = state.settings.baseUrl.isNotEmpty() && url == state.settings.baseUrl
        val certificateStatus = when {
            !savedUrlIsCurrent -> "Save the Grafana URL before selecting a certificate."
            state.settings.hasClientCertificate -> "A certificate is selected for this URL."
            else -> "Select an installed Android certificate if Grafana requires mutual TLS."
        }
        Text(certificateStatus, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = selectClientCertificate,
                enabled = !state.busy && savedUrlIsCurrent,
            ) {
                Text(if (state.settings.hasClientCertificate) "Change certificate" else "Select certificate")
            }
            if (state.settings.hasClientCertificate && savedUrlIsCurrent) {
                TextButton(onClick = model::clearClientCertificate, enabled = !state.busy) {
                    Text("Clear selection")
                }
            }
        }
        Text("Refresh interval", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RefreshInterval.entries.forEach { interval ->
                FilterChip(
                    selected = refresh == interval,
                    onClick = { refresh = interval },
                    enabled = !state.busy,
                    label = { Text(interval.label) },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { model.saveSettings(url, refresh, token, remove) },
                enabled = !state.busy,
            ) { Text("Save settings") }
            OutlinedButton(
                onClick = model::checkConnection,
                enabled = !state.busy && state.settings.hasToken && url == state.settings.baseUrl &&
                    token.isEmpty() && !remove,
            ) { Text("Test saved connection") }
        }
        if (state.busy) Text("Working…")
        state.message?.let { Text(it) }
    }
    LaunchedEffect(state.message) {
        if (state.message == "Settings saved.") {
            url = state.settings.baseUrl
            token = ""
            remove = false
        }
    }
}

@Composable
private fun CpuCard(state: CpuState) {
    val history = state.history
    val latest = state.latest
    val average = state.average
    val hasHistory = history?.points?.any { it.value != null } == true
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("CPU", style = MaterialTheme.typography.titleLarge)
            LiveMetricStatus("CPU", state.loading, state.updatedAt, state.error, latest != null || average != null || hasHistory)
            CpuReadings(state)
            LastSuccessfulUpdate(state.updatedAt)
            if (history != null) {
                Text("CPU history", style = MaterialTheme.typography.titleMedium)
                val detail = history.peakBucket?.let {
                    "Highest 15-second evaluation per ${it.toMinutes()}-minute bucket"
                } ?: "Requested step · 15 s"
                Text(detail, style = MaterialTheme.typography.bodySmall)
                when {
                    GrafanaQueryPart.CPU_HISTORY in state.failed ->
                        Text("History query failed", color = MaterialTheme.colorScheme.error)
                    !hasHistory -> Text("No CPU measurements in this time range.")
                    else -> MetricChart(
                        Metric("CPU", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history.points))),
                        history.from, history.to, gapAfterMillis = history.step.toMillis() * 3 / 2,
                        showLatestValue = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun CpuReadings(state: CpuState) {
    val latest = state.latest
    val average = state.average
    val now = rememberReadingTime(latest, average)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column {
            Text("Latest CPU utilisation", style = MaterialTheme.typography.titleMedium)
            Text(
                formatValue(latest?.value, MetricUnit.PERCENT),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineLarge,
            )
            if (latest != null) {
                SampleAge(latest, now)
                if (latest.isStale(now)) Text("Stale reading", color = MaterialTheme.colorScheme.error)
            } else if (GrafanaQueryPart.CPU_LATEST in state.failed) {
                Text("Latest query failed", color = MaterialTheme.colorScheme.error)
            }
        }
        Column {
            Text("5-minute average", style = MaterialTheme.typography.titleMedium)
            Text(
                formatValue(average?.value, MetricUnit.PERCENT),
                style = MaterialTheme.typography.headlineSmall,
            )
            if (average?.isStale(now) == true) Text("Stale reading", color = MaterialTheme.colorScheme.error)
            if (GrafanaQueryPart.CPU_AVERAGE in state.failed) {
                Text("Average query failed", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun RamCard(state: RamState) {
    val history = state.history
    val data = state.data
    val hasHistory = history?.points?.any { it.value != null } == true
    val hasReading = data.utilisation != null || data.total != null || data.available != null
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("RAM", style = MaterialTheme.typography.titleLarge)
            LiveMetricStatus("RAM", state.loading, state.updatedAt, state.error, hasReading || hasHistory)
            RamReadings(state, hasReading)
            LastSuccessfulUpdate(state.updatedAt)
            if (history != null) {
                Text("RAM utilisation history", style = MaterialTheme.typography.titleMedium)
                Text("Requested step · ${history.step.seconds} s", style = MaterialTheme.typography.bodySmall)
                when {
                    GrafanaQueryPart.RAM_HISTORY in state.failed ->
                        Text("History query failed", color = MaterialTheme.colorScheme.error)
                    !hasHistory -> Text("No RAM measurements in this time range.")
                    else -> MetricChart(
                        Metric("RAM", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history.points))),
                        history.from, history.to, gapAfterMillis = history.step.toMillis() * 3 / 2,
                        showLatestValue = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun RamReadings(state: RamState, hasReading: Boolean) {
    val data = state.data
    val now = rememberReadingTime(data.utilisation, data.total, data.available)
    Text("Latest RAM utilisation", style = MaterialTheme.typography.titleMedium)
    Text(
        formatValue(data.utilisation?.value, MetricUnit.PERCENT),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.headlineLarge,
    )
    val reading = data.utilisation ?: data.total ?: data.available
    if (reading != null) SampleAge(reading, now)
    if (data.isStale(now)) Text("Stale reading", color = MaterialTheme.colorScheme.error)
    if (GrafanaQueryPart.RAM_LATEST in state.failed) {
        Text("Latest utilisation query failed", color = MaterialTheme.colorScheme.error)
    }
    CapacityValues("Total" to data.totalGiB, "Available" to data.availableGiB, "Effective used" to data.effectiveUsedGiB)
    if (GrafanaQueryPart.RAM_TOTAL in state.failed || GrafanaQueryPart.RAM_AVAILABLE in state.failed) {
        Text("RAM capacity query failed", color = MaterialTheme.colorScheme.error)
    } else if (hasReading && data.total != null && data.available != null && data.effectiveUsedGiB == null) {
        Text("Total and available readings could not be combined.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DiskCard(state: DiskState) {
    val data = state.data
    val history = state.history
    val hasHistory = history?.points?.any { it.value != null } == true
    val hasReading = data.total != null || data.available != null
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Root filesystem (/)", style = MaterialTheme.typography.titleLarge)
            Text("/dev/sda1 · ext4", style = MaterialTheme.typography.bodySmall)
            LiveMetricStatus("disk", state.loading, state.updatedAt, state.error, hasReading || hasHistory)
            DiskReadings(state)
            LastSuccessfulUpdate(state.updatedAt)
            if (history != null) {
                Text("Disk utilisation history", style = MaterialTheme.typography.titleMedium)
                Text("Requested step · ${history.step.seconds} s", style = MaterialTheme.typography.bodySmall)
                if (state.failed.any { it in diskHistoryQueries }) {
                    Text("Disk history query incomplete", color = MaterialTheme.colorScheme.error)
                } else if (!hasHistory) {
                    Text("No disk measurements in this time range.")
                } else {
                    MetricChart(
                        Metric("Disk", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history.points))),
                        history.from, history.to, gapAfterMillis = history.step.toMillis() * 3 / 2,
                        showLatestValue = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiskReadings(state: DiskState) {
    val data = state.data
    val utilisation = data.utilisation
    val now = rememberReadingTime(data.total, data.free, data.available)
    Text("Latest disk utilisation", style = MaterialTheme.typography.titleMedium)
    Text(
        formatValue(utilisation?.value, MetricUnit.PERCENT),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.headlineLarge,
    )
    val reading = utilisation ?: data.total ?: data.available
    if (reading != null) SampleAge(reading, now)
    if (listOfNotNull(data.total, data.free, data.available).any { it.isStale(now) }) {
        Text("Stale reading", color = MaterialTheme.colorScheme.error)
    }
    CapacityValues("Total" to data.totalGiB, "Used" to data.usedGiB, "Available" to data.availableGiB)
    if (state.failed.any { it in diskCapacityQueries }) {
        Text("Disk capacity query incomplete", color = MaterialTheme.colorScheme.error)
    } else if (data.total != null && data.free != null && data.available != null && utilisation == null) {
        Text("Disk readings could not be combined.", style = MaterialTheme.typography.bodySmall)
    }
}

private val diskHistoryQueries = setOf(
    GrafanaQueryPart.DISK_SIZE_HISTORY, GrafanaQueryPart.DISK_FREE_HISTORY, GrafanaQueryPart.DISK_AVAILABLE_HISTORY,
)

private val diskCapacityQueries = setOf(
    GrafanaQueryPart.DISK_SIZE, GrafanaQueryPart.DISK_FREE, GrafanaQueryPart.DISK_AVAILABLE,
)

@Composable
private fun CapacityValues(vararg values: Pair<String, Double?>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        values.forEach { (label, gib) ->
            Column {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text(
                    gib?.let { "${NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(it)} GiB" }
                        ?: "Unavailable",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun NetworkCard(state: NetworkState) {
    val history = state.history
    val hasHistory = history?.series?.any { series -> series.points.any { it.value != null } } == true
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Network", style = MaterialTheme.typography.titleLarge)
            Text("$NETWORK_DEVICE · 2-minute average", style = MaterialTheme.typography.bodySmall)
            LiveMetricStatus(
                "network", state.loading, state.updatedAt, state.error, state.rx != null || state.tx != null || hasHistory,
            )
            NetworkReadings(state)
            LastSuccessfulUpdate(state.updatedAt)
            if (history != null) {
                Text("Network traffic history", style = MaterialTheme.typography.titleMedium)
                Text("Requested step · ${history.step.seconds} s", style = MaterialTheme.typography.bodySmall)
                if (GrafanaQueryPart.NETWORK_RX_HISTORY in state.failed) NetworkHistoryError("RX")
                if (GrafanaQueryPart.NETWORK_TX_HISTORY in state.failed) NetworkHistoryError("TX")
                if (hasHistory) {
                    MetricChart(
                        Metric("Network", MetricUnit.MEGABITS_PER_SECOND, history.series),
                        history.from, history.to, gapAfterMillis = history.step.toMillis() * 3 / 2,
                        showLatestValue = false,
                    )
                } else {
                    Text("No network history available for this range.")
                }
            }
        }
    }
}

@Composable
private fun NetworkReadings(state: NetworkState) {
    val now = rememberReadingTime(state.rx, state.tx)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        NetworkReading(
            "Incoming (RX)", state.rx, MaterialTheme.colorScheme.primary, now,
            GrafanaQueryPart.NETWORK_RX_LATEST in state.failed,
        )
        NetworkReading(
            "Outgoing (TX)", state.tx, MaterialTheme.colorScheme.tertiary, now,
            GrafanaQueryPart.NETWORK_TX_LATEST in state.failed,
        )
    }
}

@Composable
private fun NetworkReading(label: String, reading: MetricReading?, color: Color, now: Instant, failed: Boolean) {
    Column {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(formatNetworkRate(reading?.value), color = color, style = MaterialTheme.typography.headlineSmall)
        if (reading != null) {
            val source = networkSourceStatus(reading, now)
            Text(source.label, style = MaterialTheme.typography.bodySmall)
            if (source.isStale) Text("Stale reading", color = MaterialTheme.colorScheme.error)
        } else if (failed) {
            Text("Latest query failed", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun NetworkHistoryError(direction: String) {
    Text("$direction history query failed", color = MaterialTheme.colorScheme.error)
}

@Composable
private fun LiveMetricStatus(metric: String, loading: Boolean, updatedAt: Instant?, error: String?, hasData: Boolean) {
    val source = if (error != null && hasData) "Previous data · Grafana" else "Live · Grafana"
    Text(source, style = MaterialTheme.typography.labelMedium)
    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(if (updatedAt == null) "Loading $metric measurements…" else "Refreshing $metric measurements…")
    }
    if (error != null) {
        Text(
            error,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun LastSuccessfulUpdate(updatedAt: Instant?) {
    if (updatedAt != null) {
        Text(
            "Last successful update ${preciseTimeLabel.format(updatedAt)}",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SampleAge(reading: MetricReading, now: Instant) {
    val age = reading.sampleAge(now)
    val label = age?.let { "Prometheus sample age · ${it.seconds} s" } ?: "Prometheus sample age unavailable"
    Text(label, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun rememberReadingTime(vararg readings: MetricReading?): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember(*readings) { mutableStateOf(Instant.now()) }
    LaunchedEffect(lifecycle, *readings) {
        if (readings.any { it != null }) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    now = Instant.now()
                    delay(1_000)
                }
            }
        }
    }
    return now
}

@Composable
private fun MetricChart(
    metric: Metric,
    from: Instant,
    to: Instant,
    gapAfterMillis: Long = Long.MAX_VALUE,
    showLatestValue: Boolean = true,
) {
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val upper = if (metric.unit == MetricUnit.PERCENT) {
        100.0
    } else {
        val maximum = metric.series.maxOfOrNull { series -> series.points.maxOfOrNull { it.value ?: 0.0 } ?: 0.0 }
        if (metric.unit == MetricUnit.MEGABITS_PER_SECOND) {
            networkChartCeiling(maximum ?: 0.0)
        } else {
            (maximum?.times(1.1) ?: 0.0).coerceAtLeast(1.0)
        }
    }
    if (metric.unit == MetricUnit.MEGABITS_PER_SECOND) {
        Text("Scale · 0–${formatNetworkRate(upper)}", style = MaterialTheme.typography.labelSmall)
    }
    if (showLatestValue) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            metric.series.forEachIndexed { index, series ->
                val value = series.points.lastOrNull { it.value != null }?.value
                Column {
                    Text(series.label, style = MaterialTheme.typography.bodyMedium)
                    Text(formatValue(value, metric.unit), color = colors[index % colors.size],
                        style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
    }
    val summary = metric.series.joinToString(". ") { series ->
        val values = series.points.mapNotNull { it.value }
        "${series.label}, low ${formatValue(values.minOrNull(), metric.unit)}, high ${formatValue(values.maxOrNull(), metric.unit)}"
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val chartHeight = if (maxWidth > 520.dp) 144.dp else 90.dp
        Canvas(Modifier.fillMaxWidth().height(chartHeight).semantics { contentDescription = summary }) {
            for (line in 0..2) {
                val y = size.height * line / 2
                drawLine(grid, Offset(0f, y), Offset(size.width, y))
            }
            val fromMillis = from.toEpochMilli()
            val duration = Duration.between(from, to).toMillis().toDouble()
            metric.series.forEachIndexed { index, series ->
                val color = colors[index % colors.size]
                val path = Path()
                var previous: Long? = null
                for (point in series.points) {
                    val value = point.value
                    if (value == null) {
                        previous = null
                        continue
                    }
                    val time = point.time.toEpochMilli()
                    val x = ((time - fromMillis) / duration * size.width).toFloat()
                    val y = ((1 - value / upper) * size.height).toFloat()
                    if (previous == null || time - previous > gapAfterMillis) {
                        path.moveTo(x, y)
                        drawCircle(color, radius = 1.5.dp.toPx(), center = Offset(x, y))
                    } else {
                        path.lineTo(x, y)
                    }
                    previous = time
                }
                drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timeLabel.format(from), style = MaterialTheme.typography.labelSmall)
        Text(timeLabel.format(to), style = MaterialTheme.typography.labelSmall)
    }
}

private val timeLabel: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())

private val preciseTimeLabel: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

private fun formatValue(value: Double?, unit: MetricUnit): String {
    if (value == null) return "Unavailable"
    val number = NumberFormat.getNumberInstance().apply {
        maximumFractionDigits = if (unit == MetricUnit.COUNT) 0 else 1
    }.format(value)
    return when (unit) {
        MetricUnit.PERCENT -> "$number%"
        MetricUnit.MEGABITS_PER_SECOND -> formatNetworkRate(value)
        MetricUnit.COUNT -> number
    }
}
