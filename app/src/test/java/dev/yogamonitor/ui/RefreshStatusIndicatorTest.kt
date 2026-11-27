package dev.yogamonitor.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshStatusIndicatorTest {
    @Test
    fun activeDescriptionIncludesTheDegradedCondition() {
        val conditions = mapOf(
            RefreshStatus.STALE to "Stale measurements",
            RefreshStatus.PARTIAL to "Partial data",
            RefreshStatus.UNVERIFIED to "Source freshness unverified",
            RefreshStatus.PREVIOUS to "Previous data",
            RefreshStatus.UNAVAILABLE to "Measurements unavailable",
            RefreshStatus.ERROR to "Refresh failed",
        )
        conditions.forEach { (status, condition) ->
            assertEquals("Refreshing CPU · $condition", status.description("CPU", refreshing = true))
        }
    }

    @Test
    fun initialAndCurrentRefreshesAnnounceTheActiveRefresh() {
        assertEquals("Refreshing CPU", RefreshStatus.WAITING.description("CPU", refreshing = true))
        assertEquals("Refreshing CPU", RefreshStatus.CURRENT.description("CPU", refreshing = true))
    }

    @Test
    fun idleDescriptionsIdentifyTheMetricAndItsCondition() {
        RefreshStatus.entries.forEach { status ->
            assertEquals("CPU · ${status.label}", status.description("CPU", refreshing = false))
        }
    }
}
