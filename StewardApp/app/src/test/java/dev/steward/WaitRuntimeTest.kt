package dev.steward

import dev.steward.core.Command
import dev.steward.ui.UiVerification
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.atomic.AtomicInteger

/** Exercise real Room, runtime lanes and the OpenAI-compatible wire format without a phone or cloud. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaitRuntimeTest {
    private val pkg = "dev.example.im"
    private val opts = Options(setOf(pkg), auto = true, ui = true, apiKey = "mock-key")
    private val app = RuntimeEnvironment.getApplication()
    private val store = StewardDb.get(app)
    private val dao = store.ledger()
    private val model = MockWebServer()
    private val armed = CompletableDeferred<TaskRun>()
    private val reads = AtomicInteger()
    private val actions = object : WakeEffects {
        override fun arm(run: TaskRun) { assertTrue(armed.complete(run)) }
        override fun disarm(run: TaskRun) { check(armed.isCompleted) }
    }

    private fun respond(name: String, fields: String) {
        val msg = buildJsonObject {
            put("role", "assistant")
            putJsonArray("tool_calls") { addJsonObject {
                put("id", "call_$name"); put("type", "function")
                putJsonObject("function") { put("name", name); put("arguments", fields) }
            } }
        }
        model.enqueue(MockResponse().setBody("""{"choices":[{"message":$msg}]}"""))
    }

    private fun user(): JsonObject {
        val request = checkNotNull(model.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
        val event = wire.parseToJsonElement(request).jsonObject["messages"]!!.jsonArray[1].jsonObject
        return wire.parseToJsonElement(event.str("content")).jsonObject
    }

    private fun scenario(human: Boolean, test: suspend StewardRuntime.(TaskRun) -> Unit) {
        model.start(InetAddress.getByName("127.0.0.1"), 0)
        val runtime = StewardRuntime(app, opts, "http://127.0.0.1:${model.port}/chat/completions", {
            TaskTools { name, args ->
                check(name == "read_ui" && args.str("package_name") == pkg)
                if (reads.incrementAndGet() == 1) throw UiVerification("验证页面私密内容")
                Observation("[Page] 已核验首页", "safe")
            }
        }, actions)
        try {
            if (human) respond("read_ui", """{"package_name":"$pkg"}""")
            else {
                respond("update_scratchpad", """{"plan":"核对报价","notes":"已登记第一项"}""")
                respond("wait_for_reply", """{"package_name":"$pkg","conversation":"小林","timeout_minutes":2,"resume_instruction":"核对库存"}""")
            }
            respond("finish", """{"summary":"本次核对完成"}""")
            runBlocking(Dispatchers.IO) {
                withTimeout(20_000) {
                    runtime.start()
                    assertTrue(runtime.receiveCommand(Command("cmd_wait", pkg, "调研", "AGENT_TASK",
                        "请核对库存", auto_execute = true, allow_wait = true)))
                    val waiting = armed.await()
                    assertEquals(if (human) "WAITING_USER" else "WAITING_REPLY", waiting.status)
                    assertEquals(waiting.status, dao.eventsForBatch(waiting.taskId).single().state)
                    assertFalse(waiting.toString().contains("验证页面私密内容"))
                    assertEquals(if (human) 1 else 2, model.requestCount)
                    runtime.test(waiting)
                }
            }
        } finally {
            runtime.stop()
            model.shutdown()
            store.close()
        }
    }

    private suspend fun finished(run: TaskRun, state: String = "PENDING_SYNC"): Event {
        val event = dao.recent().first { rows -> rows.any { it.batch == run.taskId && it.state == state } }
            .single { it.batch == run.taskId }
        assertEquals(run.taskId, dao.transfers().single().taskId)
        assertEquals(if (state == "PARKED") state else "DONE", dao.runById(run.taskId)?.status)
        return event
    }

    @Test fun replyResumesOnlyOriginalCommandWithNotesAndReceipt() = scenario(false) { waiting ->
        accept(Event(dedup = "reply", packageName = pkg, conversation = "小林", text = "已到货。",
            key = "chat-room", kind = "NOTIFICATION", timestamp = System.currentTimeMillis() + 1))
        finished(waiting)
        assertEquals("DONE", dao.duplicate("reply")?.state)
        assertEquals("wake_${waiting.taskId}", dao.duplicate("reply")?.batch)
        assertEquals(3, model.requestCount)
        user(); user()
        val payload = user()
        assertTrue(payload.str("wakeup_event").contains("已到货。"))
        assertEquals("核对库存", payload.str("resume_instruction"))
        assertEquals("已登记第一项", payload["working_memory"]!!.jsonObject.str("notes"))
        assertEquals(3, dao.runById(waiting.taskId)?.totalSteps)
    }

    @Test fun timeoutRestartsWithExplicitEventOnlyOnce() = scenario(false) { waiting ->
        val due = System.currentTimeMillis() - 1
        dao.saveRun(waiting.copy(wakeAtMs = due))
        onDue(waiting.taskId, due)
        onDue(waiting.taskId, due)
        finished(waiting)
        assertEquals(3, model.requestCount)
        user(); user()
        assertTrue(user().str("wakeup_event").contains("等待超时"))
    }

    @Test fun resumeButtonRequiresFreshObservationBeforeCallingModelExactlyOnce() = scenario(true) { waiting ->
        repeat(2) { onHumanAction(waiting.taskId, waiting.wakeAtMs, true) }
        finished(waiting)
        assertEquals(2, model.requestCount)
        assertEquals(2, reads.get())
        user()
        val payload = user()
        assertEquals(USER_VERIFIED, payload.str("wakeup_event"))
        assertTrue(payload.str("verified_page").contains("已核验首页"))
        assertFalse(dao.runById(waiting.taskId).toString().contains("已核验首页"))
    }

    @Test fun cancelButtonCreatesAnOfflineTicketAndNeverAsksModelToBypassVerification() = scenario(true) { waiting ->
        onHumanAction(waiting.taskId, waiting.wakeAtMs, false)
        val row = finished(waiting, "PARKED")
        assertTrue(row.note, row.note.contains("USER_CANCELLED"))
        assertEquals(1, model.requestCount)
        assertEquals(1, reads.get())
        val ticket = dao.transfers().single().ticket
        assertTrue(ticket.contains("USER_CANCELLED"))
        assertFalse(ticket.contains("验证页面私密内容"))
    }
}
