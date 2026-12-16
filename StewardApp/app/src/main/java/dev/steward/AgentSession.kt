package dev.steward

import dev.steward.core.Signal
import dev.steward.ui.UiUnavailable
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/** Only safe structured fields survive restarts. No transcripts, reasoning or image bytes. */
class AgentSession(
    initial: TaskRun,
    private val ledger: Ledger? = null,
    val allowWait: Boolean = false
) {
    var run = initial
        private set
    private val priorMs = initial.activeMs
    private val started = System.nanoTime()

    var currentPackage: String = initial.source
    var verifiedPage: String = ""
    var recentConversation = JsonArray(emptyList())
    var recentActions = JsonArray(emptyList())
    var facts = JsonArray(emptyList())
    internal var actions: ActionLedger? = null
        private set
    private var memory: FactMemory? = null
    private var terms = ""

    internal suspend fun prepare(options: Options, first: Signal, query: String) {
        val dao = ledger ?: return
        if (first.kind == "NOTIFICATION") {
            recentConversation = shortHistory(dao, first, options)
        }
        terms = query
        memory = FactMemory(dao, options, first.packageName, first.conversation)
        facts = memory!!.recall(terms)
        actions = ActionLedger(dao, options, run.taskId, first.packageName, first.conversation)
        refreshActions()
    }

    internal suspend fun remember(args: JsonObject): Observation {
        val store = memory ?: return Observation("当前任务无可用记忆库", "fact-rejected", true)
        val result = store.remember(args)
        if (result.state == "remembered") facts = store.recall(terms)
        return result
    }

    internal suspend fun recordSubmission(args: JsonObject): Observation {
        val book = actions ?: return Observation("当前任务无可用账本", "ledger-unavailable", true)
        return try {
            book.recordSubmission(args.str("action"), args.str("target"), args.str("content"))
            refreshActions()
            Observation("已补登记，自报记录不代表外部应用已确认。", "recorded")
        } catch (e: UiUnavailable) {
            Observation(e.message ?: "未登记", "ledger-rejected", true)
        } catch (_: IllegalArgumentException) {
            Observation("登记内容不符合要求，未保存。", "ledger-rejected", true)
        }
    }

    internal suspend fun refreshActions() {
        actions?.let { recentActions = it.recent() }
    }

    suspend fun checkpoint(next: TaskRun) {
        require(next.taskId == run.taskId)
        val saved = next.copy(
            activeMs = priorMs + (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L,
            updatedAt = System.currentTimeMillis()
        )
        if (saved.status in setOf("WAITING_REPLY", "WAITING_USER")) ledger?.saveWait(saved)
        else ledger?.saveRun(saved)
        run = saved
    }
}

/**
 * A task owns the display from its first UI operation until completion or suspension.
 * The short-lived per-gesture locks remain inside this lease. No lock for model-only work.
 */
internal class UiLeases(private val active: () -> Int = { StewardService.activeDisplayId() }) {
    private val byDisplay = ConcurrentHashMap<Int, Mutex>()

    internal inner class Lease(private val display: Int) {
        private var held: Mutex? = null

        suspend fun acquire() {
            if (held == null) {
                val lock = byDisplay.computeIfAbsent(display) { Mutex() }
                lock.lock()
                held = lock
            }
            if (active() != display) throw Park("DISPLAY_CHANGED", "等待期间工作屏已切换，请核对目标屏幕")
        }

        fun screen(tools: TaskTools): TaskTools = TaskTools { name, args ->
            acquire()
            tools.perform(name, args)
        }

        fun release() {
            held?.unlock()
            held = null
        }
    }

    suspend fun <T> task(display: Int, block: suspend Lease.() -> T): T {
        val lease = Lease(display)
        return try { lease.block() } finally { lease.release() }
    }

    suspend fun <T> exclusive(display: Int, block: suspend () -> T) = task(display) {
        acquire()
        block()
    }
}


/** Bound both the text and the serialized history. Prefer recent context, deliver oldest first. */
internal suspend fun shortHistory(db: Ledger, first: Signal, options: Options): JsonArray {
    val kept = mutableListOf<JsonObject>()
    var remaining = 2400 - 2
    val history = db.conversation(first.packageName, first.conversation, first.key, first.id)
    for (event in history.take(10)) {
        val role = if (event.kind == "SENT") "assistant" else "user"
        var text = Guard.scrub(event.text, options).take(300)
        fun item() = buildJsonObject { put("role", role); put("content", text) }
        var message = item()
        while (text.isNotEmpty() && message.toString().length + 1 > remaining) {
            text = text.take((text.length + remaining - message.toString().length - 1).coerceAtLeast(0))
            message = item()
        }
        if (text.isEmpty()) break
        remaining -= message.toString().length + 1
        kept += message
    }
    return JsonArray(kept.asReversed())
}
