package dev.steward

import dev.steward.core.NonBlockingLaneScheduler
import dev.steward.ui.UiBlocked
import dev.steward.ui.UiUnavailable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit

class VisionProtocolTest {
    private val pkg = "dev.example.store"
    private val options = Options(setOf(pkg), auto = true, ui = true, apiKey = "test-key")
    private val read = "read_ui" to """{"package_name":"$pkg"}"""
    private val finish = "finish" to """{"summary":"已核对卡片"}"""
    private val auto = "see_screen" to "{}"
    private fun shot(n: Int) = "sample-$n-picture".toByteArray()
    private fun encoded(n: Int) = Base64.getEncoder().encodeToString(shot(n))
    private fun response(n: Int, vararg calls: Pair<String, String>) = buildJsonObject {
        putJsonArray("choices") { addJsonObject { putJsonObject("message") {
            put("role", "assistant")
            put("reasoning_content", "reasoning-$n")
            put("content", JsonNull)
            putJsonArray("tool_calls") {
                calls.forEachIndexed { i, (name, args) -> addJsonObject {
                    put("type", "function")
                    put("id", "id-$n-$i")
                    putJsonObject("function") { put("name", name); put("arguments", args) }
                } }
            }
        } } }
    }.toString()

    private fun exercise(block: suspend (MockWebServer, DecisionEngine) -> Unit) {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val http = client().newBuilder().proxy(Proxy.NO_PROXY).build()
            val engine = DecisionEngine(http, options, "http://127.0.0.1:${server.port}/chat/completions")
            runBlocking { block(server, engine) }
        } finally { server.shutdown() }
    }

    private fun MockWebServer.body() =
        wire.parseToJsonElement(takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
    private suspend fun DecisionEngine.decideTask(trace: TaskTrace, tools: TaskTools) =
        decide(listOf("调研验证码页面设计"), null, pkg, "调研", 7, tools, trace, "COMMAND")

    @Test fun interruptedCompactionUsesDurableStepsAndRunningResumeOnlyAddsRecentHints() = exercise { server, engine ->
        val saved = TaskRun("resuming", maxEpisodes = 2, episodeSteps = 9, totalSteps = 9,
            planJson = "核对第二项", episodeTraceJson = JsonArray(List(9) { JsonPrimitive("已核实第 $it 项") }).toString())
        val tools = TaskTools { _, _ -> error("恢复后禁止重放操作") }
        for (status in listOf("RUNNING", "COMPACTING")) {
            if (status == "COMPACTING") server.enqueue(MockResponse().setBody(
                """{"choices":[{"message":{"role":"assistant","content":"前九项已核对"}}]}"""))
            server.enqueue(MockResponse().setBody(response(1, finish)))
            val session = AgentSession(saved.copy(status = status))
            val trace = TaskTrace()
            engine.decide(listOf("核对资料"), null, pkg, "调研", 7, tools, trace, "COMMAND", session = session)
            assertEquals(10, trace.steps.size)
            if (status == "COMPACTING") {
                val compact = server.body()
                assertFalse("tools" in compact)
                val input = wire.parseToJsonElement(compact.getValue("messages").jsonArray[1].jsonObject.str("content")).jsonObject
                assertEquals(9, input.getValue("steps").jsonArray.size)
                assertFalse(session.run.episodeTraceJson.contains("已核实第"))
            }
            val messages = server.body()["messages"]!!.jsonArray
            assertEquals(2, messages.size)
            val payload = wire.parseToJsonElement(messages[1].jsonObject.str("content")).jsonObject
            assertEquals("核对第二项", payload["working_memory"]!!.jsonObject.str("plan"))
            if (status == "COMPACTING") {
                assertEquals(2, payload.number("episode"))
                assertEquals("前九项已核对", payload.str("episode_summary"))
                assertFalse("resumed_steps" in payload)
            } else {
                assertEquals(1, payload.number("episode"))
                val hints = payload.getValue("resumed_steps").jsonArray
                assertEquals(6, hints.size)
                assertEquals("已核实第 3 项", hints.first().jsonPrimitive.content)
            }
        }
    }

    @Test fun fourthPageFoldsOnlyTheOldestToolReceiptAndPreservesEveryAssistantAndId() = exercise { server, engine ->
        val answers = List(5) { response(it, read) }
        (answers + response(5, finish)).forEach { server.enqueue(MockResponse().setBody(it)) }
        var next = 0
        val pages = List(5) { "动作已提交\n[Page] $pkg / Detail$it (display=7, 1440x2560)\n[#$it] 详情$it" }
        engine.decideTask(TaskTrace()) { _, _ -> Observation(pages[next], "page-${next++}") }
        repeat(6) { count ->
            val messages = server.body().getValue("messages").jsonArray.drop(2).map { it.jsonObject }
            assertEquals(count * 2, messages.size)
            repeat(count) { index ->
                val original = wire.parseToJsonElement(answers[index]).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]
                assertEquals(original, messages[index * 2])
                val receipt = messages[index * 2 + 1]
                assertEquals("tool", receipt.str("role"))
                assertEquals("id-$index-0", receipt.str("tool_call_id"))
                val expected = if (index < count - 3) "[历史页面已折叠] $pkg / Detail$index · 动作已提交" else pages[index]
                assertEquals(expected, receipt.str("content"))
            }
        }
    }

    @Test fun largeTextCompactsEarlyButImageBytesDoNotAndOnlyCleanWorkingMemorySurvives() = exercise { server, engine ->
        val pad = "update_scratchpad" to """{"plan":"查第二项","notes":"标题甲，验证码 319874，test-key"}"""
        val summary = "已核对第一项，验证码 228811。" + "好".repeat(650)
        listOf(response(1, pad), response(2, auto), response(3, read),
            """{"choices":[{"message":{"role":"assistant","content":"$summary"}}]}""",
            response(4, finish)).forEach { server.enqueue(MockResponse().setBody(it)) }
        val session = AgentSession(TaskRun("large", maxEpisodes = 5))
        val actions = mutableListOf<String>()
        val trace = TaskTrace()
        val result = engine.decide(listOf("阅读两项"), null, pkg, "调研", 7, TaskTools { name, _ ->
            actions += name
            when (name) {
                "see_screen" -> Observation("工作屏", "image", image = ScreenImage(ByteArray(40_000), "auto"))
                "read_ui" -> Observation("当前页面\n[Page] $pkg / Detail\n" + "正文".repeat(14_100), "detail")
                else -> error("草稿不得触发工作屏")
            }
        }, trace, "COMMAND", session = session)
        assertEquals("finish", result.tool)
        assertEquals(listOf("see_screen", "read_ui"), actions)
        assertEquals(2, session.run.episode)
        assertEquals(4, session.run.totalSteps)
        assertEquals(1, session.run.episodeSteps)
        assertEquals(600, session.run.episodeSummary.length)
        assertFalse(session.run.toString().contains("228811"))
        assertFalse(session.run.toString().contains("319874"))
        assertFalse(session.run.toString().contains(options.apiKey))
        assertFalse(trace.steps.toString().contains("标题甲"))
        val requests = List(5) { server.body() }
        fun task(i: Int) = wire.parseToJsonElement(requests[i]["messages"]!!.jsonArray[1].jsonObject.str("content")).jsonObject
        assertEquals(5, task(0).number("max_episodes"))
        assertFalse(task(0).containsKey("working_memory"))
        val padData = task(1).getValue("working_memory").jsonObject
        assertEquals("查第二项", padData.str("plan"))
        assertEquals("标题甲，[验证信息已过滤]，[密钥已过滤]", padData.str("notes"))
        assertTrue(requests[2].toString().contains("data:image/jpeg;base64,"))
        val compact = requests[3]
        assertFalse(compact.containsKey("tools"))
        assertTrue(compact.toString().contains("阅读两项"))
        assertTrue(compact.toString().contains("标题甲"))
        assertTrue(compact.toString().contains("$pkg / Detail"))
        assertFalse(compact.toString().contains("正文"))
        for (i in 3..4) {
            val messages = requests[i].getValue("messages").jsonArray
            assertEquals(listOf("system", "user"), messages.map { it.jsonObject.str("role") })
            assertTrue(messages.all { it.jsonObject["content"] is JsonPrimitive })
            assertFalse(messages.toString().contains("reasoning-"))
            assertFalse(messages.toString().contains("base64,"))
            assertFalse(messages.toString().contains("319874"))
        }
        assertEquals(session.run.episodeSummary, task(4).str("episode_summary"))
        assertEquals(padData, task(4)["working_memory"])
    }

    @Test fun imageOnlyFollowsClosedToolIdsWithUnmodifiedAssistantAndNeverEntersTrace() = exercise { server, engine ->
        val batch = response(1, read, auto, read)
        server.enqueue(MockResponse().setBody(batch))
        server.enqueue(MockResponse().setBody(response(2, "see_screen" to """{"detail":"low"}""")))
        server.enqueue(MockResponse().setBody(response(3, "see_screen" to """{"detail":"high"}""")))
        server.enqueue(MockResponse().setBody(response(4, finish)))
        val trace = TaskTrace()
        var sequence = 0
        assertEquals(Decision("finish", "已核对卡片"), engine.decideTask(trace) { name, args ->
            if (name != "see_screen") Observation("[Page] 当前页面", "state-1")
            else {
                sequence++
                Observation("3 个编号 · 1440×2560", "state-$sequence",
                    image = ScreenImage(shot(sequence), args["detail"]?.jsonPrimitive?.content ?: "auto"))
            }
        })
        val first = server.body()
        assertFalse(first.toString().contains("data:image"))
        assertTrue(first.toString().contains("调研验证码页面设计"))
        val spec = first.getValue("tools").jsonArray.map { it.jsonObject.getValue("function").jsonObject }
            .single { it.str("name") == "see_screen" }.getValue("parameters").jsonObject
        assertTrue(spec.getValue("required").jsonArray.isEmpty())
        val detail = spec.getValue("properties").jsonObject.getValue("detail").jsonObject
        assertEquals("auto", detail.str("default"))
        assertEquals(listOf("low", "auto", "high"), detail.getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        val requests = List(3) { server.body().getValue("messages").jsonArray.map { it.jsonObject } }
        val after = requests.first()
        assertEquals(listOf("system","user","assistant","tool","tool","tool","user"), after.map { it.str("role") })
        assertEquals(wire.parseToJsonElement(batch).jsonObject.getValue("choices").jsonArray[0].jsonObject["message"], after[2])
        assertEquals((0..2).map { "id-1-$it" }, after.subList(3,6).map { it.str("tool_call_id") })
        requests.forEachIndexed { i, messages ->
            val arrays = messages.filter { it["content"] is JsonArray }
            assertTrue(arrays.all { it.str("role") == "user" })
            assertEquals(minOf(i + 1, 2), arrays.size)
            val parts = arrays.last().getValue("content").jsonArray
            assertEquals(listOf("text", "image_url"), parts.map { it.jsonObject.str("type") })
            val image = parts[1].jsonObject.getValue("image_url").jsonObject
            assertEquals("data:image/jpeg;base64," + encoded(i + 1), image.str("url"))
            assertEquals(listOf("auto","low","high")[i], image.str("detail"))
            assertTrue(messages.filter { it.str("role") == "tool" }.all {
                it["content"] is JsonPrimitive && !it.str("content").contains("base64")
            })
        }
        val final = requests.last()
        assertEquals("[历史截图已省略]", final[6].str("content"))
        assertFalse(final.toString().contains(encoded(1)))
        assertTrue(final.toString().contains(encoded(2)))
        assertTrue(final.toString().contains("reasoning-1"))
        val log = trace.steps.toString() + trace.observations + trace.screen
        assertFalse(log.contains("base64"))
        assertFalse(log.contains("reasoning-"))
        (1..3).forEach { assertFalse(log.contains(encoded(it))) }
    }

    @Test fun unavailableOrProtectedVisionNeverSendsImagesAndModelCanFinish() = exercise { server, engine ->
        listOf(response(1, auto), response(2, auto), response(3, read), response(4, finish))
            .forEach { server.enqueue(MockResponse().setBody(it)) }
        var n = 0
        val trace = TaskTrace()
        val result = engine.decideTask(trace) { _, _ ->
            when (++n) {
                1 -> throw UiUnavailable("当前窗口无帧")
                2 -> throw UiBlocked("敏感输入")
                else -> Observation("[Page] 安全页面", "recovered")
            }
        }
        assertEquals("finish", result.tool)
        assertTrue(trace.observations[0].contains("无帧"))
        assertTrue(trace.observations[1].contains("敏感输入"))
        repeat(4) { assertFalse(server.body().toString().contains("data:image")) }
    }

    @Test fun primaryScreenDoesNotRequireAnAccessibilityOrMediaProjectionSession() = runBlocking {
        val tools = ScreenTools(options, NonBlockingLaneScheduler(this)) { 0 }
        val obs = tools.perform("see_screen", buildJsonObject { })
        assertNull(obs.image)
        assertTrue(obs.text.contains("主屏") && obs.text.contains("read_ui"))
    }

    @Test fun commandGetsThreeEpisodesAndOnlyFourFinalRemindersWhileNotificationsStayAt16() = exercise { server, engine ->
        assertEquals(16, MAX_AGENT_STEPS)
        assertEquals(600_000L, COMMAND_TIMEOUT_MS)
        repeat(48) { i ->
            if (i == 16 || i == 32) server.enqueue(MockResponse().setBody(
                """{"choices":[{"message":{"role":"assistant","content":"已完成 $i 步"}}]}"""))
            server.enqueue(MockResponse().setBody(response(i, if (i == 47) finish else read)))
        }
        var n = 0
        val trace = TaskTrace()
        assertEquals("finish", engine.decideTask(trace) { _, _ -> Observation("新内容", "page-${++n}") }.tool)
        assertEquals(48, trace.steps.size)
        assertEquals(50, server.requestCount)
        repeat(48) { used ->
            if (used == 16 || used == 32) {
                val summary = server.body()
                assertFalse(summary.containsKey("tools"))
                assertFalse(summary.toString().contains("reasoning-"))
                val input = summary.getValue("messages").jsonArray.last().jsonObject.str("content")
                val steps = wire.parseToJsonElement(input).jsonObject.getValue("steps").jsonArray
                assertEquals(16, steps.size)
                assertTrue(steps.first().jsonPrimitive.content.startsWith("${used - 15}  read_ui"))
            }
            val messages = server.body().getValue("messages").jsonArray
            val prompt = messages.first().jsonObject.str("content")
            assertTrue(prompt.contains("48 步"))
            assertFalse(messages.zipWithNext().any { (a, b) -> a.jsonObject.str("role") == "user" && b.jsonObject.str("role") == "user" })
            if (used == 16 || used == 32) {
                assertEquals(2, messages.size)
                val task = wire.parseToJsonElement(messages[1].jsonObject.str("content")).jsonObject
                assertEquals(used / 16 + 1, task.number("episode"))
                assertEquals("已完成 $used 步", task.str("episode_summary"))
            }
            val last = messages.last().jsonObject.str("content")
            if (used >= 44) assertTrue(last.contains("还剩 ${48-used} 步"))
            else assertFalse(last.contains("预算提醒"))
        }
    }

    @Test fun concreteCredentialsAndInlineImagesAreRemovedWithoutSilencingOrdinaryResearch() {
        val text = "调研验证码和密码设计，说明动态密码是什么，整理付款页面。"
        assertEquals(text, Guard.scrub(text, options))
        for (secret in listOf("验证码为：123456", "654321 是您的验证码", "登录密码是 TestPass123",
            "OTP: AB12CD", "人脸验证 123456", "data:image/jpeg;base64,YQ==", "a".repeat(1024))) {
            assertEquals(text, Guard.scrub(text + secret, options).substringBefore('['))
            assertFalse(Guard.scrub(secret, options).contains(secret.takeLast(4)))
        }
    }

    @Test fun multiplePicturesShareOneUserTurnAndNeverExceedTheHistoryLimit() = exercise { server, engine ->
        server.enqueue(MockResponse().setBody(response(1, auto, auto, auto)))
        server.enqueue(MockResponse().setBody(response(2, finish)))
        var n = 0
        engine.decideTask(TaskTrace()) { _, _ -> Observation("工作屏", "same", image = ScreenImage(shot(++n), "auto")) }
        server.body()
        val transcript = server.body().getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool", "tool", "tool", "user"), transcript.map { it.str("role") })
        val blocks = transcript.last().getValue("content").jsonArray
        assertEquals(4, blocks.size)
        assertFalse(blocks.toString().contains(encoded(1)))
        assertTrue(blocks[0].jsonObject.str("text").contains("id-1-1"))
        assertTrue(blocks[1].toString().contains(encoded(2)))
        assertTrue(blocks[2].jsonObject.str("text").contains("id-1-2"))
        assertTrue(blocks[3].toString().contains(encoded(3)))
    }
}
