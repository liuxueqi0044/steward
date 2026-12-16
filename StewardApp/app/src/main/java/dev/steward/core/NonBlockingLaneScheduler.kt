package dev.steward.core

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes only the work sharing a conversation or an explicitly acquired display. */
class NonBlockingLaneScheduler(private val scope: CoroutineScope) {
    private val tails = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val displays = ConcurrentHashMap<Int, Mutex>()

    /**
     * Reserve a queue position synchronously, before dispatch, to preserve FIFO order.
     * The block owns durable task state transitions. An uncaught exception cancels
     * just this job, retaining its cause for invokeOnCompletion observers.
     */
    fun submit(laneKey: String, block: suspend () -> Unit): Job {
        val done = CompletableDeferred<Unit>()
        val previous = synchronized(tails) { tails.put(laneKey, done) }
        val task = scope.launch {
            previous?.await()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw CancellationException("Lane task failed").apply { initCause(e) }
            }
        }
        task.invokeOnCompletion {
            fun release() {
                synchronized(tails) {
                    if (tails[laneKey] === done) tails.remove(laneKey)
                }
                done.complete(Unit)
            }
            // If a queued job was cancelled before starting, keep later jobs
            // behind its predecessor until that predecessor actually finishes.
            if (previous != null && !previous.isCompleted) {
                previous.invokeOnCompletion { release() }
            } else release()
        }
        return task
    }

    suspend fun <T> withDisplay(displayId: Int, block: suspend () -> T): T =
        displays.getOrPut(displayId) { Mutex() }.withLock { block() }
}

/** Seed with the initial state. Each action that leaves it unchanged counts as one stall. */
class StallGuard(private val limit: Int = 3) {
    init { require(limit > 0) }

    private var lastState: String? = null
    private var unchanged = 0

    fun observe(state: String): Boolean {
        unchanged = if (state == lastState) unchanged + 1 else 0
        lastState = state
        return unchanged >= limit
    }
}
