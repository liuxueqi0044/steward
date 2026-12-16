package dev.steward

import dev.steward.ui.UiBlocked
import dev.steward.ui.UiUnconfirmed
import dev.steward.ui.UiVerification
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class WaitLoopTest {
    private val pkg = "dev.example.im"
    private val options = Options(packages = setOf(pkg), ui = true, auto = true, apiKey = "private-api-key")
    private val original = TaskRun(taskId = "task", source = pkg, kind = "COMMAND", maxEpisodes = 2,
        planJson = "核对结果", scratchpad = "已处理第一项", episodeSummary = "已确认之前的步骤")
    private val read = "read_ui" to buildJsonObject { put("package_name", pkg) }
    private val tap = "tap" to buildJsonObject { put("x", 40); put("y", 80) }
    private val see = "see_screen" to buildJsonObject { }
    private val done = "finish" to buildJsonObject { put("summary", "完成") }
    private var sequence = 0

    private fun waitCall(
        target: String = pkg, conversation: String = "客户甲", minutes: Int = 60,
        instruction: String = "收到后核对报价"
    ) = "wait_for_reply" to buildJsonObject {
        put("package_name", target)
        put("conversation", conversation)
        put("timeout_minutes", minutes)
        put("resume_instruction", instruction)
    }

    private fun response(vararg calls: Pair<String, JsonObject>) = buildJsonObject {
        putJsonArray("choices") { addJsonObject { putJsonObject("message") {
            put("role", "assistant")
            putJsonArray("tool_calls") {
                calls.forEach { (name, args) -> addJsonObject {
                    put("type", "function")
                    put("id", "id-${++sequence}")
                    putJsonObject("function") { put("name", name); put("arguments", args.toString()) }
                } }
            }
        } } }
    }.toString()

    private suspend fun AgentSession.script(
        vararg replies: String, transcript: MutableList<JsonObject> = mutableListOf(),
        tools: TaskTools = TaskTools { _, _ -> error("Unexpected UI call") }
    ): Decision {
        val loop = AgentLoop(options, messageTools + screenTools + waitTools, tools, TaskTrace(), this)
        var index = 0
        return loop.run(transcript) { replies[index++] }
    }

    private suspend fun expectPark(reason: String, block: suspend () -> Unit) {
        try { block(); fail("Expected $reason") } catch (e: Park) { assertEquals(reason, e.reason) }
    }

    @Test fun waitClosesEveryCallWithoutUiAndDefersCompactionUntilWakeup() = runBlocking {
        val session = AgentSession(original.copy(episodeSteps = 15, totalSteps = 15, wakeEvent = "旧消息"))
        val transcript = mutableListOf<JsonObject>()
        val before = System.currentTimeMillis()
        val result = session.script(response(waitCall(minutes = 1440, instruction = "核实验证码 822137 及 private-api-key"), tap, done),
            transcript = transcript)
        val run = session.run
        assertEquals(Decision("WAITING_REPLY"), result)
        assertEquals("WAITING_REPLY", run.status)
        assertEquals(16, run.totalSteps)
        assertEquals(1, run.episode)
        assertEquals(pkg, run.wakePkg)
        assertEquals("客户甲", run.wakeConversation)
        assertEquals("", run.wakeEvent)
        assertEquals("核实[验证信息已过滤] 及 [密钥已过滤]", run.wakeInstruction)
        assertTrue(run.wakeAtMs in (before + 86_400_000L)..(System.currentTimeMillis() + 86_400_000L))
        assertEquals(original.planJson, run.planJson)
        assertEquals(original.scratchpad, run.scratchpad)
        assertEquals(original.episodeSummary, run.episodeSummary)
        assertFalse(run.episodeTraceJson.contains("客户甲"))
        assertFalse(run.episodeTraceJson.contains("822137"))
        assertEquals(listOf("id-1", "id-2", "id-3"), transcript.drop(1).map { it.str("tool_call_id") })
        assertTrue(transcript.drop(2).all { it.str("content").contains("未执行") })
        val shortest = AgentSession(original)
        assertEquals("WAITING_REPLY", shortest.script(response(waitCall(minutes = 1))).tool)
        assertTrue(shortest.run.wakeAtMs in (before + 60_000L)..(System.currentTimeMillis() + 60_000L))
    }

    @Test fun invalidOrAmbiguousFiltersNeverEnterWaitAndNoWaitCanConsumeTheLastTaskStep() = runBlocking {
        val invalid = listOf(waitCall(minutes = 0), waitCall(minutes = 1441),
            waitCall(conversation = " 客户"), waitCall(conversation = "客户\n甲"),
            waitCall(conversation = "甲\u202E乙"), waitCall(conversation = "人".repeat(256)),
            waitCall(conversation = "验证码 822137"), waitCall(conversation = "private-api-key"),
            waitCall(instruction = "说".repeat(2001)))
        for (call in invalid) {
            val session = AgentSession(original)
            expectPark("INVALID_TOOL") { session.script(response(call)) }
            assertEquals("RUNNING", session.run.status)
            assertEquals(0L, session.run.wakeAtMs)
        }
        expectPark("NOT_AUTHORIZED") { AgentSession(original).script(response(waitCall(target = "dev.other.app"))) }
        expectPark("NOT_AUTHORIZED") {
            AgentSession(original.copy(kind = "NOTIFICATION"), allowWait = true).script(response(waitCall()))
        }
        val last = original.copy(episode = 2, episodeSteps = 15, totalSteps = 31)
        for (call in listOf(waitCall(), read)) {
            val session = AgentSession(last, allowWait = true)
            expectPark("STEP_LIMIT") { session.script(response(call)) { _, _ -> throw UiVerification("需核实") } }
            assertEquals(0L, session.run.wakeAtMs)
            assertEquals(32, session.run.totalSteps)
        }
    }

    @Test fun trueVerificationCanPauseReadsImagesAndWritesButGenericBlocksNeverDo() = runBlocking {
        for (call in listOf(read, see, tap)) {
            val session = AgentSession(original.copy(wakeConversation = "旧会话", wakeEvent = "旧消息"), allowWait = true)
            val transcript = mutableListOf<JsonObject>()
            val before = System.currentTimeMillis()
            val result = session.script(response(call, done), transcript = transcript) { _, _ ->
                throw UiVerification("禁止保存受保护内容")
            }
            assertEquals(Decision("WAITING_USER"), result)
            assertEquals("WAITING_USER", session.run.status)
            assertEquals(pkg, session.run.wakePkg)
            assertEquals("", session.run.wakeConversation)
            assertEquals("", session.run.wakeEvent)
            assertEquals(1, session.run.totalSteps)
            assertFalse(session.run.pendingAction)
            assertTrue(session.run.wakeAtMs in (before + 1_800_000L)..(System.currentTimeMillis() + 1_800_000L))
            assertFalse(session.run.toString().contains("禁止保存受保护内容"))
            assertFalse(transcript.toString().contains("禁止保存受保护内容"))
            assertTrue(transcript.last().str("content").contains("未执行"))
        }
        expectPark("PARKED_VERIFY") {
            AgentSession(original, allowWait = true).script(response(read)) { _, _ -> throw UiBlocked("未授权") }
        }
        expectPark("PARKED_VERIFY") {
            AgentSession(original).script(response(tap)) { _, _ -> throw UiVerification("需核验") }
        }
        expectPark("PARKED_VERIFY") {
            AgentSession(original.copy(kind = "NOTIFICATION"), allowWait = true)
                .script(response(read)) { _, _ -> throw UiVerification("需核验") }
        }
        val uncertain = AgentSession(original)
        expectPark("PARKED_VERIFY") {
            uncertain.script(response(tap), response(waitCall())) { _, _ -> throw UiUnconfirmed("结果未知") }
        }
        assertTrue(uncertain.run.pendingAction)
        assertEquals(0L, uncertain.run.wakeAtMs)
    }

    @Test fun verifiedPageIsSentOnlyOnFirstDecisionAndNeverInCompactionOrDurableState() {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val session = AgentSession(original.copy(status = "RESUMING", episodeSteps = 16, totalSteps = 16,
                wakeEvent = "机主已核验，验证码 831977", wakeInstruction = "核对结果 private-api-key"), allowWait = true)
            session.verifiedPage = "[Page] $pkg / Home\n[#2] 已核验页面，验证码 993841"
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"已交接"}}]}"""))
            server.enqueue(MockResponse().setBody(response(read)))
            server.enqueue(MockResponse().setBody(response(done)))
            val engine = DecisionEngine(client().newBuilder().proxy(Proxy.NO_PROXY).build(), options,
                "http://127.0.0.1:${server.port}/chat/completions")
            runBlocking {
                engine.decide(listOf("核对报价"), null, pkg, "任务", 7,
                    TaskTools { _, _ -> Observation("[Page] 当前页", "p") }, TaskTrace(), "COMMAND", session = session)
            }
            repeat(3) { i ->
                val raw = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
                assertFalse(raw.contains("831977"))
                assertFalse(raw.contains("993841"))
                assertFalse(raw.contains(options.apiKey))
                val body = wire.parseToJsonElement(raw).jsonObject
                val user = body.getValue("messages").jsonArray[1].jsonObject.str("content")
                val payload = wire.parseToJsonElement(user).jsonObject
                if (i == 0) {
                    assertFalse("tools" in body)
                    assertFalse(raw.contains("已核验页面"))
                } else {
                    assertTrue(body.getValue("tools").jsonArray.any { it.jsonObject["function"]!!.jsonObject.str("name") == "wait_for_reply" })
                    assertEquals("机主已核验，[验证信息已过滤]", payload.str("wakeup_event"))
                    assertEquals("核对结果 [密钥已过滤]", payload.str("resume_instruction"))
                    if (i == 1) assertTrue(payload.str("verified_page").contains("已核验页面"))
                    else assertFalse("verified_page" in payload)
                }
            }
            assertFalse(session.run.toString().contains("已核验页面"))
            assertEquals("", session.verifiedPage)
        } finally { server.shutdown() }
    }
}
