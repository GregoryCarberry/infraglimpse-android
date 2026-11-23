package dev.yogamonitor.ui

import dev.yogamonitor.metrics.HistoryRange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardRefreshTest {
    @Test
    fun rejectsNonPositiveIntervalsBeforeStartingAnyRefresh() = runTest {
        for (interval in listOf(0L, -1L, Long.MIN_VALUE)) {
            val failure = runCatching {
                refreshDashboard(interval, Channel(Channel.RENDEZVOUS), { testScheduler.currentTime }) {
                    error("An invalid interval must not start a refresh")
                }
            }.exceptionOrNull()
            assertTrue("Interval $interval must be rejected", failure is IllegalArgumentException)
        }
    }

    @Test
    fun smallestPositiveIntervalWaitsOneMillisecondAfterImmediateCompletion() = runTest {
        val starts = mutableListOf<Long>()
        schedule(intervalMillis = 1) { starts += testScheduler.currentTime }
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(0L, 1L, 2L), starts)
    }

    @Test
    fun largestPositiveIntervalStaysIdleAndCanBeInterruptedByManualRefresh() = runTest {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        val starts = mutableListOf<Long>()
        schedule(intervalMillis = Long.MAX_VALUE, manual = manual) { starts += testScheduler.currentTime }
        advanceTimeBy(300_000)
        runCurrent()
        assertEquals(listOf(0L), starts)
        assertTrue(manual.trySend(Unit).isSuccess)
        runCurrent()
        assertEquals(listOf(0L, 300_000L), starts)
    }

    @Test
    fun startsImmediatelyAndUsesStartTimesAfterNormalCompletion() = runTest {
        val starts = mutableListOf<Long>()
        schedule {
            starts += testScheduler.currentTime
            delay(2_000)
        }
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceTimeBy(45_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L, 30_000L, 45_000L), starts)
    }

    @Test
    fun slowRequestsUseOnlyTheRemainingTimeBeforeTheNextSlot() = runTest {
        val starts = mutableListOf<Long>()
        schedule {
            starts += testScheduler.currentTime
            delay(14_000)
        }
        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 15_000L), starts)
    }

    @Test
    fun repeatedOverrunsSkipElapsedSlotsWithoutOverlapOrCatchUp() = runTest {
        val starts = mutableListOf<Long>()
        var active = 0
        schedule {
            assertEquals(0, active++)
            starts += testScheduler.currentTime
            try {
                delay(40_000)
            } finally {
                active--
            }
        }
        advanceTimeBy(44_999)
        runCurrent()
        assertEquals(listOf(0L), starts)
        assertEquals(0, active)
        advanceTimeBy(90_001)
        runCurrent()
        assertEquals(listOf(0L, 45_000L, 90_000L, 135_000L), starts)
        assertEquals(1, active)
    }

    @Test
    fun completionExactlyOnABoundaryDoesNotStartAnotherRequestImmediately() = runTest {
        val starts = mutableListOf<Long>()
        schedule {
            starts += testScheduler.currentTime
            delay(15_000)
        }
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(listOf(0L, 30_000L), starts)
    }

    @Test
    fun manualTapWhileIdleReanchorsAutomaticRefreshAndBurstsDoNotQueue() = runTest {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        val starts = mutableListOf<Long>()
        schedule(manual = manual) {
            starts += testScheduler.currentTime
            delay(2_000)
        }
        runCurrent()
        assertFalse(manual.trySend(Unit).isSuccess)
        advanceTimeBy(10_000)
        assertTrue(manual.trySend(Unit).isSuccess)
        assertFalse(manual.trySend(Unit).isSuccess)
        runCurrent()
        assertFalse(manual.trySend(Unit).isSuccess)
        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(listOf(0L, 10_000L), starts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 10_000L, 25_000L), starts)
    }

    @Test
    fun manualTapAtDeadlineBeforeTimerDispatchStartsOnlyOneRefresh() = runTest {
        verifyManualTapAtDeadline(manualFirst = true)
    }

    @Test
    fun manualTapAtDeadlineAfterTimerDispatchStartsOnlyOneRefresh() = runTest {
        verifyManualTapAtDeadline(manualFirst = false)
    }

    @Test
    fun manualModeRefreshesOnEntryAndThenOnlyOnDemand() = runTest {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        val starts = mutableListOf<Long>()
        schedule(intervalMillis = null, manual = manual) { starts += testScheduler.currentTime }
        advanceTimeBy(60_000)
        assertEquals(listOf(0L), starts)
        assertTrue(manual.trySend(Unit).isSuccess)
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(listOf(0L, 60_000L), starts)
    }

    @Test
    fun leavingDashboardCancelsAnActiveRequestAndResumeStartsImmediately() = runTest {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        var canceled = false
        val job = schedule(manual = manual) {
            try {
                delay(20_000)
            } finally {
                canceled = true
            }
        }
        advanceTimeBy(1_000)
        job.cancelAndJoin()
        assertTrue(canceled)
        assertFalse(manual.trySend(Unit).isSuccess)

        advanceTimeBy(60_000)
        val resumedStarts = mutableListOf<Long>()
        schedule(manual = manual) { resumedStarts += testScheduler.currentTime }
        runCurrent()
        assertEquals(listOf(61_000L), resumedStarts)
    }

    @Test
    fun cancellationDuringDelayDiscardsTheScheduledRefreshAndDisarmsManualTaps() = runTest {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        val starts = mutableListOf<Long>()
        val job = schedule(manual = manual) { starts += testScheduler.currentTime }
        advanceTimeBy(1_000)
        job.cancelAndJoin()
        assertFalse(manual.trySend(Unit).isSuccess)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(0L), starts)
    }

    @Test
    fun rangeAndCredentialRestartsDiscardObsoleteWorkBeforeStartingNewRequests() = runTest {
        val starts = mutableListOf<Pair<HistoryRange, Int>>()
        val completed = mutableListOf<Pair<HistoryRange, Int>>()
        var active = false
        fun start(range: HistoryRange, revision: Int) = schedule {
            assertFalse(active)
            active = true
            starts += range to revision
            try {
                delay(5_000)
                completed += range to revision
            } finally {
                active = false
            }
        }

        val original = start(HistoryRange.ONE_HOUR, 0)
        advanceTimeBy(1_000)
        original.cancelAndJoin()
        val changedRange = start(HistoryRange.FIFTEEN_MINUTES, 0)
        advanceTimeBy(1_000)
        changedRange.cancelAndJoin()
        start(HistoryRange.FIFTEEN_MINUTES, 1)
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(
            listOf(HistoryRange.ONE_HOUR to 0, HistoryRange.FIFTEEN_MINUTES to 0, HistoryRange.FIFTEEN_MINUTES to 1),
            starts,
        )
        assertEquals(listOf(HistoryRange.FIFTEEN_MINUTES to 1), completed)
    }

    private suspend fun TestScope.verifyManualTapAtDeadline(manualFirst: Boolean) {
        val manual = Channel<Unit>(Channel.RENDEZVOUS)
        val starts = mutableListOf<Long>()
        var active = false
        val job = schedule(manual = manual) {
            assertFalse(active)
            active = true
            starts += testScheduler.currentTime
            try {
                delay(2_000)
            } finally {
                active = false
            }
        }

        // Advance to the deadline without running tasks at that instant.
        advanceTimeBy(15_000)
        assertEquals(listOf(0L), starts)
        if (manualFirst) {
            assertTrue(manual.trySend(Unit).isSuccess)
            runCurrent()
        } else {
            runCurrent()
            assertFalse(manual.trySend(Unit).isSuccess)
        }
        assertEquals(listOf(0L, 15_000L), starts)
        assertTrue(active)
        assertFalse(manual.trySend(Unit).isSuccess)

        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(listOf(0L, 15_000L), starts)
        assertFalse(active)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 15_000L, 30_000L), starts)

        job.cancelAndJoin()
        assertFalse(active)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf(0L, 15_000L, 30_000L), starts)
    }

    private fun TestScope.schedule(
        intervalMillis: Long? = 15_000L,
        manual: Channel<Unit> = Channel(Channel.RENDEZVOUS),
        refresh: suspend () -> Unit,
    ) = backgroundScope.launch {
        refreshDashboard(intervalMillis, manual, { testScheduler.currentTime }, refresh)
    }
}
