package dev.steward

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class FlashTransportTest {
    private val pkg = "com.example.im"
    private val options = Options(packages = setOf(pkg), auto = true, ui = true, apiKey = "test-key")

    private fun scenario(effort: String = "max", block: (MockWebServer, DecisionEngine) -> Unit) {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val base = client().newBuilder().proxy(Proxy.NO_PROXY).build()
            block(server, DecisionEngine(base, options.copy(reasoningEffort = effort),
                "http://127.0.0.1:${server.port}/chat/completions"))
        } finally { server.shutdown() }
    }

    private fun call(id: String, name: String, body: String) = buildJsonObject {
        put("type", "function")
        put("id", id)
        putJsonObject("function") { put("name", name); put("arguments", body) }
    }
    private val done = call("done", "finish", """{"summary":"验证完成"}""")
    private fun MockWebServer.turn(vararg calls: JsonObject, marker: String = "fixture",
                                   reason: String = "tool_calls"): JsonObject {
        val assistant = buildJsonObject {
            put("role", "assistant")
            put("content", if (calls.isEmpty()) JsonPrimitive("fixture-text") else JsonNull)
            put("reasoning_content", marker)
            if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls.toList()))
        }
        val body = buildJsonObject {
            putJsonArray("choices") {
                addJsonObject { put("message", assistant); put("finish_reason", reason) }
            }
        }
        enqueue(MockResponse().setBody(body.toString()))
        return assistant
    }
    private fun MockWebServer.sent() = wire.parseToJsonElement(
        checkNotNull(takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()).jsonObject

    private fun DecisionEngine.decide(trace: TaskTrace = TaskTrace(), tools: TaskTools = TaskTools { _, _ ->
        error("unexpected action")
    }) = runBlocking { decide(listOf("核对"), null, pkg, "测试", 8, tools, trace) }

    @Test fun modelAndPcDeadlinesAreIndependent() {
        val pc = client()
        val api = modelClient(pc)
        assertEquals(120_000, api.callTimeoutMillis)
        assertEquals(120_000, api.readTimeoutMillis)
        assertEquals(120_000, api.writeTimeoutMillis)
        assertEquals(25_000, pc.callTimeoutMillis)
        assertEquals(300_000L, AGENT_TASK_TIMEOUT_MS)
        assertEquals(16, MAX_AGENT_STEPS)
        assertEquals(4L * 1024 * 1024, MODEL_RESPONSE_LIMIT)
        assertEquals(16_384, MODEL_MAX_TOKENS)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun taskDeadlineAcceptsSlowWorkAndCancelsAtFiveMinutes() = runTest {
        assertEquals("ok", withinAgentDeadline { delay(299_999); "ok" })
        val start = testScheduler.currentTime
        var canceled = false
        try {
            withinAgentDeadline { try { delay(300_001) } finally { canceled = true } }
            fail("expected deadline")
        } catch (_: TimeoutCancellationException) {
            assertEquals(300_000L, testScheduler.currentTime - start)
            assertTrue(canceled)
        }
    }

    @Test fun allThreeEffortsReachNotificationAndNavigationCalls() {
        for (effort in listOf("max","high","low")) scenario(effort) { server, engine ->
            server.turn(done)
            server.turn(call("c1", "choose", """{"label":"详情"}"""), call("c2", "choose", """{"label":"列表"}"""))
            assertEquals(Decision("finish", "验证完成"), engine.decide())
            assertEquals("详情", runBlocking { engine.chooseLabel("查看", listOf("详情","列表"), emptyList()) })
            repeat(2) {
                val body = server.sent()
                assertEquals("deepseek-flash", body.str("model"))
                assertEquals("enabled", body.getValue("thinking").jsonObject.str("type"))
                assertEquals(effort, body.str("reasoning_effort"))
                assertEquals(16_384, body.number("max_tokens"))
                assertFalse(body.containsKey("parallel_tool_calls"))
            }
        }
    }

    @Test fun longAssistantMessageAndMultipleToolResultsSurviveRealHttpRoundTrip() = scenario { server, engine ->
        val marker = "fixture-begin\n" + "x".repeat(1_150_000) + "\nfixture-end"
        val row = server.turn(call("a","read_ui","""{"package_name":"$pkg"}"""),
            call("b","click_node","""{"id":7}"""), marker = marker)
        server.turn(done)
        val trace = TaskTrace()
        val log = mutableListOf<String>()
        val result = engine.decide(trace) { name, _ -> log += name; Observation("result $name","detail") }
        assertEquals("finish", result.tool)
        assertEquals(listOf("read_ui","click_node"), log)
        server.sent()
        val messages = server.sent().getValue("messages").jsonArray
        assertEquals(5, messages.size)
        assertEquals(row, messages[2])
        assertEquals(listOf("a","b"), messages.drop(3).map { it.jsonObject.str("tool_call_id") })
        assertTrue(messages.drop(3).all { it.jsonObject.str("role") == "tool" })
        assertFalse(trace.steps.toString().contains("fixture-"))
        assertFalse(trace.observations.toString().contains("fixture-"))
    }

    @Test fun oversizeOrTruncatedTurnIsNeverDispatched() = scenario { server, engine ->
        server.turn(done, marker = "s".repeat(4 * 1024 * 1024))
        assertThrows(IOException::class.java) { engine.decide() }
        server.turn(done, reason = "length")
        val error = assertThrows(Park::class.java) { engine.decide() }
        assertEquals("MODEL_TRUNCATED", error.reason)
        assertEquals(2, server.requestCount)
    }

    @Test fun plainTextTurnIsRetainedWhenRequestingAnExplicitFinish() = scenario { server, engine ->
        val plain = server.turn(marker = "no-call-fixture", reason = "stop")
        server.turn(done)
        assertEquals("finish", engine.decide().tool)
        server.sent()
        val next = server.sent().getValue("messages").jsonArray
        assertEquals(plain, next[2])
        assertEquals("user", next[3].jsonObject.str("role"))
    }
}
