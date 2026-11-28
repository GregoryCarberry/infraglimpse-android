package dev.yogamonitor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import dev.yogamonitor.data.BYTES_PER_GIB
import dev.yogamonitor.data.DiskData
import dev.yogamonitor.data.MetricReading
import dev.yogamonitor.data.PiHoleMetric
import dev.yogamonitor.data.PiHoleMetricStatus
import dev.yogamonitor.data.PiHoleSnapshot
import dev.yogamonitor.data.PiHoleState
import dev.yogamonitor.data.Settings
import dev.yogamonitor.metrics.HistoryRange
import dev.yogamonitor.metrics.MetricPoint
import dev.yogamonitor.metrics.MetricSeries
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DashboardAccessibilitySemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun summaryCardsGroupRepresentativeMeasurementsAndFreshness() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    CpuSummaryCard(currentCpu(), onOpen = {})
                    RamSummaryCard(currentRam(), onOpen = {})
                    DiskSummaryCard(currentDisk(), onOpen = {})
                    NetworkSummaryCard(currentNetwork(), onOpen = {})
                }
            }
        }

        assertDescription("CPU", "Latest utilisation 25%", "Five-minute average 12.5%", "Current measurements")
        assertDescription("RAM", "Latest utilisation 60%", "Available memory 4 GiB", "Current measurements")
        assertDescription("Root disk", "Latest utilisation 40%", "Available capacity 60 GiB", "Current measurements")
        assertDescription("Network", "Incoming (RX) 2 Mb/s", "Outgoing (TX) 1 Mb/s", "Current measurements")
    }

    @Test
    fun unavailableAndStaleReadingsAreNotDescribedAsCurrent() {
        val cpu = mutableStateOf(CpuState(updatedAt = now))
        composeRule.setContent { MaterialTheme { CpuSummaryCard(cpu.value, onOpen = {}) } }

        assertDescription("Latest utilisation Unavailable", "Measurements unavailable")
        composeRule.onAllNodes(describes("Current measurements")).assertCountEquals(0)

        composeRule.runOnIdle {
            cpu.value = currentCpu().copy(
                latest = reading(25.0, ageSeconds = 60),
                average = reading(12.5, ageSeconds = 60),
            )
        }
        assertDescription("Latest utilisation 25%", "Stale measurements")
        composeRule.onAllNodes(describes("Current measurements")).assertCountEquals(0)
    }

    @Test
    fun historyChipsExposeFullDurationsAndExactlyOneSelection() {
        val selected = mutableStateOf(HistoryRange.ONE_HOUR)
        val selections = mutableListOf<HistoryRange>()
        composeRule.setContent {
            MaterialTheme {
                MonitoringControls(
                    selected = selected.value,
                    onRangeSelected = {
                        selections += it
                        selected.value = it
                    },
                    onRefresh = {},
                )
            }
        }

        val fifteen = composeRule.onNodeWithContentDescription("15 minutes")
        val oneHour = composeRule.onNodeWithContentDescription("1 hour")
        val sixHours = composeRule.onNodeWithContentDescription("6 hours")
        val oneDay = composeRule.onNodeWithContentDescription("24 hours")
        listOf(fifteen, oneHour, sixHours, oneDay).forEach { it.assertExists().assertHasClickAction() }
        oneHour.assertIsSelected()
        fifteen.assertIsNotSelected()
        sixHours.assertIsNotSelected()
        oneDay.assertIsNotSelected()
        composeRule.onAllNodes(isSelected()).assertCountEquals(1)

        sixHours.performClick()
        composeRule.runOnIdle { assertEquals(listOf(HistoryRange.SIX_HOURS), selections) }
        sixHours.assertIsSelected()
        oneHour.assertIsNotSelected()
        composeRule.onAllNodes(isSelected()).assertCountEquals(1)
    }

    @Test
    fun refreshControlHasOneButtonActionWithIntendedLabel() {
        var refreshCount = 0
        composeRule.setContent {
            MaterialTheme { MonitoringRefreshButton { refreshCount += 1 } }
        }

        val buttonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val refresh = composeRule.onNodeWithContentDescription("Refresh monitoring data")
        refresh.assert(buttonRole).assertHasClickAction().assertIsEnabled()
        refresh.performClick()
        composeRule.runOnIdle { assertEquals(1, refreshCount) }
    }

    @Test
    fun piHoleCardDescribesValuesUnitsAndExporterSeparately() {
        val sample = now.minusSeconds(5)
        val snapshot = PiHoleSnapshot(
            now,
            PiHoleMetric(false, sample, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(0.0, sample, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(0.0, sample, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(false, sample, PiHoleMetricStatus.CURRENT),
        )
        composeRule.setContent {
            MaterialTheme { PiHoleSummaryCard(PiHoleState(current = snapshot), Duration.ofSeconds(45), now) }
        }
        assertDescription("Pi-hole", "Status Disabled", "DNS queries today 0", "Ads blocked today 0%")
        assertDescription("Exporter scrape Scrape unavailable", "Partial data")
    }

    @Test
    fun piHoleRetainedDataIsMarkedPreviousAndStale() {
        val snapshot = PiHoleSnapshot(
            now,
            PiHoleMetric(true, now.minusSeconds(60), PiHoleMetricStatus.STALE),
            PiHoleMetric(12.0, now.minusSeconds(60), PiHoleMetricStatus.STALE),
            PiHoleMetric(50.0, now.minusSeconds(60), PiHoleMetricStatus.STALE),
            PiHoleMetric(true, now.minusSeconds(60), PiHoleMetricStatus.STALE),
        )
        composeRule.setContent {
            MaterialTheme { PiHoleSummaryCard(PiHoleState(previous = snapshot), Duration.ofSeconds(45), now) }
        }
        assertDescription("Previous data retained", "Previous data")
        assertDescription("DNS queries today 12 · stale", "Ads blocked today 50% · stale")
    }

    @Test
    fun piHoleLoadingStateIsAnnouncedWithoutInventingValues() {
        composeRule.setContent {
            MaterialTheme { PiHoleSummaryCard(PiHoleState(loading = true), Duration.ofSeconds(45), now) }
        }
        assertDescription("Pi-hole", "Refreshing Pi-hole", "DNS queries today Unavailable")
    }

    @Test
    fun piHoleSectionIsHiddenUntilConfiguredAndFitsNarrowLargeTextLayouts() {
        val configuredState = mutableStateOf(false)
        val scaleState = mutableStateOf(1f)
        val configured = MonitorState(
            settings = Settings(),
            piHole = PiHoleState(current = PiHoleSnapshot(
                now,
                PiHoleMetric(true, now, PiHoleMetricStatus.CURRENT),
                PiHoleMetric(0.0, now, PiHoleMetricStatus.CURRENT),
                PiHoleMetric(0.0, now, PiHoleMetricStatus.CURRENT),
                PiHoleMetric(true, now, PiHoleMetricStatus.CURRENT),
            )),
            piHoleConfigured = true,
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(1f, scaleState.value)) {
                MaterialTheme {
                    Box(Modifier.width(320.dp)) {
                        PiHoleDashboardSection(if (configuredState.value) configured else MonitorState(Settings()), Duration.ofSeconds(45))
                    }
                }
            }
        }
        composeRule.onAllNodes(describes("Pi-hole")).assertCountEquals(0)
        listOf(1f, 1.5f, 2f).forEach { scale ->
            composeRule.runOnIdle { configuredState.value = true; scaleState.value = scale }
            composeRule.onAllNodes(describes("DNS queries today 0", "Ads blocked today 0%")).assertCountEquals(1)
        }
    }

    @Test
    fun piHoleFreshnessReevaluatesWithoutAnotherNetworkResult() {
        val clock = mutableStateOf(now)
        val snapshot = PiHoleSnapshot(
            now,
            PiHoleMetric(true, now, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(12.0, now, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(50.0, now, PiHoleMetricStatus.CURRENT),
            PiHoleMetric(true, now, PiHoleMetricStatus.CURRENT),
        )
        composeRule.setContent {
            MaterialTheme { PiHoleSummaryCard(PiHoleState(current = snapshot), Duration.ofSeconds(45), clock.value) }
        }
        assertDescription("Current measurements")
        composeRule.runOnIdle { clock.value = now.plusSeconds(45) }
        assertDescription("Stale measurements", "DNS queries today 12 · stale")
    }

    private fun assertDescription(vararg fragments: String) {
        val matcher = describes(*fragments)
        composeRule.onNode(matcher).assert(matcher)
    }

    private fun describes(vararg fragments: String) = SemanticsMatcher("content description contains expected measurement context") { node ->
        val descriptions = if (node.config.contains(SemanticsProperties.ContentDescription)) {
            node.config[SemanticsProperties.ContentDescription]
        } else {
            emptyList()
        }
        val description = descriptions.joinToString(" ")
        fragments.all(description::contains)
    }

    private fun reading(value: Double, ageSeconds: Long = 10) =
        MetricReading(value, now, now.minusSeconds(ageSeconds))

    private fun currentCpu() = CpuState(
        history = MetricHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15), null,
            listOf(MetricPoint(now.minusSeconds(15), 25.0)),
        ),
        latest = reading(25.0),
        average = reading(12.5),
        updatedAt = now,
    )

    private fun currentRam() = RamState(
        data = dev.yogamonitor.data.RamData(
            utilisation = reading(60.0),
            total = reading(8 * BYTES_PER_GIB),
            available = reading(4 * BYTES_PER_GIB),
        ),
        history = MetricHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15), null,
            listOf(MetricPoint(now.minusSeconds(15), 60.0)),
        ),
        updatedAt = now,
    )

    private fun currentDisk() = DiskState(
        data = DiskData(
            total = reading(100 * BYTES_PER_GIB),
            free = reading(60 * BYTES_PER_GIB),
            available = reading(60 * BYTES_PER_GIB),
        ),
        history = MetricHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15), null,
            listOf(MetricPoint(now.minusSeconds(15), 40.0)),
        ),
        updatedAt = now,
    )

    private fun currentNetwork() = NetworkState(
        rx = reading(2.0),
        tx = reading(1.0),
        history = NetworkHistory(
            now.minusSeconds(60), now, Duration.ofSeconds(15),
            listOf(
                MetricSeries("RX", listOf(MetricPoint(now.minusSeconds(15), 2.0))),
                MetricSeries("TX", listOf(MetricPoint(now.minusSeconds(15), 1.0))),
            ),
        ),
        updatedAt = now,
    )

    private val now: Instant = Instant.now()
}
