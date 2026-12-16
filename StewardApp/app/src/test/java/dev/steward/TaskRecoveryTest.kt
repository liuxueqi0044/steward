package dev.steward

import dev.steward.core.Command
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskRecoveryTest {
    @org.junit.After fun closeRoom() = StewardDb.get(RuntimeEnvironment.getApplication()).close()
    private val pkg = "dev.example.catalog"
    private val opts = Options(setOf(pkg), auto = true, ui = true, apiKey = "mock-key")
    private fun finish() = MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"done","type":"function","function":{"name":"finish","arguments":"{\"summary\":\"已核实\"}"}}]}}]}""")
    private suspend fun saved(dao: Ledger, key: String, uncertain: Boolean = false, elapsed: Long = 0L) {
        val command = Command(key, pkg, key, "AGENT_TASK", "汇总公开资料", auto_execute = true)
        dao.insert(Event(dedup = "cmd:$key", packageName = pkg, conversation = key, text = wire.encodeToString(command),
            timestamp = System.currentTimeMillis(), key = key, kind = "COMMAND", state = "RUNNING", batch = "t_$key"))
        dao.saveRun(TaskRun("t_$key", source = pkg, conversation = key, cmdId = key, kind = "COMMAND",
            goal = command.reply_text, episode = 2, maxEpisodes = 3, totalSteps = 18, episodeSteps = 2,
            planJson = "核对第二篇", scratchpad = "笔记甲", episodeSummary = "已读完第一篇",
            pendingAction = uncertain, activeMs = elapsed))
    }

    @Test fun onlySafeCheckpointsResumeAndTheOriginalBudgetIsNotRenewed() {
        val app = RuntimeEnvironment.getApplication()
        val dao = StewardDb.get(app).ledger()
        val model = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0); enqueue(finish()) }
        val runtime = StewardRuntime(app, opts, "http://127.0.0.1:${model.port}/chat/completions")
        try {
            runBlocking(Dispatchers.IO) {
                saved(dao, "safe")
                saved(dao, "unsafe", uncertain = true)
                saved(dao, "spent", elapsed = 600_000L)
                runtime.start()
                val rows = withTimeout(15_000) {
                    dao.recent().first { list -> list.size == 3 && list.none { it.state == "RUNNING" } }
                }.associateBy { it.key }
                assertEquals("PENDING_SYNC", rows.getValue("safe").state)
                assertTrue(rows.getValue("unsafe").note.contains("INTERRUPTED"))
                assertTrue(rows.getValue("spent").note.contains("TIMEOUT"))
                assertEquals(1, model.requestCount)
                val req = checkNotNull(model.takeRequest(1,TimeUnit.SECONDS)).body.readUtf8()
                val user = wire.parseToJsonElement(req).jsonObject.getValue("messages").jsonArray[1].jsonObject
                val event = wire.parseToJsonElement(user.str("content")).jsonObject
                assertEquals(2, event.number("episode"))
                assertEquals(18, event.number("total_steps"))
                assertEquals("笔记甲", event.getValue("working_memory").jsonObject.str("notes"))
                assertEquals("已读完第一篇", event.str("episode_summary"))
                val resumed = checkNotNull(dao.runById("t_safe"))
                assertEquals(19, resumed.totalSteps)
                assertEquals("DONE", resumed.status)
                assertEquals("PARKED", dao.runById("t_unsafe")?.status)
            }
        } finally {
            runtime.stop()
            model.shutdown()
        }
    }

    @Test fun spentDailyBudgetParksAndQueuesATicketWithoutMakingARequest() {
        val app = RuntimeEnvironment.getApplication()
        val dao = StewardDb.get(app).ledger()
        val model = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val limited = opts.copy(dailyCallLimit = 1)
        DailyBudget(app, limited).beforeCall()
        val runtime = StewardRuntime(app, limited, "http://127.0.0.1:${model.port}/chat/completions")
        try {
            runBlocking(Dispatchers.IO) {
                saved(dao, "spent_today")
                runtime.start()
                val row = withTimeout(10_000) { dao.recent().first { it.singleOrNull()?.state == "PARKED" }.single() }
                assertTrue(row.note, row.note.contains("DAILY_BUDGET"))
                assertTrue(dao.transfers().single().ticket.contains("DAILY_BUDGET"))
                assertEquals(0, model.requestCount)
            }
        } finally {
            runtime.stop()
            model.shutdown()
        }
    }

    @Test fun recoveryWaitsForAsyncAutoStartDisplayBeforeResumingWorkscreenOnlyTask() {
        val app = RuntimeEnvironment.getApplication()
        val dao = StewardDb.get(app).ledger()
        val model = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0); enqueue(finish()) }
        var currentDisplay = 0
        val ready = CompletableDeferred<Unit>()
        val runtime = StewardRuntime(
            app, opts.copy(workscreenOnly = true, autoStartWorkDisplay = true),
            "http://127.0.0.1:${model.port}/chat/completions",
            awaitDisplay = { ready.await() },
            activeDisplay = { currentDisplay }
        )
        try {
            runBlocking(Dispatchers.IO) {
                saved(dao, "wait_display")
                runtime.start()
                delay(150)
                assertEquals("RUNNING", dao.duplicate("cmd:wait_display")?.state)
                assertEquals(0, model.requestCount)
                currentDisplay = 18
                ready.complete(Unit)
                val row = withTimeout(10_000) {
                    dao.recent().first { it.singleOrNull()?.state == "PENDING_SYNC" }.single()
                }
                assertEquals("PENDING_SYNC", row.state)
                assertEquals(1, model.requestCount)
            }
        } finally {
            runtime.stop()
            model.shutdown()
        }
    }
}
