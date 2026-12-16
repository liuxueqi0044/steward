package dev.steward

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

internal interface WakeEffects {
    fun arm(run: TaskRun)
    fun disarm(run: TaskRun)
    /** A firing worker must not cancel itself while its result is still being committed. */
    fun dismiss(run: TaskRun) {}
}

private const val TASK = "taskId"
private const val DUE = "wakeAtMs"
private const val CHANNEL = "steward.verification"
private const val NOTICE = 101

/** Extras alone do not distinguish two PendingIntents. Include the exact wait in the URI as well. */
internal data class WakeKey(val taskId: String, val due: Long) {
    constructor(run: TaskRun) : this(run.taskId, run.wakeAtMs)
    val name = "steward.wake." + digest("$taskId|$due")
    private val uri = Uri.fromParts("steward-wake", name, null)

    fun intent(app: Context, action: String): Intent = Intent(app, StewardService::class.java)
        .setAction(action).setData(uri).putExtra(TASK, taskId).putExtra(DUE, due)

    companion object {
        fun from(intent: Intent): WakeKey? {
            val task = intent.getStringExtra(TASK)?.takeIf { it.isNotBlank() } ?: return null
            val due = intent.getLongExtra(DUE, 0L).takeIf { it > 0 } ?: return null
            return WakeKey(task, due).takeIf { it.uri == intent.data }
        }
    }
}

class StewardWakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val task = inputData.getString(TASK)?.takeIf { it.isNotBlank() } ?: return Result.failure()
        val due = inputData.getLong(DUE, 0L).takeIf { it > 0 } ?: return Result.failure()
        return try {
            if (System.currentTimeMillis() < due) {
                // A wall-clock rollback can make the elapsed-time WorkRequest arrive early.
                val run = StewardDb.get(applicationContext).ledger().runById(task)
                if (run?.wakeAtMs == due) AndroidWake(applicationContext).afterClockRollback(run)
            } else WakeRouter.fire(applicationContext, task, due)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

internal class AndroidWake(
    context: Context,
    private val enqueue: (String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit = { name, policy, request ->
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(name, policy, request)
    },
    private val cancel: (String) -> Unit = { name ->
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(name)
    }
) : WakeEffects {
    private val app = context.applicationContext
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    override fun arm(run: TaskRun) = schedule(run, ExistingWorkPolicy.KEEP)

    // KEEP would discard the replacement while this worker is still running.
    internal fun afterClockRollback(run: TaskRun) = schedule(run, ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun schedule(run: TaskRun, policy: ExistingWorkPolicy) {
        if (run.status !in setOf("SCHEDULED", "WAITING_USER", "WAITING_REPLY")) return
        require(run.taskId.isNotBlank() && run.wakeAtMs > 0L)
        val key = WakeKey(run)
        val delay = (key.due - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<StewardWakeWorker>()
            .setInputData(workDataOf(TASK to key.taskId, DUE to key.due))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        enqueue(key.name, policy, request)
        if (run.status == "WAITING_USER" && delay > 0) {
            try {
                notifyOwner(key, run.source, delay)
            } catch (_: SecurityException) {
                // Permission may be revoked while posting. The one-shot timeout is already armed.
            }
        }
    }

    private fun notifyOwner(key: WakeKey, source: String, delay: Long) {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val notifications = manager
        if (!notifications.areNotificationsEnabled()) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "等待机主验证", NotificationManager.IMPORTANCE_DEFAULT))
        if (notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        if (notifications.activeNotifications.any { it.tag == key.name && it.id == NOTICE }) return
        val deadline = Instant.ofEpochMilli(key.due).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
        val sourceLabel = runCatching {
            app.packageManager.getApplicationInfo(source, 0).loadLabel(app.packageManager).toString().take(24)
        }.getOrDefault("Steward")
        fun action(label: String, command: String): Notification.Action {
            val pending = PendingIntent.getForegroundService(app, 0, key.intent(app, command),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            return Notification.Action.Builder(null, label, pending).setAuthenticationRequired(true).build()
        }
        val notice = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("$sourceLabel · 等待机主验证")
            .setContentText("请手动处理验证，$deadline 前未继续将转为电脑工单。")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(delay)
            .addAction(action("已验证·继续", StewardService.RESUME_TASK))
            .addAction(action("取消并转工单", StewardService.CANCEL_TASK))
            .build()
        notifications.notify(key.name, NOTICE, notice)
    }

    override fun disarm(run: TaskRun) {
        try {
            cancel(WakeKey(run).name)
        } finally {
            dismiss(run)
        }
    }

    override fun dismiss(run: TaskRun) {
        val key = WakeKey(run)
        manager.cancel(key.name, NOTICE)
        for (action in listOf(StewardService.RESUME_TASK, StewardService.CANCEL_TASK)) {
            PendingIntent.getForegroundService(app, 0, key.intent(app, action),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)?.cancel()
        }
    }
}
