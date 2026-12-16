package dev.steward

import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A real notification event and handle lookup, with only model responses and screen I/O simulated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationFallbackTest {
    private fun call(id: String, name: String, args: JsonObject) = buildJsonObject {
        put("id", id)
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("arguments", args.toString())
        }
    }

    private fun turn(index: Int, vararg calls: JsonObject) = buildJsonObject {
        put("role", "assistant")
        put("content", JsonNull)
        put("reasoning_content", "mock-private-turn-$index")
        put("tool_calls", JsonArray(calls.toList()))
    }

    @Test fun noHandleFeedsBackIntoLaunchReadAndFinishWithoutInventingASentReply() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        val mock = MockWebServer()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val pkg = "com.example.im"
        val appArgs = buildJsonObject { put("package_name", pkg) }
        val summary = "已打开并核对原会话，通知未发送"
        val answers = listOf(
            turn(1, call("reply", "reply_notification", buildJsonObject { put("text", "收到") }),
                call("obsolete", "click_node", buildJsonObject { put("id", 777) })),
            turn(2, call("launch", "launch_app", appArgs)),
            turn(3, call("read", "read_ui", appArgs)),
            turn(4, call("end", "finish", buildJsonObject { put("summary", summary) }))
        )
        val actions = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val options = Options(packages = setOf(pkg), auto = true, ui = true, apiKey = "mock-notification-key")
        var runtime: StewardRuntime? = null
        try {
            for (answer in answers) mock.enqueue(MockResponse().setBody(buildJsonObject {
                putJsonArray("choices") {
                    addJsonObject { put("message", answer); put("finish_reason", "tool_calls") }
                }
            }.toString()))
            val engine = StewardRuntime(app, options,
                modelEndpoint = "http://127.0.0.1:${mock.port}/chat/completions",
                uiFactory = { TaskTools { name, args ->
                    actions += name to args
                    when (name) {
                        "launch_app" -> Observation("已启动并核对窗口\n[Page] 会话列表", "list", replan = true)
                        "read_ui" -> Observation("当前页面\n[Page] 客户甲\n[#1] title 客户甲", "chat")
                        else -> Observation("意外界面动作", "unexpected", replan = true)
                    }
                } })
            runtime = engine
            val incoming = Event(dedup = "notification-without-handle", packageName = pkg, conversation = "客户甲",
                text = "请核对日程，有快捷回复就回收到。", timestamp = System.currentTimeMillis(),
                key = "chat-1", kind = "NOTIFICATION")
            runBlocking(Dispatchers.IO) {
                engine.start()
                // No Notification.Action is registered. The actual Handles.send must report false.
                engine.accept(incoming)
                val rows = withTimeout(20_000L) {
                    dao.recent().first { list ->
                        list.any { it.dedup == incoming.dedup && it.state in setOf("DONE", "PARKED") }
                    }
                }
                val event = rows.single { it.dedup == incoming.dedup }
                assertEquals(event.note, "DONE", event.state)
                assertTrue(event.note, event.note.contains(summary))
                assertFalse(event.note.contains("mock-private-turn-"))
                assertTrue(rows.none { it.kind == "SENT" })
                assertNull(dao.memory(event.signal().memoryKey))
                assertTrue(dao.transfers().isEmpty())
            }
            assertEquals(listOf("launch_app" to appArgs, "read_ui" to appArgs), actions.toList())
            assertEquals(4, mock.requestCount)
            val feedback = mutableMapOf<String, String>()
            repeat(answers.size) { round ->
                val request = checkNotNull(mock.takeRequest(1, TimeUnit.SECONDS))
                val turns = wire.parseToJsonElement(request.body.readUtf8()).jsonObject
                    .getValue("messages").jsonArray.map { it.jsonObject }
                assertEquals("system", turns.first().str("role"))
                assertEquals("user", turns[1].str("role"))
                var cursor = 2
                for (prior in answers.take(round)) {
                    // Full equality also checks reasoning_content, null content and the original argument strings.
                    assertEquals(prior, turns[cursor++])
                    for (call in prior.getValue("tool_calls").jsonArray) {
                        val id = call.jsonObject.str("id")
                        val tool = turns[cursor++]
                        assertEquals("tool", tool.str("role"))
                        assertEquals(id, tool.str("tool_call_id"))
                        val value = tool.str("content")
                        assertTrue(value.isNotBlank())
                        assertEquals(feedback.getOrPut(id) { value }, value)
                    }
                }
                assertEquals("Every tool ID needs exactly one result", cursor, turns.size)
            }
            val noReply = feedback.getValue("reply")
            for (required in listOf("RemoteInput", "未发送", "launch_app", "read_ui")) {
                assertTrue(noReply, noReply.contains(required))
            }
            assertTrue(feedback.getValue("obsolete").contains("未执行"))
            assertTrue(feedback.getValue("launch").contains("会话列表"))
            assertTrue(feedback.getValue("read").contains("[#1] title 客户甲"))
        } finally {
            try { runtime?.stop() } finally {
                try { mock.shutdown() } finally { db.close() }
            }
        }
    }
}
