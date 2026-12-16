package dev.steward

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiLeasesTest {
    private val empty = buildJsonObject {}

    @Test fun longTaskBlocksOtherUIsButNotPureNotificationReplyOrModelOnlyTask() = runTest {
        val leases = UiLeases { 7 }
        val opened = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val tools = TaskTools { name, _ -> calls += name; Observation(name, "ok") }
        val command = launch(start = CoroutineStart.UNDISPATCHED) {
            leases.task(7) {
                val commandScreen = screen(tools)
                commandScreen.perform("launch_app", empty)
                opened.complete(Unit)
                done.await()
                commandScreen.perform("read_ui", empty)
            }
        }
        opened.await()
        val notification = launch(start = CoroutineStart.UNDISPATCHED) {
            leases.task(7) {
                val actions = AgentActions(screen(tools), true) { false }
                assertEquals("no-remote-input", actions.perform("reply_notification", buildJsonObject { put("text", "ok") }).state)
                actions.perform("notification_ui", empty)
            }
        }
        val file = launch(start = CoroutineStart.UNDISPATCHED) { leases.task(7) { screen(tools).perform("file_ui", empty) } }
        val skill = launch(start = CoroutineStart.UNDISPATCHED) { leases.exclusive(7) { calls += "skill" } }
        val before = testScheduler.currentTime
        leases.task(7) {
            val direct = AgentActions(screen(tools), true) { calls += "direct"; true }
            assertEquals("replied", direct.perform("reply_notification", buildJsonObject { put("text", "你好") }).state)
        }
        leases.task(7) { calls += "model" }
        assertEquals(before, testScheduler.currentTime)
        assertEquals(listOf("launch_app", "direct", "model"), calls)
        assertTrue(notification.isActive && file.isActive && skill.isActive)
        done.complete(Unit)
        joinAll(command, notification, file, skill)
        assertEquals(listOf("launch_app", "direct", "model", "read_ui", "notification_ui", "file_ui", "skill"), calls)
    }

    @Test fun cancellationAndDisplayReplacementReleaseTheRightLease() = runTest {
        var display = 9
        val leases = UiLeases { display }
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            leases.exclusive(9) { awaitCancellation() }
        }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { leases.exclusive(9) { fail() } }
        cancelled.cancelAndJoin()
        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { leases.exclusive(9) { fail("Should never fall back to display zero") } }.exceptionOrNull()
        }
        display = 0
        owner.cancelAndJoin()
        assertEquals("DISPLAY_CHANGED", (replacement.await() as Park).reason)
        display = 9
        assertEquals("released", leases.exclusive(9) { "released" })
    }

    @Test fun scratchpadHasBoundedFieldsAndMayClearEitherValue() {
        val spec = messageTools.single { it.name == "update_scratchpad" }
        fun args(plan: String) = buildJsonObject { put("plan", plan); put("notes", "") }
        spec.validate(args("步".repeat(2000)))
        assertThrows(Park::class.java) { spec.validate(args("步".repeat(2001))) }
        assertThrows(Park::class.java) { spec.validate(buildJsonObject { put("notes", "缺计划") }) }
    }
}
