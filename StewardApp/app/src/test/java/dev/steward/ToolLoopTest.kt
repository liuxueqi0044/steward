package dev.steward

import dev.steward.core.NonBlockingLaneScheduler
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ToolLoopTest {
    private val pkg = "com.example.chat"
    private val enabled = Options(packages = setOf(pkg), apiKey = "dummy", auto = true, ui = true)
    private val readArgs = """{"package_name":"com.example.chat"}"""

    private fun scenario(block: suspend (MockWebServer, DecisionEngine) -> Unit) {
        val s = MockWebServer()
        s.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val engine = DecisionEngine(client().newBuilder().proxy(Proxy.NO_PROXY).build(), enabled,
                "http://127.0.0.1:${s.port}/chat/completions")
            runBlocking { block(s, engine) }
        } finally { s.shutdown() }
    }

    private fun MockWebServer.answer(id: Int, name: String, args: String = "{}") {
        val response = buildJsonObject {
            putJsonArray("choices") {
                addJsonObject {
                    putJsonObject("message") {
                        put("role", "assistant")
                        put("content", JsonNull)
                    put("reasoning_content", "round-marker-$id")
                        putJsonArray("tool_calls") {
                            addJsonObject {
                                put("id", "call_$id")
                                put("type", "function")
                                putJsonObject("function") { put("name", name); put("arguments", args) }
                            }
                        }
                    }
                }
            }
        }
        enqueue(MockResponse().setBody(response.toString()))
    }
    private suspend fun DecisionEngine.execute(trace: TaskTrace, actions: TaskTools): Decision =
        decide(listOf("在吗", "请核对状态"), "你好", pkg, "测试", 6, actions, trace)

    private suspend fun parked(code: String, block: suspend () -> Unit) {
        try { block(); fail("Expected $code") }
        catch (e: Park) { assertEquals(code, e.reason) }
    }

    @Test fun flashCarriesEveryToolCallIdAndLatestTreeUntilReply() = scenario { server, model ->
        val steps = listOf(
            "launch_app" to readArgs, "read_ui" to readArgs,
            "click_node" to """{"id":4}""", "type_text" to """{"id":3,"text":"测试中文"}""",
            "tap" to """{"x":12,"y":23}""",
            "swipe" to """{"x":10,"y":80,"to_x":10,"to_y":30}""", "press_back" to "{}",
            "reply_notification" to """{"text":"核对完成"}""",
            "finish" to """{"summary":"已提交回复"}"""
        )
        steps.forEachIndexed { index, (name, args) -> server.answer(index, name, args) }
        val seen = mutableListOf<String>()
        val trace = TaskTrace()
        val result = model.execute(trace) { name, args ->
            seen += name
            if (name == "type_text") assertEquals("测试中文", args.str("text"))
            Observation("[Page] test${seen.size}\n[#4] btn 详情", "state-${seen.size}")
        }
        assertEquals(Decision("finish", "已提交回复"), result)
        assertEquals(steps.dropLast(1).map { it.first }, seen)
        assertEquals(9, trace.steps.size)
        assertEquals(8, trace.observations.size)
        assertEquals(trace.screen, trace.observations[6])
        assertFalse(trace.steps.toString().contains("测试中文"))
        repeat(steps.size) { i ->
            val req = server.takeRequest(1, TimeUnit.SECONDS)!!
            val body = wire.parseToJsonElement(req.body.readUtf8()).jsonObject
            assertEquals("deepseek-flash", body.str("model"))
            assertEquals("enabled", body.getValue("thinking").jsonObject.str("type"))
            assertEquals("max", body.str("reasoning_effort"))
            assertEquals(16384, body.number("max_tokens"))
            val turns = body.getValue("messages").jsonArray
            assertEquals(2 + 2 * i, turns.size)
            if (i > 0) {
                val previous = turns[turns.lastIndex - 1].jsonObject
                assertEquals("assistant", previous.str("role"))
                assertEquals("round-marker-${i - 1}", previous.str("reasoning_content"))
                val tool = turns.last().jsonObject
                assertEquals("tool", tool.str("role"))
                assertEquals("call_${i-1}", tool.str("tool_call_id"))
                assertTrue(tool.str("content").contains("[Page] test$i"))
            }
        }
    }

    @Test fun threeUnchangedStatesAfterTheInitialReadParkWithoutAReply() = scenario { server, model ->
        repeat(4) { server.answer(it, "read_ui", readArgs) }
        parked("PARKED_STALL") { model.execute(TaskTrace()) { _, _ -> Observation("unchanged", "one") } }
        assertEquals(4, server.requestCount)
    }

    @Test fun hardLimitStopsAtSixteenWhenPagesKeepChanging() = scenario { server, model ->
        repeat(16) { server.answer(it, "read_ui", readArgs) }
        var n = 0
        parked("STEP_LIMIT") { model.execute(TaskTrace()) { _, _ -> Observation("state", (++n).toString()) } }
        assertEquals(16, n)
        assertEquals(16, server.requestCount)
    }

    @Test fun duplicateCallIdInvalidToolAndBadArgumentsDoNotDispatchAgain() = scenario { server, model ->
        server.answer(1, "read_ui", readArgs)
        server.answer(1, "tap", """{"x":10,"y":10}""")
        server.answer(2, "click_node", """{"id":-1}""")
        server.answer(3, "run_agent", """{"command":"example"}""")
        server.answer(4, "click_node", """{"id":"2"}""")
        server.answer(5, "type_text", """{"id":2,"text":"验证码 123456"}""")
        var actions = 0
        repeat(5) { i ->
            parked(if (i == 4) "PARKED_VERIFY" else "INVALID_TOOL") {
                model.execute(TaskTrace()) { _, _ -> actions++; Observation("ok", "p") }
            }
        }
        assertEquals(1, actions)
    }

    @Test fun deniedAppScreenAndUnsafeLinkStopBeforeReachingAccessibility() = runBlocking {
        val tools = ScreenTools(enabled, NonBlockingLaneScheduler(this)) { 7 }
        parked("NOT_AUTHORIZED") { tools.perform("read_ui", buildJsonObject { put("package_name", "com.other.app") }) }
        parked("DISPLAY_CHANGED") { tools.perform("read_ui", buildJsonObject { put("package_name", pkg); put("display_id", 0) }) }
        parked("INVALID_TOOL") {
            tools.perform("launch_app", buildJsonObject { put("package_name", pkg); put("uri", "intent://x") })
        }
        parked("READ_REQUIRED") { tools.perform("press_back", buildJsonObject {}) }
    }

    @Test fun releasingScreenMidDecisionCannotMoveTheActionToThePrimaryDisplay() = runBlocking {
        var display = 11
        val tools = ScreenTools(enabled, NonBlockingLaneScheduler(this)) { display }
        display = 0
        parked("DISPLAY_CHANGED") {
            tools.perform("launch_app", buildJsonObject { put("package_name", pkg) })
        }
    }

    @Test fun explicitHandoffKeepsTheReasonAndSummary() = scenario { server, model ->
        server.answer(1, "save_to_pc_inbox", """{"reason":"缺少原件","summary":"核对报价单"}""")
        try {
            model.execute(TaskTrace()) { _, _ -> error("no UI call expected") }
            fail("must park")
        } catch (e: Park) {
            assertEquals("NEEDS_PC", e.reason)
            assertEquals("缺少原件 · 核对报价单", e.hint)
        }
    }

    @Test fun slowModelIsCancelledAndNeverHoldsTheDisplayOrOtherLanes() = scenario { server, model ->
        coroutineScope {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val scheduler = NonBlockingLaneScheduler(this)
            val timedOut = CompletableDeferred<Boolean>()
            val first = scheduler.submit("alice") {
                val outcome = withTimeoutOrNull(900) { model.execute(TaskTrace()) { _, _ -> error("no call") } }
                timedOut.complete(outcome == null)
            }
            withContext(Dispatchers.IO) { checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
            val done = CompletableDeferred<Boolean>()
            scheduler.submit("bob") { scheduler.withDisplay(6) { done.complete(true) } }
            assertTrue(withTimeout(600) { done.await() })
            assertTrue(withTimeout(1800) { timedOut.await() })
            first.join()
        }
    }

    @Test fun nonUiModeDoesNotOfferUiTools() = scenario { server, _ ->
        server.answer(1, "read_ui", readArgs)
        val engine = DecisionEngine(client(), enabled.copy(ui = false), "http://127.0.0.1:${server.port}/chat/completions")
        parked("INVALID_TOOL") { engine.execute(TaskTrace()) { _, _ -> error("should not dispatch") } }
        val request = server.takeRequest().body.readUtf8()
        assertFalse(request.contains("click_node"))
        assertFalse(request.contains("read_ui"))
        assertTrue(request.contains("reply_notification"))
    }
}
