package dev.steward.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NonBlockingLaneSchedulerTest {
    @Test fun FIFOWithinAConversationAndOtherChatsKeepRunning() = runTest {
        val scheduler = NonBlockingLaneScheduler(this)
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        scheduler.submit("A") { order.add("A1"); release.await(); order.add("A2") }
        scheduler.submit("A") { order.add("A3") }
        scheduler.submit("B") { order.add("B") }
        runCurrent()
        assertEquals(listOf("A1", "B"), order)
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("A1", "B", "A2", "A3"), order)
    }

    @Test fun cancellingQueuedJobDoesNotAllowOvertakingItsPredecessor() = runTest {
        val scheduler = NonBlockingLaneScheduler(this)
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<Int>()
        scheduler.submit("chat") { release.await(); events.add(1) }
        val cancelled = scheduler.submit("chat") { events.add(2) }
        scheduler.submit("chat") { events.add(3) }
        cancelled.cancel()
        runCurrent()
        assertTrue(events.isEmpty())
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(1, 3), events)
    }

    @Test fun sameDisplayIsExclusiveAndAnotherDisplayIsIndependent() = runTest {
        val scheduler = NonBlockingLaneScheduler(this)
        val release = CompletableDeferred<Unit>()
        val actions = mutableListOf<String>()
        val first = scheduler.submit("first") {
            scheduler.withDisplay(1) { actions.add("start"); release.await(); error("unreachable") }
        }
        scheduler.submit("second") { scheduler.withDisplay(1) { actions.add("next") } }
        scheduler.submit("third") { scheduler.withDisplay(2) { actions.add("other") } }
        runCurrent()
        assertEquals(listOf("start", "other"), actions)
        first.cancel()
        advanceUntilIdle()
        assertEquals(listOf("start", "other", "next"), actions)
    }

    @Test fun failedJobReleasesDisplayAndLaneWhilePreservingCause() = runTest {
        val scheduler = NonBlockingLaneScheduler(this)
        val failure = IllegalStateException("blocked screen")
        val failed = scheduler.submit("chat") { scheduler.withDisplay(1) { throw failure } }
        var cause: Throwable? = null
        failed.invokeOnCompletion { cause = it?.cause }
        var ran = false
        scheduler.submit("chat") { ran = scheduler.withDisplay(1) { true } }
        advanceUntilIdle()
        assertTrue(failed.isCancelled)
        assertEquals(failure, cause)
        assertTrue(ran)
    }

    @Test fun cancellingActiveJobAdvancesTheSameLane() = runTest {
        val scheduler = NonBlockingLaneScheduler(this)
        val first = scheduler.submit("chat") { awaitCancellation() }
        var ran = false
        scheduler.submit("chat") { ran = true }
        runCurrent()
        assertFalse(ran)
        first.cancel()
        advanceUntilIdle()
        assertTrue(ran)
    }

    @Test fun threeConsecutiveUnchangedResultsParkAndProgressResetsCount() {
        val guard = StallGuard()
        assertFalse(guard.observe("initial"))
        assertFalse(guard.observe("initial"))
        assertFalse(guard.observe("initial"))
        assertFalse(guard.observe("step"))
        assertFalse(guard.observe("step"))
        assertFalse(guard.observe("step"))
        assertTrue(guard.observe("step"))
        assertFalse(guard.observe("new"))
    }
}
