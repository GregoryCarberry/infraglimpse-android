package dev.yogamonitor.ui

import dev.yogamonitor.metrics.HistoryRange
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitoringControlsTest {
    @Test
    fun compactLabelsMatchTheExistingRangesInDisplayOrder() {
        assertEquals(listOf("15m", "1h", "6h", "24h"), HistoryRange.entries.map { it.compactLabel })
        assertEquals(listOf(15L, 60L, 360L, 1440L), HistoryRange.entries.map { it.duration.toMinutes() })
    }

    @Test
    fun accessibilityLabelsUseFullDurationNames() {
        assertEquals(
            listOf("15 minutes", "1 hour", "6 hours", "24 hours"),
            HistoryRange.entries.map { it.fullDurationLabel },
        )
    }
}
