package dev.steward

import android.content.Context
import androidx.room.withTransaction
import dev.steward.core.Command
import dev.steward.core.Signal
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

internal const val USER_VERIFIED = "机主点击已验证·继续，请先核对当前页面。"
private const val MIN_DAILY_GAP = 12 * 3_600_000L

/** Use local wall time for the requested minute. Tolerate normal WorkManager jitter without skipping the next day, while preventing catch-up bursts. */
internal fun nextDaily(hhmm: String, now: Long, previous: Long? = null, zone: ZoneId = ZoneId.systemDefault()): Long {
    val clock = Instant.ofEpochMilli(now).atZone(zone)
    val time = LocalTime.parse(hhmm)
    var candidate = clock.toLocalDate().atTime(time).atZone(zone)
    if (candidate.toInstant().toEpochMilli() <= now)
        candidate = clock.toLocalDate().plusDays(1).atTime(time).atZone(zone)
    if (previous != null) {
        val min = previous + MIN_DAILY_GAP
        while (candidate.toInstant().toEpochMilli() < min) {
            candidate = candidate.toLocalDate().plusDays(1).atTime(time).atZone(zone)
        }
    }
    return candidate.toInstant().toEpochMilli()
}

internal sealed interface DispatchWake {
    data class Occurrence(val event: Event) : DispatchWake
    data class Resume(val run: TaskRun) : DispatchWake
    data class Parked(val run: TaskRun) : DispatchWake
}

/**
 * Database transitions are the authority. WorkManager and notification intents only deliver
 * (taskId, due) hints. Duplicate, stale, late and competing callbacks cannot claim a run twice.
 */
internal class TaskEvents(
    private val store: StewardDb,
    private val effects: WakeEffects,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val db = store.ledger()

    suspend fun register(cmd: Command, options: Options): Boolean {
        cmd.validate()
        val rule = requireNotNull(cmd.schedule)
        val key = "rule_" + cmd.ruleId
        val at = now()
        val sanitized = cmd.copy(reply_text = Guard.scrub(cmd.reply_text, options))
        val serialized = wire.encodeToString(sanitized)
        var pending: TaskRun? = null
        var cancel: TaskRun? = null
        val accepted = store.withTransaction {
            val existing = db.runById(key)
            val prior = db.duplicate("cmd:${cmd.cmd_id}")
            if (prior != null) {
                if (prior.text != serialized) return@withTransaction false
                pending = existing?.takeIf { it.status == "SCHEDULED" }
                return@withTransaction true
            }
            // A cancellation tombstone also wins if an older rule arrives after it.
            if (rule.enabled && existing != null) return@withTransaction false
            if (!rule.enabled && existing != null && existing.source != cmd.target_app) return@withTransaction false
            val due = when {
                !rule.enabled -> 0L
                rule.kind == "ONCE" -> requireNotNull(rule.run_at_epoch_ms)
                else -> nextDaily(requireNotNull(rule.daily_hhmm), at)
            }
            val state = if (rule.enabled) "SCHEDULED" else "CANCELLED"
            val record = TaskRun(key, source = cmd.target_app, conversation = cmd.conversation,
                kind = "COMMAND", cmdId = cmd.cmd_id, goal = sanitized.reply_text, status = state,
                maxEpisodes = cmd.max_episodes, wakeAtMs = due, scheduleKind = rule.kind.orEmpty(),
                scheduleSpec = serialized, createdAt = existing?.createdAt ?: at, updatedAt = at)
            val row = Event(dedup = "cmd:${cmd.cmd_id}", packageName = cmd.target_app, conversation = cmd.conversation,
                text = serialized, timestamp = at, key = cmd.cmd_id, kind = "COMMAND", state = state,
                batch = key, note = if (rule.enabled) "已登记定时任务" else "已取消定时任务")
            check(db.insert(row) > 0)
            db.saveRun(record)
            if (rule.enabled) pending = record else {
                cancel = existing?.takeIf { it.status == "SCHEDULED" }
                db.updateBatch(key, "CANCELLED", "已取消定时任务", at)
            }
            true
        }
        cancel?.let(effects::disarm)
        pending?.let(effects::arm)
        return accepted
    }

    /** A durable resume owns the original event batch. Never put the incoming reply in that batch. */
    private suspend fun transition(run: TaskRun, at: Long, event: String, reason: String? = null): DispatchWake {
        val changed = run.copy(status = if (reason == null) "RESUMING" else "PARKED",
            updatedAt = at, wakeEvent = event, terminalResult = reason.orEmpty())
        db.saveRun(changed)
        db.updateBatch(run.taskId, "RUNNING", event.take(160), at)
        return if (reason == null) DispatchWake.Resume(changed) else DispatchWake.Parked(changed)
    }

    data class ReplyMatch(val wake: DispatchWake, val consumed: List<Signal>)
    suspend fun reply(rows: List<Signal>, options: Options): ReplyMatch? {
        val last = rows.last()
        if (last.kind != "NOTIFICATION" || !options.accepts(last.packageName)) return null
        val at = now()
        var old: TaskRun? = null
        val result = store.withTransaction {
            val match = db.waitingReply(last.packageName, last.conversation, at, last.timestamp)
                ?: return@withTransaction null
            val memory = db.memory(last.memoryKey)
            val messages = rows.filter {
                it.timestamp >= match.updatedAt && it.packageName == match.wakePkg &&
                    it.conversation == match.wakeConversation && it.key == last.key &&
                    !Guard.sensitive(it.text) && !(memory != null && it.text == memory.lastReply && at - memory.savedAt < 600_000)
            }
            val ids = messages.map { it.id }
            if (messages.isEmpty() || db.queuedCount(ids) != ids.size) return@withTransaction null
            val text = Guard.scrub(messages.joinToString("\n") { it.text }, options).takeLast(2400)
            db.update(ids, "DONE", "wake_${match.taskId}", "已唤醒原任务 ${match.taskId}", at)
            old = match
            ReplyMatch(transition(match, at, "收到 ${match.wakePkg} 中「${match.wakeConversation}」的新回复。\n$text"), messages)
        }
        old?.let(effects::disarm)
        return result
    }

    suspend fun human(id: String, due: Long, resume: Boolean): DispatchWake? {
        val at = now()
        var previous: TaskRun? = null
        val result = store.withTransaction {
            val run = db.runById(id) ?: return@withTransaction null
            if (run.status != "WAITING_USER" || run.wakeAtMs != due) return@withTransaction null
            previous = run
            when {
                at >= due -> transition(run, at, "等待机主验证已超时", "USER_TIMEOUT")
                !resume -> transition(run, at, "机主已取消，转为电脑工单", "USER_CANCELLED")
                else -> transition(run, at, USER_VERIFIED)
            }
        }
        previous?.let(effects::disarm)
        return result
    }

    suspend fun due(id: String, due: Long): DispatchWake? {
        val at = now()
        if (due <= 0 || at < due) return null
        var next: TaskRun? = null
        var dismissed: TaskRun? = null
        val result = store.withTransaction {
            val run = db.runById(id) ?: return@withTransaction null
            if (run.wakeAtMs != due) return@withTransaction null
            when (run.status) {
                "WAITING_USER" -> {
                    dismissed = run
                    transition(run, at, "等待机主验证已超时", "USER_TIMEOUT")
                }
                "WAITING_REPLY" -> transition(run, at, "等待超时未收到回复，请按续跑指令收口。")
                "SCHEDULED" -> {
                    val cmd = wire.decodeFromString<Command>(run.scheduleSpec)
                    cmd.validate()
                    val rule = requireNotNull(cmd.schedule)
                    val event = Event(dedup = "tick:$id:$due", packageName = cmd.target_app,
                        conversation = cmd.conversation, text = run.scheduleSpec, timestamp = at,
                        key = cmd.cmd_id, kind = "COMMAND")
                    val eventId = db.insert(event)
                    if (eventId < 0) return@withTransaction null
                    if (rule.kind == "DAILY") {
                        val following = nextDaily(requireNotNull(rule.daily_hhmm), at, at)
                        next = run.copy(wakeAtMs = following, updatedAt = at)
                        db.saveRun(requireNotNull(next))
                    } else {
                        db.markRun(id, "DONE", at)
                        db.updateBatch(id, "DONE", "单次定时任务已入队", at)
                    }
                    DispatchWake.Occurrence(event.copy(id = eventId))
                }
                else -> null
            }
        }
        dismissed?.let(effects::dismiss)
        next?.let(effects::arm)
        return result
    }

    /** Reconcile once on service start. Never create a periodic scan. */
    suspend fun recover() {
        for (status in listOf("SCHEDULED", "WAITING_USER", "WAITING_REPLY")) {
            for (run in db.runsWithStatus(status)) {
                if (run.wakeAtMs <= now()) due(run.taskId, run.wakeAtMs) else effects.arm(run)
            }
        }
    }
}

internal object WakeRouter {
    suspend fun fire(context: Context, taskId: String, due: Long) {
        val runtime = StewardService.runtime
        if (runtime != null) runtime.onDue(taskId, due)
        else {
            // Respect an explicit Stop. Keep the occurrence or resume durable for the next service start.
            val events = TaskEvents(StewardDb.get(context), AndroidWake(context))
            val event = events.due(taskId, due)
            if (event != null) StewardService.runtime?.acceptWake(event)
        }
    }
}
