package dev.steward.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The database assigns id before the event reaches the coalescer. */
data class Signal(
    val id: Long,
    val packageName: String,
    val conversation: String,
    val text: String,
    val timestamp: Long,
    val key: String,
    val kind: String,
) {
    val laneKey: String get() = "$packageName|$conversation"
    val memoryKey: String get() = if (kind == "NOTIFICATION") "$laneKey\u0000$key" else laneKey
}

/**
 * One cancellable timer per active conversation. The caller owns persistence and
 * the scope. Timers use local arrival time, never a sender-supplied timestamp.
 */
class InterruptCoalescer(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val onFlush: suspend (List<Signal>) -> Unit,
) {
    private class Bucket(val startedAt: Long) {
        val signals = linkedMapOf<Long, Signal>()
        var deadline = Long.MAX_VALUE
        var timer: Job? = null
    }

    private val lock = Mutex()
    private val buckets = mutableMapOf<String, Bucket>()

    suspend fun offer(signal: Signal) {
        val key = signal.memoryKey
        val expired = lock.withLock {
            val time = now()
            val previous = buckets[key]
            if (previous?.signals?.containsKey(signal.id) == true) return
            previous?.timer?.cancel()
            // A delayed dispatcher may not have delivered the previous timer yet.
            val due = previous?.takeIf { it.deadline <= time }
            val bucket = if (previous == null || due != null) {
                Bucket(time).also { buckets[key] = it }
            } else previous
            bucket.signals[signal.id] = signal
            val text = signal.text.trimEnd()
            val complete = text.codePointCount(0, text.length) > 40 ||
                text.lastOrNull() in listOf('。', '？', '.', '?')
            val window = if (complete) 2_000L else 3_500L
            bucket.deadline = minOf(time + window, bucket.startedAt + 10_000L)
            val wait = (bucket.deadline - time).coerceIn(0L, window)
            // Start the delay immediately so a busy dispatcher cannot extend the window.
            bucket.timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                delay(wait)
                val batch = lock.withLock {
                    if (buckets[key] !== bucket || bucket.timer !== coroutineContext[Job]) {
                        return@launch
                    }
                    buckets.remove(key)
                    bucket.signals.values.toList()
                }
                onFlush(batch)
            }
            due?.signals?.values?.toList()
        }
        if (expired != null) onFlush(expired)
    }

    /** Explicit drain, e.g. before stopping ingestion. Scope cancellation alone preserves pending rows. */
    suspend fun flushAll() {
        val batches = lock.withLock {
            val pending = buckets.values.map {
                it.timer?.cancel()
                it.signals.values.toList()
            }
            buckets.clear()
            pending
        }
        batches.forEach { onFlush(it) }
    }
}
