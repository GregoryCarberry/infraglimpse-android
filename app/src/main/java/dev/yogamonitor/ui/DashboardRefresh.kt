package dev.yogamonitor.ui

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun refreshDashboard(
    intervalMillis: Long?,
    manualRefresh: ReceiveChannel<Unit>,
    elapsedRealtimeMillis: () -> Long,
    refresh: suspend () -> Unit,
) {
    require(intervalMillis == null || intervalMillis > 0) { "Automatic refresh interval must be positive" }
    while (true) {
        currentCoroutineContext().ensureActive()
        val startedAt = elapsedRealtimeMillis()
        refresh()

        if (intervalMillis == null) {
            manualRefresh.receive()
        } else {
            val elapsed = elapsedRealtimeMillis() - startedAt
            // Skip every elapsed slot, including one at the exact completion time.
            val waitMillis = intervalMillis - elapsed % intervalMillis
            withTimeoutOrNull(waitMillis) { manualRefresh.receive() }
        }
    }
}
