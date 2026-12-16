package dev.steward

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Build real WorkRequests and notifications, intercepting the queue before any worker can run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidWakeTest {
    private data class Job(val name: String, val policy: ExistingWorkPolicy, val request: OneTimeWorkRequest)
    private val queued = mutableListOf<Job>()
    private val cancelled = mutableListOf<String>()
    private val app get() = RuntimeEnvironment.getApplication()
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private lateinit var wake: AndroidWake
    private val run = TaskRun(taskId = "task-A", source = "com.example.notes",
        conversation = "私有会话", goal = "私有任务", scratchpad = "私有草稿", status = "WAITING_USER",
        wakeAtMs = System.currentTimeMillis() + 1_800_000L)

    @Before fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(true)
        wake = AndroidWake(app,
            enqueue = { name, policy, request -> queued += Job(name, policy, request) },
            cancel = { name -> cancelled += name })
    }

    private fun notice(task: TaskRun): Notification =
        notifications.activeNotifications.single { it.tag == WakeKey(task).name }.notification

    @Suppress("RestrictedApi")
    @Test fun earlyCallbackAfterClockRollbackQueuesOneReplacementForTheSameDeadline() {
        val wait = run.copy(status = "WAITING_REPLY")
        wake.afterClockRollback(wait)
        wake.afterClockRollback(wait.copy(status = "DONE"))
        val job = queued.single()
        assertEquals(WakeKey(wait).name, job.name)
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, job.policy)
        assertTrue(job.request.workSpec.initialDelay > 0)
        assertFalse(job.request.workSpec.isPeriodic)
    }

    @Suppress("RestrictedApi")
    @Test fun oneShotUsesOnlyTaskAndDeadlineWithStableRecoveryKeyAndNoPeriodicWork() {
        val wait = run.copy(status = "WAITING_REPLY")
        val next = wait.copy(wakeAtMs = wait.wakeAtMs + 1000)
        val other = wait.copy(taskId = "task-B")
        val start = System.currentTimeMillis()
        wake.arm(wait)
        val end = System.currentTimeMillis()
        wake.arm(wait.copy(goal = "变化后的目标"))
        wake.arm(next)
        wake.arm(other)
        wake.arm(wait.copy(status = "SCHEDULED", scheduleKind = "DAILY", wakeAtMs = start - 1))
        wake.arm(wait.copy(status = "DONE"))
        assertEquals(5, queued.size)
        assertEquals(queued[0].name, queued[1].name)
        assertEquals(4, queued.map { it.name }.distinct().size)
        assertTrue(queued.all { it.policy == ExistingWorkPolicy.KEEP && !it.request.workSpec.isPeriodic })
        val spec = queued[0].request.workSpec
        assertEquals(StewardWakeWorker::class.java.name, spec.workerClassName)
        assertTrue(spec.initialDelay in (wait.wakeAtMs - end)..(wait.wakeAtMs - start))
        assertEquals(0L, queued.last().request.workSpec.initialDelay)
        assertEquals(mapOf("taskId" to wait.taskId, "wakeAtMs" to wait.wakeAtMs), spec.input.keyValueMap)
        assertTrue(notifications.activeNotifications.isEmpty())
        wake.disarm(next)
        assertEquals(listOf(queued[2].name), cancelled)
    }

    @Test fun humanActionsArePrivateImmutableOneShotAndBoundToTheExactDeadline() {
        wake.arm(run)
        wake.arm(run)
        assertEquals(1, notifications.activeNotifications.size)
        val note = notice(run)
        assertTrue(note.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(Notification.VISIBILITY_PRIVATE, note.visibility)
        assertTrue(note.timeoutAfter in 1L..1_800_000L)
        assertFalse(note.extras.toString().contains("私有"))
        assertEquals(listOf("已验证·继续", "取消并转工单"), note.actions.map { it.title.toString() })
        val commands = listOf(StewardService.RESUME_TASK, StewardService.CANCEL_TASK)
        note.actions.forEachIndexed { index, button ->
            assertTrue(button.isAuthenticationRequired)
            val pending = shadowOf(button.actionIntent)
            assertTrue(pending.isForegroundService)
            assertTrue(pending.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            assertTrue(pending.flags and PendingIntent.FLAG_ONE_SHOT != 0)
            val intent = pending.savedIntent
            assertEquals(ComponentName(app, StewardService::class.java), intent.component)
            assertEquals(commands[index], intent.action)
            assertEquals(WakeKey(run), WakeKey.from(intent))
            assertNull(WakeKey.from(Intent(intent).putExtra("wakeAtMs", run.wakeAtMs + 1)))
            assertNull(WakeKey.from(Intent(intent).putExtra("taskId", "task-B")))
        }
        assertNotEquals(note.actions[0].actionIntent, note.actions[1].actionIntent)
    }

    @Test fun dismissDuringWorkerExecutionCannotCancelTheWorkerOrAnyOtherWait() {
        val replacement = run.copy(wakeAtMs = run.wakeAtMs + 60_000L)
        val other = run.copy(taskId = "task-B")
        listOf(run, replacement, other).forEach(wake::arm)
        val old = notice(run)
        val fresh = notice(replacement)
        assertNotEquals(old.actions[0].actionIntent, fresh.actions[0].actionIntent)
        assertNotEquals(old.actions[0].actionIntent, notice(other).actions[0].actionIntent)
        wake.dismiss(run)
        assertTrue(cancelled.isEmpty())
        assertTrue(old.actions.all { shadowOf(it.actionIntent).isCanceled })
        assertTrue(fresh.actions.none { shadowOf(it.actionIntent).isCanceled })
        wake.disarm(other)
        assertEquals(listOf(WakeKey(other).name), cancelled)
        assertEquals(WakeKey(replacement).name, notifications.activeNotifications.single().tag)
    }

    @Test fun disabledOrExpiredNotificationsNeverSuppressTheOneShotTimeout() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        wake.arm(run)
        assertTrue(notifications.activeNotifications.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(false)
        wake.arm(run)
        shadowOf(notifications).setNotificationsEnabled(true)
        wake.arm(run.copy(wakeAtMs = System.currentTimeMillis() - 100))
        assertTrue(notifications.activeNotifications.isEmpty())
        assertEquals(3, queued.size)
    }
}
