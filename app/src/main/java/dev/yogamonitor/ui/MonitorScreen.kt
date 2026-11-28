package dev.yogamonitor.ui

import android.os.SystemClock

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.yogamonitor.R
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
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

private val monitorDestinationSaver = Saver<MonitorDestination, String>(
    save = { it.savedRoute() },
    restore = MonitorDestination::restore,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MonitorScreen(model: MonitorViewModel, selectClientCertificate: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var destination by rememberSaveable(stateSaver = monitorDestinationSaver) {
        mutableStateOf<MonitorDestination>(MonitorDestination.Dashboard)
    }
    val dashboardListState = rememberLazyListState()
    val cpuDetailListState = rememberLazyListState()
    val ramDetailListState = rememberLazyListState()
    val diskDetailListState = rememberLazyListState()
    val networkDetailListState = rememberLazyListState()
    val dockerInventoryListState = rememberLazyListState()
    val current = destination.forCredentialScope(state.containerNavigationScope)
    if (current != destination) SideEffect { destination = current }
    val containerSelection = (if (current is MonitorDestination.Settings) current.returnTo else current)
        as? MonitorDestination.DockerContainerDetails
    val containerDetailScroll = key(containerSelection) { rememberScrollState() }
    val monitoringVisible = current is MonitorDestination.Monitoring

    val range = state.range
    val interval = state.settings.refresh
    val manualRefresh = remember(lifecycle, monitoringVisible, range, interval, state.credentialsRevision) {
        // Accept taps only while the scheduler is waiting for its next refresh.
        Channel<Unit>(Channel.RENDEZVOUS)
    }

    LaunchedEffect(manualRefresh) {
        if (monitoringVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refreshDashboard(interval.seconds?.times(1_000), manualRefresh, SystemClock::elapsedRealtime) {
                model.refresh(range)
            }
        }
    }

    fun navigate(next: MonitorDestination) {
        model.clearMessage()
        destination = next
    }

    val backDestination = current.backDestination()
    BackHandler(enabled = backDestination != null) { backDestination?.let(::navigate) }
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFF80DBBF), tertiary = Color(0xFFBFC5FF))
    } else {
        lightColorScheme(primary = Color(0xFF006B56), tertiary = Color(0xFF4C55A1))
    }
    MaterialTheme(colorScheme = colors) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        val title = when (current) {
                            MonitorDestination.Dashboard -> stringResource(R.string.app_name)
                            MonitorDestination.CpuDetails -> "CPU details"
                            MonitorDestination.RamDetails -> "RAM details"
                            MonitorDestination.DiskDetails -> "Root disk details"
                            MonitorDestination.NetworkDetails -> "Network details"
                            MonitorDestination.DockerInventory -> "Docker inventory"
                            is MonitorDestination.DockerContainerDetails -> "Container details"
                            is MonitorDestination.Settings -> stringResource(R.string.settings)
                        }
                        Text(
                            title,
                            modifier = if (current == MonitorDestination.Dashboard) {
                                Modifier.padding(end = 8.dp)
                            } else {
                                Modifier
                            },
                        )
                    },
                    navigationIcon = {
                        backDestination?.let { target ->
                            MonitorToolbarAction(R.drawable.ic_back, R.string.back) { navigate(target) }
                        }
                    },
                    actions = {
                        if (current == MonitorDestination.Dashboard) {
                            MonitoringRefreshButton { manualRefresh.trySend(Unit) }
                        }
                        if (current is MonitorDestination.Monitoring) {
                            MonitorToolbarAction(R.drawable.ic_settings, R.string.settings) {
                                navigate(MonitorDestination.Settings(current))
                            }
                        }
                    },
                )
            },
        ) { padding ->
            val modifier = Modifier.fillMaxSize().padding(padding)
            when (current) {
                is MonitorDestination.Settings -> SettingsScreen(state, model, selectClientCertificate, modifier)
                MonitorDestination.Dashboard -> Dashboard(
                    state,
                    piHoleFreshness = model.piHoleFreshness,
                    onOpenCpu = { navigate(MonitorDestination.CpuDetails) },
                    onOpenRam = { navigate(MonitorDestination.RamDetails) },
                    onOpenDisk = { navigate(MonitorDestination.DiskDetails) },
                    onOpenNetwork = { navigate(MonitorDestination.NetworkDetails) },
                    onOpenDocker = { navigate(MonitorDestination.DockerInventory) },
                    listState = dashboardListState, modifier = modifier,
                )
                MonitorDestination.CpuDetails -> MetricDetailScreen(
                    "CPU", state.range, model::selectRange, onRefresh = { manualRefresh.trySend(Unit) },
                    listState = cpuDetailListState, modifier = modifier,
                ) { CpuCard(state.cpu) }
                MonitorDestination.RamDetails -> MetricDetailScreen(
                    "RAM", state.range, model::selectRange, onRefresh = { manualRefresh.trySend(Unit) },
                    listState = ramDetailListState, modifier = modifier,
                ) { RamCard(state.ram) }
                MonitorDestination.DiskDetails -> MetricDetailScreen(
                    "Disk", state.range, model::selectRange, onRefresh = { manualRefresh.trySend(Unit) },
                    listState = diskDetailListState, modifier = modifier,
                ) { DiskCard(state.disk) }
                MonitorDestination.NetworkDetails -> MetricDetailScreen(
                    "Network", state.range, model::selectRange, onRefresh = { manualRefresh.trySend(Unit) },
                    listState = networkDetailListState, modifier = modifier,
                ) { NetworkCard(state.network) }
                MonitorDestination.DockerInventory -> DockerInventoryScreen(
                    state.docker, onRefresh = { manualRefresh.trySend(Unit) },
                    onOpenContainer = { id ->
                        navigate(MonitorDestination.DockerContainerDetails(id, state.containerNavigationScope))
                    },
                    listState = dockerInventoryListState, modifier = modifier,
                )
                is MonitorDestination.DockerContainerDetails -> DockerContainerDetailScreen(
                    current.id, state.docker, onRefresh = { manualRefresh.trySend(Unit) },
                    scrollState = containerDetailScroll, modifier = modifier,
                )
            }
        }
    }
}

@Composable
private fun MonitorToolbarAction(
    @DrawableRes icon: Int,
    @StringRes description: Int,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            painter = painterResource(icon),
            contentDescription = stringResource(description),
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun Dashboard(
    state: MonitorState,
    piHoleFreshness: Duration,
    onOpenCpu: () -> Unit,
    onOpenRam: () -> Unit,
    onOpenDisk: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenDocker: () -> Unit,
    listState: LazyListState,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "CPU") { CpuSummaryCard(state.cpu, onOpenCpu) }
        item(key = "RAM") { RamSummaryCard(state.ram, onOpenRam) }
        item(key = "Disk") { DiskSummaryCard(state.disk, onOpenDisk) }
        item(key = "Network") { NetworkSummaryCard(state.network, onOpenNetwork) }
        item(key = "Docker") { DockerSummaryCard(state.docker, onOpenDocker) }
        if (state.piHoleConfigured) item(key = "Pi-hole") {
            PiHoleDashboardSection(state, piHoleFreshness)
        }
    }
}

@Composable
internal fun PiHoleDashboardSection(state: MonitorState, freshness: Duration) {
    if (state.piHoleConfigured) PiHoleSummaryCard(state.piHole, freshness)
}

@Composable
private fun MetricDetailScreen(
    metric: String,
    range: HistoryRange,
    onRangeSelected: (HistoryRange) -> Unit,
    onRefresh: () -> Unit,
    listState: LazyListState,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "$metric controls") {
            MonitoringControls(range, onRangeSelected, onRefresh)
        }
        item(key = "$metric details") { content() }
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
    var piHoleJob by remember(state.settings.piHoleJob) { mutableStateOf(state.settings.piHoleJob) }
    var piHoleInstance by remember(state.settings.piHoleInstance) { mutableStateOf(state.settings.piHoleInstance) }
    var nodeExporterJob by remember(state.settings.nodeExporterJob) { mutableStateOf(state.settings.nodeExporterJob) }
    var nodeExporterInstance by remember(state.settings.nodeExporterInstance) { mutableStateOf(state.settings.nodeExporterInstance) }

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
            SavedTokenRemovalToggle(
                checked = remove,
                enabled = !state.busy,
                onCheckedChange = { remove = it },
            )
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
        Text("Node Exporter monitoring", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = nodeExporterJob,
            onValueChange = { nodeExporterJob = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Prometheus job") },
            supportingText = { Text("Enter both selectors to load CPU, RAM, disk, network and Docker data.") },
            enabled = !state.busy,
            singleLine = true,
        )
        OutlinedTextField(
            value = nodeExporterInstance,
            onValueChange = { nodeExporterInstance = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Prometheus instance") },
            enabled = !state.busy,
            singleLine = true,
        )
        Text("Pi-hole monitoring", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = piHoleJob,
            onValueChange = { piHoleJob = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Prometheus job") },
            supportingText = { Text("Enter both selectors to enable Pi-hole monitoring, or clear both to disable it.") },
            enabled = !state.busy,
            singleLine = true,
        )
        OutlinedTextField(
            value = piHoleInstance,
            onValueChange = { piHoleInstance = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Prometheus instance") },
            enabled = !state.busy,
            singleLine = true,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    model.saveSettings(url, refresh, token, remove, nodeExporterJob, nodeExporterInstance, piHoleJob, piHoleInstance)
                },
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
        AboutSection()
    }
    LaunchedEffect(state.message) {
        if (state.message == "Settings saved.") {
            url = state.settings.baseUrl
            token = ""
            remove = false
            piHoleJob = state.settings.piHoleJob
            piHoleInstance = state.settings.piHoleInstance
            nodeExporterJob = state.settings.nodeExporterJob
            nodeExporterInstance = state.settings.nodeExporterInstance
        }
    }
}

@Composable
internal fun AboutSection() {
    val context = LocalContext.current
    val versionName = context.packageManager
        .getPackageInfo(context.packageName, 0)
        .versionName
        .orEmpty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.infraglimpse_brand_logo),
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().heightIn(max = 96.dp),
        )
        Text(stringResource(R.string.about_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.about_version, versionName), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.about_description), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SavedTokenRemovalToggle(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text("Remove saved token")
    }
}

@Composable
private fun CpuCard(state: CpuState) {
    val history = state.history
    val now = rememberReadingTime(state.latest, state.average)
    val status = cpuStatus(state, now)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("CPU", style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("CPU", status, state.loading)
            }
            Text(status.label, style = MaterialTheme.typography.labelMedium, minLines = 2, maxLines = 2)
            CpuReadings(state, now)
            Text(
                cpuSampleAgeLabel(state.latest, now),
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall, minLines = 2,
            )
            CpuDiagnosticText(
                cpuLastUpdateLabel(state.updatedAt),
                reserveFor = cpuLastUpdateLabel(cpuUpdateLayoutExample),
            )
            MetricErrorSlot(state.error)
            Text("CPU history", style = MaterialTheme.typography.titleMedium)
            CpuDiagnosticText(cpuHistoryExplanation(history), reserveFor = cpuPeakBucketLabel(5))
            val historyMessage = when {
                history == null -> "No CPU history loaded for this range."
                GrafanaQueryPart.CPU_HISTORY in state.failed -> "History query failed"
                !state.hasPlottableHistory -> "No CPU measurements in this time range."
                else -> null
            }
            MetricChart(
                Metric("CPU", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history?.points.orEmpty()))),
                history?.from, history?.to, gapAfterMillis = history?.step?.toMillis()?.times(3)?.div(2) ?: Long.MAX_VALUE,
                placeholder = historyMessage,
                placeholderColor = if (history != null && GrafanaQueryPart.CPU_HISTORY in state.failed) {
                    MaterialTheme.colorScheme.error
                } else Color.Unspecified,
                fixedAxisLines = 2,
            )
        }
    }
}

internal fun cpuLastUpdateLabel(updatedAt: Instant?): String =
    "Last successful update ${updatedAt?.let(preciseTimeLabel::format) ?: "—"}"

// Reserve room for a full date and clock time, including a two-digit hour and a meridiem if used.
private val cpuUpdateLayoutExample = LocalDateTime.of(2088, 12, 28, 23, 58, 58)
    .atZone(ZoneId.systemDefault()).toInstant()

private fun cpuPeakBucketLabel(minutes: Long): String =
    "Highest 15-second evaluation per ${minutes}-minute bucket"

internal fun cpuHistoryExplanation(history: MetricHistory?): String =
    history?.peakBucket?.let { cpuPeakBucketLabel(it.toMinutes()) }
        ?: if (history != null) "Requested step · 15 s" else ""

@Composable
private fun CpuDiagnosticText(text: String, reserveFor: String) {
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val reservedLines = measurer.measure(
            reserveFor, style = style, constraints = Constraints(maxWidth = constraints.maxWidth),
        ).lineCount
        Text(text, style = style, minLines = maxOf(2, reservedLines))
    }
}

@Composable
private fun MetricErrorSlot(error: String?) {
    val style = MaterialTheme.typography.bodySmall
    Box(Modifier.fillMaxWidth()) {
        Text("", Modifier.clearAndSetSemantics {}, style = style, minLines = 3)
        if (error != null) {
            Text(
                error,
                Modifier.matchParentSize().verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = style,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun CpuReadings(state: CpuState, now: Instant) {
    val latestLabel = "Latest CPU utilisation"
    val averageLabel = "5-minute average"
    val labelStyle = MaterialTheme.typography.titleMedium
    val latestStyle = MaterialTheme.typography.headlineLarge
    val averageStyle = MaterialTheme.typography.headlineSmall
    val measurer = rememberTextMeasurer(cacheSize = 12)
    val horizontalGap = 16.dp
    val gapPx = with(LocalDensity.current) { horizontalGap.roundToPx() }
    val readings: @Composable (Modifier) -> Unit = { modifier ->
        CpuReading(
            latestLabel, state.latest, now, "Latest query failed".takeIf {
                GrafanaQueryPart.CPU_LATEST in state.failed
            },
            modifier, primary = true,
        )
        CpuReading(
            averageLabel, state.average, now, "Average query failed".takeIf {
                GrafanaQueryPart.CPU_AVERAGE in state.failed
            },
            modifier, primary = false,
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columnWidth = ((constraints.maxWidth - gapPx) / 2).coerceAtLeast(0)
        val longestWord = (latestLabel.split(' ') + averageLabel.split(' ')).maxOf {
            measurer.measure(it, labelStyle, softWrap = false).size.width
        }
        // Reserve space for the full percentage range so a new reading cannot switch the layout.
        val longestValue = listOf(99.9, 100.0).maxOf {
            val value = formatValue(it, MetricUnit.PERCENT)
            maxOf(
                measurer.measure(value, latestStyle, softWrap = false).size.width,
                measurer.measure(value, averageStyle, softWrap = false).size.width,
            )
        }
        if (columnWidth >= maxOf(longestWord, longestValue)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(horizontalGap)) {
                readings(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                readings(Modifier.fillMaxWidth())
            }
        }
    }
}

internal fun cpuReadingValue(reading: MetricReading?): String =
    reading?.let { formatValue(it.value, MetricUnit.PERCENT) } ?: "—"

@Composable
private fun CpuReading(
    label: String,
    reading: MetricReading?,
    now: Instant,
    queryError: String?,
    modifier: Modifier,
    primary: Boolean,
) {
    val freshness = sourceFreshness(listOfNotNull(reading), now)
    val quality = queryError ?: if (reading == null) "Unavailable" else freshness?.warning.orEmpty()
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(
            cpuReadingValue(reading),
            color = if (primary) MaterialTheme.colorScheme.primary else Color.Unspecified,
            style = if (primary) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
        )
        Text(
            quality, style = MaterialTheme.typography.bodySmall, minLines = 2,
            color = if (freshness == SourceFreshness.STALE || queryError != null) {
                MaterialTheme.colorScheme.error
            } else Color.Unspecified,
        )
    }
}

@Composable
private fun RamCard(state: RamState) {
    val history = state.history
    val data = state.data
    val now = rememberReadingTime(data.utilisation, data.total, data.available)
    val status = ramStatus(state, now)
    val freshness = sourceFreshness(listOfNotNull(data.utilisation, data.total, data.available), now)
    val historyFailed = GrafanaQueryPart.RAM_HISTORY in state.failed
    val historyMessage = when {
        historyFailed -> "History query failed"
        history == null -> "No RAM history loaded for this range."
        !state.hasPlottableHistory -> "No RAM measurements in this time range."
        else -> null
    }
    val issues = listOfNotNull(
        state.error,
        freshness?.takeIf { it == SourceFreshness.STALE }?.warning,
        "Latest utilisation query failed".takeIf { GrafanaQueryPart.RAM_LATEST in state.failed },
        when {
            GrafanaQueryPart.RAM_TOTAL in state.failed || GrafanaQueryPart.RAM_AVAILABLE in state.failed ->
                "RAM capacity query failed"
            data.total != null && data.available != null && data.effectiveUsedGiB == null ->
                "Total and available readings could not be combined."
            else -> null
        },
    )
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("RAM", style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("RAM", status, state.loading)
            }
            Text(status.label, style = MaterialTheme.typography.labelMedium, minLines = 2)
            Text("Latest RAM utilisation", style = MaterialTheme.typography.titleMedium)
            Text(
                formatValue(data.utilisation?.value, MetricUnit.PERCENT),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineLarge,
            )
            SampleAge(data.utilisation ?: data.total ?: data.available, now, minLines = 2)
            CapacityValues(
                "Total" to data.totalGiB, "Available" to data.availableGiB, "Effective used" to data.effectiveUsedGiB,
            )
            val updatedAt = state.updatedAt?.let(preciseTimeLabel::format) ?: "—"
            Text("Last successful update $updatedAt", style = MaterialTheme.typography.bodySmall, minLines = 2)
            MetricErrorSlot(issues.takeIf { it.isNotEmpty() }?.joinToString("\n"))
            Text("RAM utilisation history", style = MaterialTheme.typography.titleMedium)
            Text(
                history?.let { "Requested step · ${it.step.seconds} s" }.orEmpty(),
                style = MaterialTheme.typography.bodySmall, minLines = 2,
            )
            MetricChart(
                Metric("RAM", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history?.points.orEmpty()))),
                history?.from, history?.to, gapAfterMillis = history?.step?.toMillis()?.times(3)?.div(2) ?: Long.MAX_VALUE,
                placeholder = historyMessage,
                placeholderColor = if (historyFailed) MaterialTheme.colorScheme.error else Color.Unspecified,
                fixedAxisLines = 2,
            )
        }
    }
}

@Composable
private fun CapacityValues(vararg values: Pair<String, Double?>) {
    Column(Modifier.fillMaxWidth()) {
        values.forEach { (label, gib) ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    formatCapacity(gib) ?: "—", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun DiskCard(state: DiskState) {
    val data = state.data
    val history = state.history
    val utilisation = data.utilisation
    val now = rememberReadingTime(data.total, data.free, data.available)
    val status = diskStatus(state, now)
    val historyFailed = state.failed.any { it in diskHistoryQueries }
    val historyMessage = when {
        historyFailed -> "Disk history query incomplete"
        history == null -> "No disk history loaded for this range."
        !state.hasPlottableHistory -> "No disk measurements in this time range."
        else -> null
    }
    val staleReading = listOfNotNull(data.total, data.free, data.available)
        .any { it.sampleAge(now) != null && it.isStale(now) }
    val issues = listOfNotNull(
        state.error,
        "Stale reading".takeIf { staleReading },
        when {
            state.failed.any { it in diskCapacityQueries } -> "Disk capacity query incomplete"
            data.total != null && data.free != null && data.available != null && utilisation == null ->
                "Disk readings could not be combined."
            else -> null
        },
    )
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Root filesystem (/)", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("Disk", status, state.loading)
            }
            Text("/dev/sda1 · ext4", style = MaterialTheme.typography.bodySmall)
            Text(status.label, style = MaterialTheme.typography.labelMedium, minLines = 2)
            Text("Latest disk utilisation", style = MaterialTheme.typography.titleMedium)
            Text(
                formatValue(utilisation?.value, MetricUnit.PERCENT),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineLarge,
            )
            SampleAge(utilisation ?: data.total ?: data.available ?: data.free, now, minLines = 2)
            CapacityValues("Total" to data.totalGiB, "Used" to data.usedGiB, "Available" to data.availableGiB)
            val updatedAt = state.updatedAt?.let(preciseTimeLabel::format) ?: "—"
            Text("Last successful update $updatedAt", style = MaterialTheme.typography.bodySmall, minLines = 2)
            MetricErrorSlot(issues.takeIf { it.isNotEmpty() }?.joinToString("\n"))
            Text("Disk utilisation history", style = MaterialTheme.typography.titleMedium)
            Text(
                history?.let { "Requested step · ${it.step.seconds} s" }.orEmpty(),
                style = MaterialTheme.typography.bodySmall, minLines = 2,
            )
            MetricChart(
                Metric("Disk", MetricUnit.PERCENT, listOf(MetricSeries("Utilisation", history?.points.orEmpty()))),
                history?.from, history?.to, gapAfterMillis = history?.step?.toMillis()?.times(3)?.div(2) ?: Long.MAX_VALUE,
                placeholder = historyMessage,
                placeholderColor = if (historyFailed) MaterialTheme.colorScheme.error else Color.Unspecified,
                fixedAxisLines = 2,
            )
        }
    }
}

private val diskHistoryQueries = setOf(
    GrafanaQueryPart.DISK_SIZE_HISTORY, GrafanaQueryPart.DISK_FREE_HISTORY, GrafanaQueryPart.DISK_AVAILABLE_HISTORY,
)

private val diskCapacityQueries = setOf(
    GrafanaQueryPart.DISK_SIZE, GrafanaQueryPart.DISK_FREE, GrafanaQueryPart.DISK_AVAILABLE,
)

internal fun formatCapacity(gib: Double?): String? =
    gib?.let { "${NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(it)} GiB" }

@Composable
private fun NetworkCard(state: NetworkState) {
    val history = state.history
    val now = rememberReadingTime(state.rx, state.tx)
    val status = networkStatus(state, now)
    val rxSource = state.rx?.let { networkSourceStatus(it, now) }
    val txSource = state.tx?.let { networkSourceStatus(it, now) }
    val issues = listOfNotNull(
        state.error,
        "RX latest query failed".takeIf { GrafanaQueryPart.NETWORK_RX_LATEST in state.failed },
        "TX latest query failed".takeIf { GrafanaQueryPart.NETWORK_TX_LATEST in state.failed },
        "RX reading is stale".takeIf { rxSource?.isStale == true },
        "TX reading is stale".takeIf { txSource?.isStale == true },
        "RX history query failed".takeIf { GrafanaQueryPart.NETWORK_RX_HISTORY in state.failed },
        "TX history query failed".takeIf { GrafanaQueryPart.NETWORK_TX_HISTORY in state.failed },
    )
    val historyMessage = when {
        history == null -> "No network history loaded for this range."
        history.plottableDirections.isEmpty() -> "No network history available for this range."
        else -> null
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Network", style = MaterialTheme.typography.titleLarge)
                RefreshStatusIndicator("Network", status, state.loading)
            }
            Text("$NETWORK_DEVICE · 2-minute average", style = MaterialTheme.typography.bodySmall)
            Text(status.label, style = MaterialTheme.typography.labelMedium, minLines = 2)
            NetworkReading("Incoming (RX)", state.rx, rxSource, MaterialTheme.colorScheme.primary)
            NetworkReading("Outgoing (TX)", state.tx, txSource, MaterialTheme.colorScheme.tertiary)
            val updatedAt = state.updatedAt?.let(preciseTimeLabel::format) ?: "—"
            Text("Last successful update $updatedAt", style = MaterialTheme.typography.bodySmall, minLines = 2)
            MetricErrorSlot(issues.takeIf { it.isNotEmpty() }?.joinToString("\n"))
            Text("Network traffic history", style = MaterialTheme.typography.titleMedium)
            Text(
                history?.let { "Requested step · ${it.step.seconds} s" }.orEmpty(),
                style = MaterialTheme.typography.bodySmall, minLines = 2,
            )
            MetricChart(
                Metric("Network", MetricUnit.MEGABITS_PER_SECOND, history?.series.orEmpty()),
                history?.from, history?.to, gapAfterMillis = history?.step?.toMillis()?.times(3)?.div(2) ?: Long.MAX_VALUE,
                placeholder = historyMessage,
                fixedAxisLines = 2,
            )
        }
    }
}

@Composable
private fun NetworkReading(label: String, reading: MetricReading?, source: NetworkSourceStatus?, color: Color) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(
            formatNetworkRate(reading?.value),
            color = color, style = MaterialTheme.typography.headlineSmall, minLines = 2,
        )
        Text(source?.label.orEmpty(), style = MaterialTheme.typography.bodySmall, minLines = 2)
    }
}

@Composable
internal fun LastSuccessfulUpdate(updatedAt: Instant?, label: String = "Last successful update") {
    if (updatedAt != null) {
        Text(
            "$label ${preciseTimeLabel.format(updatedAt)}",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SampleAge(reading: MetricReading?, now: Instant, minLines: Int = 1) {
    val age = reading?.sampleAge(now)
    val label = when {
        reading == null -> ""
        age == null -> "Prometheus sample age unavailable"
        else -> "Prometheus sample age · ${age.seconds} s"
    }
    Text(label, style = MaterialTheme.typography.bodySmall, minLines = minLines)
}

@Composable
internal fun rememberReadingTime(vararg readings: MetricReading?): Instant =
    rememberDashboardTime(readings.any { it != null }, *readings)

@Composable
internal fun rememberDashboardTime(active: Boolean, vararg keys: Any?): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember(*keys) { mutableStateOf(Instant.now()) }
    LaunchedEffect(lifecycle, active, *keys) {
        if (active) {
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
    from: Instant?,
    to: Instant?,
    gapAfterMillis: Long = Long.MAX_VALUE,
    placeholder: String? = null,
    placeholderColor: Color = Color.Unspecified,
    fixedAxisLines: Int? = null,
) {
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val upper = when (metric.unit) {
        MetricUnit.PERCENT -> 100.0
        MetricUnit.MEGABITS_PER_SECOND -> {
            val maximum = metric.series.maxOfOrNull { series -> series.points.maxOfOrNull { it.value ?: 0.0 } ?: 0.0 }
            networkChartCeiling(maximum ?: 0.0)
        }
    }
    if (metric.unit == MetricUnit.MEGABITS_PER_SECOND) {
        Text(
            if (placeholder == null) "Scale · 0–${formatNetworkRate(upper)}" else "",
            style = MaterialTheme.typography.labelSmall, minLines = 2,
        )
    }
    val summary = metric.series.joinToString(". ") { series ->
        val values = series.points.mapNotNull { it.value }
        "${series.label}, low ${formatValue(values.minOrNull(), metric.unit)}, high ${formatValue(values.maxOrNull(), metric.unit)}"
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val chartHeight = if (maxWidth > 520.dp) 144.dp else 90.dp
        if (from == null || to == null || placeholder != null) {
            Box(Modifier.fillMaxWidth().height(chartHeight), contentAlignment = Alignment.CenterStart) {
                if (placeholder != null) Text(placeholder, color = placeholderColor)
            }
            return@BoxWithConstraints
        }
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
        val labelModifier = if (fixedAxisLines == null) Modifier else Modifier.weight(1f)
        Text(
            from?.let(timeLabel::format).orEmpty(), labelModifier, style = MaterialTheme.typography.labelSmall,
            minLines = fixedAxisLines ?: 1, maxLines = fixedAxisLines ?: Int.MAX_VALUE,
        )
        Text(
            to?.let(timeLabel::format).orEmpty(), labelModifier, style = MaterialTheme.typography.labelSmall,
            minLines = fixedAxisLines ?: 1, maxLines = fixedAxisLines ?: Int.MAX_VALUE,
            textAlign = if (fixedAxisLines == null) TextAlign.Unspecified else TextAlign.End,
        )
    }
}

private val timeLabel: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())

private val preciseTimeLabel: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

internal fun formatValue(value: Double?, unit: MetricUnit): String {
    if (value == null) return "Unavailable"
    return when (unit) {
        MetricUnit.PERCENT -> "${NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value)}%"
        MetricUnit.MEGABITS_PER_SECOND -> formatNetworkRate(value)
    }
}
