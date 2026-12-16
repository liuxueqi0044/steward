package dev.steward

import androidx.room.Room
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LedgerTest {
    private lateinit var database: StewardDb
    private lateinit var ledger: Ledger

    @Before fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), StewardDb::class.java).build()
        ledger = database.ledger()
    }

    @After fun closeDatabase() {
        database.close()
    }

    private fun notification(index: Int) = Event(
        dedup = "notification-$index", packageName = "com.example.im", conversation = "客户A",
        text = "消息 $index", timestamp = 1_800_000_000_000L + index,
        key = "shared-notification-key", kind = "NOTIFICATION",
    )

    @Test fun duplicateNotificationDoesNotOverwriteTheOriginalOrDropLaterFragments() = runBlocking(Dispatchers.IO) {
        val first = notification(1)
        val id = ledger.insert(first)
        assertTrue(id > 0)
        assertEquals(-1L, ledger.insert(first.copy(text = "重复投递")))
        val next = ledger.insert(notification(2))
        assertTrue(next > id)
        assertEquals(first.copy(id = id), ledger.duplicate(first.dedup))
        assertEquals(listOf(id, next), ledger.pending().map { it.id })
    }

    @Test fun concurrentClaimantsCannotSplitOrDoubleRunABatch() = runBlocking(Dispatchers.IO) {
        val ids = (1..4).map { ledger.insert(notification(it)) }
        val start = CompletableDeferred<Unit>()
        val claimants = (1..8).map { index ->
            async {
                start.await()
                val batch = "batch_$index"
                if (ledger.claim(ids, batch, "认领 $index")) batch else null
            }
        }
        start.complete(Unit)
        val winner = claimants.awaitAll().filterNotNull().single()
        assertTrue(ledger.pending().isEmpty())
        val running = ledger.interrupted()
        assertEquals(ids, running.map { it.id })
        assertEquals(setOf(winner), running.map { it.batch }.toSet())
        assertEquals(setOf("认领 ${winner.substringAfter('_')}"), running.map { it.note }.toSet())
    }

    @Test fun partialClaimFailureLeavesEveryUnclaimedRowQueued() = runBlocking(Dispatchers.IO) {
        val ids = (1..3).map { ledger.insert(notification(it)) }
        assertTrue(ledger.claim(listOf(ids[1]), "original", "处理中"))
        assertFalse(ledger.claim(ids, "overlap", "不得部分更新"))
        assertFalse(ledger.claim(listOf(ids[0], Long.MAX_VALUE), "missing", "缺失行"))
        assertEquals(listOf(ids[0], ids[2]), ledger.pending().map { it.id })
        val existing = ledger.interrupted().single()
        assertEquals(ids[1], existing.id)
        assertEquals("original", existing.batch)
    }

    @Test fun recoverySeparatesQueuedAndInterruptedTasksAndSkipsFinalStates() = runBlocking(Dispatchers.IO) {
        val ids = (1..6).map { ledger.insert(notification(it)) }
        val interrupted = ids.take(2)
        assertTrue(ledger.claim(interrupted, "in_flight", "发送中"))
        for ((index, state) in listOf("DONE", "FAILED", "PARKED").withIndex()) {
            val group = listOf(ids[index + 2])
            val batch = "finished_$index"
            assertTrue(ledger.claim(group, batch, "处理中"))
            ledger.finish(group, state, batch, "结束", null)
            assertFalse(ledger.claim(group, "replay", "不得重发"))
        }
        val recovered = ledger.interrupted().groupBy { it.batch }
        assertEquals(setOf("in_flight"), recovered.keys)
        assertEquals(interrupted, recovered.getValue("in_flight").map { it.id })
        assertEquals(listOf(ids.last()), ledger.pending().map { it.id })
        ledger.finish(interrupted, "PARKED", "in_flight", "执行结果未知", null)
        assertTrue(ledger.interrupted().isEmpty())
        assertEquals(listOf(ids.last()), ledger.pending().map { it.id })
    }

    @Test fun failedTransferInsertRollsBackTheEntireFinishTransaction() = runBlocking(Dispatchers.IO) {
        val ids = (1..2).map { ledger.insert(notification(it)) }
        assertTrue(ledger.claim(ids, "task", "执行中"))
        // Force the second write in finish() to fail after the event update.
        val sqlite = database.openHelper.writableDatabase
        sqlite.execSQL("""
            CREATE TRIGGER reject_transfer BEFORE INSERT ON transfers
            BEGIN SELECT RAISE(ABORT, 'forced_queue_failure'); END
        """.trimIndent())
        val error = try {
            runCatching { ledger.finish(ids, "PARKED", "task", "转交电脑", Transfer("task", "{}")) }
                .exceptionOrNull()
        } finally {
            sqlite.execSQL("DROP TRIGGER reject_transfer")
        }
        assertNotNull(error)
        assertTrue(error.toString(), error.toString().contains("forced_queue_failure"))
        assertEquals(ids, ledger.interrupted().map { it.id })
        assertTrue(ledger.interrupted().all { it.note == "执行中" })
        assertTrue(ledger.transfers().isEmpty())
    }

    @Test fun transferRetriesAndAckAreIndependentOfFinishedEventState() = runBlocking(Dispatchers.IO) {
        val id = ledger.insert(notification(1))
        assertTrue(ledger.claim(listOf(id), "invoice", "处理中"))
        val work = Transfer("invoice", """{"task_id":"invoice"}""", "local.pdf", "发票.pdf", true)
        ledger.finish(listOf(id), "DONE", work.taskId, "已入队", work)
        assertEquals(work, ledger.transfers().single())
        ledger.failed(work.taskId, "断网")
        ledger.queue(work.copy(ticket = "duplicate"))
        ledger.failed(work.taskId, "电脑离线")
        assertEquals(work.copy(attempts = 2, error = "电脑离线"), ledger.transfers().single())
        val other = Transfer("other", "{}")
        ledger.queue(other)
        ledger.ack(work.taskId)
        ledger.ack(work.taskId)
        assertEquals(listOf(other), ledger.transfers())
        assertEquals("DONE", ledger.duplicate("notification-1")?.state)
    }

    @Test fun topologyStoresSampleWeightedMeanAndFiltersByPackage() = runBlocking(Dispatchers.IO) {
        val base = Transition("home", "会话", """{"action":"click"}""", "chat", 1, 5.0, "com.example.im")
        for (ms in listOf(5.0, 20.0, 35.0, 60.0)) ledger.learn(base.copy(avg_ms = ms))
        ledger.learn(base.copy(from_state = "other-home", to_state = "other-chat", pkg = "com.other.im"))
        val result = ledger.edges(base.pkg).single()
        assertEquals(4, result.success_count)
        assertEquals(30.0, result.avg_ms, 0.000001)
        assertEquals(result, ledger.edge("home", "会话", "chat"))
        assertNull(ledger.edge("chat", "会话", "home"))
        assertEquals("会话", result.edge().intentLabel)
    }

    @Test fun memoryIsPerConversationAndSkillRefreshReplacesExistingVersion() = runBlocking(Dispatchers.IO) {
        val first = Memory("com.example.im|客户A", "原回复", 10L)
        val other = Memory("com.example.im|客户B", "保留回复", 20L)
        ledger.remember(first)
        ledger.remember(other)
        ledger.remember(first.copy(lastReply = "新回复", savedAt = 30L))
        assertEquals("新回复", ledger.memory(first.lane)?.lastReply)
        assertEquals(other, ledger.memory(other.lane))
        val original = SkillRow("invoice", "old", 10L)
        val updated = original.copy(body = "new", changed = 30L)
        val greeting = SkillRow("greeting", "hello", 20L)
        ledger.store(original)
        ledger.store(greeting)
        ledger.store(updated)
        assertEquals(listOf(updated, greeting), ledger.skills())
    }
}
