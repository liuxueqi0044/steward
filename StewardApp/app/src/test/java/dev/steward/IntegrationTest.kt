package dev.steward

import dev.steward.core.Command
import dev.steward.core.Skill
import dev.steward.core.Step
import dev.steward.core.Trigger
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** All requests are directed to ephemeral loopback ports, including the model API. */
class IntegrationTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val http = client().newBuilder().proxy(Proxy.NO_PROXY).build()
    private val options = Options(
        packages = setOf("com.example.im", "com.hihonor.hiboard", "com.android.settings"),
        token = "e".repeat(32), phoneIp = "127.0.0.1", pcIp = "127.0.0.1",
        apiKey = "mock-api-key", auto = true, ui = true,
    )
    private val command = Command("cmd_77", "com.example.im", "客户A", reply_text = "收到")

    private inner class Phone(val port: Int) {
        val received = ConcurrentHashMap<String, Command>()
        val skills = ConcurrentLinkedQueue<Skill>()
        val server = PhoneServer(options, { cmd ->
            val existing = received.putIfAbsent(cmd.cmd_id, cmd)
            existing == null || existing == cmd
        }, { skills.add(it) }, port)

        fun post(path: String, body: String, token: String? = options.token): Int {
            val request = Request.Builder().url("http://127.0.0.1:$port/$path")
                .post(body.toRequestBody(jsonType))
            if (token != null) request.header("Authorization", "Bearer $token")
            return http.newCall(request.build()).execute().use { it.code }
        }
    }

    private fun withPhone(test: (Phone) -> Unit) {
        val phone = Phone(ServerSocket(0, 0, loopback).use { it.localPort })
        phone.server.start()
        try {
            test(phone)
        } finally {
            phone.server.stop()
        }
    }

    @Test fun phoneAuthenticatesAndRejectsBlockedOrUnlistedTargetsBeforeDelivery() = withPhone { phone ->
        val body = wire.encodeToString(command)
        assertEquals(401, phone.post("outbox", body, token = null))
        assertEquals(401, phone.post("outbox", body, token = "x".repeat(32)))
        assertEquals(401, phone.post("skills", "not-json", token = null))
        for (pkg in listOf("com.hihonor.hiboard", "com.android.settings", "com.example.other")) {
            assertEquals(422, phone.post("outbox", wire.encodeToString(command.copy(target_app = pkg))))
        }
        assertTrue(phone.received.isEmpty())
        assertTrue(phone.skills.isEmpty())
        assertEquals(202, phone.post("outbox", body))
        assertEquals(202, phone.post("outbox", body))
        assertEquals(409, phone.post("outbox", wire.encodeToString(command.copy(reply_text = "另一次请求"))))
        assertEquals(command, phone.received.values.single())
    }

    @Test fun phoneInstallsOnlyValidSkillJsonAndEnforcesByteLimit() = withPhone { phone ->
        val skill = Skill("invoice", Trigger("FILE", listOf("发票")), listOf(Step("upload_to_pc")))
        val invalid = skill.copy(steps = listOf(Step("pc_rpc", endpoint = "/sync")))
        assertEquals(422, phone.post("skills", wire.encodeToString(invalid)))
        assertEquals(422, phone.post("skills", "{"))
        assertTrue(phone.skills.isEmpty())
        val body = wire.encodeToString(skill)
        val exact = body + " ".repeat(256 * 1024 - body.toByteArray().size)
        assertEquals(202, phone.post("skills", exact))
        assertEquals(413, phone.post("skills", "$exact "))
        assertEquals(skill, phone.skills.single())
    }

    private fun function(name: String, args: String, id: String = "call-1") = buildJsonObject {
        put("id", id)
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("arguments", args)
        }
    }

    private fun completion(vararg calls: JsonObject): String = buildJsonObject {
        putJsonArray("choices") {
            addJsonObject {
                putJsonObject("message") {
                    put("role", "assistant")
                    put("tool_calls", JsonArray(calls.toList()))
                }
            }
        }
    }.toString()

    private fun withModel(test: (MockWebServer, String) -> Unit) {
        val mock = MockWebServer()
        mock.start(loopback, 0)
        try {
            test(mock, "http://127.0.0.1:${mock.port}/chat/completions")
        } finally {
            mock.shutdown()
        }
    }

    private fun DecisionEngine.testDecision(messages: List<String>, previous: String?) = runBlocking {
        decide(messages, previous, command.target_app, command.conversation, 0,
            TaskTools { _, _ -> error("Unexpected UI") }, TaskTrace())
    }

    @Test fun modelReceivesOneMergedRequestAndAuthorizedTools() = withModel { mock, url ->
        val result = completion(function("finish", """{"summary":" 已办完 "}"""))
        mock.enqueue(MockResponse().setBody(result))
        val decision = DecisionEngine(http, options, url).testDecision(listOf("在吗", "改到十点了"), "确认")
        assertEquals(Decision("finish", "已办完"), decision)
        val sent = checkNotNull(mock.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("POST", sent.method)
        assertEquals("/chat/completions", sent.path)
        assertEquals("Bearer ${options.apiKey}", sent.getHeader("Authorization"))
        val raw = sent.body.readUtf8()
        assertFalse(raw.contains(options.token))
        assertFalse(raw.contains(options.apiKey))
        val body = wire.parseToJsonElement(raw).jsonObject
        assertEquals(options.model, body.getValue("model").jsonPrimitive.content)
        val tools = body.getValue("tools").jsonArray.map {
            it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
        }
        assertEquals(14, tools.size)
        assertEquals(setOf("reply_notification", "update_scratchpad", "remember_fact", "launch_app", "read_ui", "see_screen", "click_node", "type_text",
            "tap", "swipe", "press_back", "save_to_pc_inbox", "ignore", "finish"), tools.toSet())
        assertEquals("deepseek-flash", body.getValue("model").jsonPrimitive.content)
        assertEquals("enabled", body.getValue("thinking").jsonObject.str("type"))
        assertEquals("max", body.str("reasoning_effort"))
        assertEquals(16384, body.number("max_tokens"))
        val user = body.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        val data = wire.parseToJsonElement(user).jsonObject
        assertEquals(listOf("在吗", "改到十点了"), data.getValue("incoming").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("确认", data.getValue("last_reply").jsonPrimitive.content)
        assertEquals(1, mock.requestCount)
    }

    @Test fun notificationReceivesChronologicalHistoryAndLocalFactToolDoesNotReachTheScreen() = withModel { mock, url ->
        val session = AgentSession(TaskRun("history"))
        session.recentConversation = buildJsonArray {
            addJsonObject { put("role", "user"); put("content", "十点可以吗") }
            addJsonObject { put("role", "assistant"); put("content", "可以") }
        }
        session.facts = buildJsonArray { add("咖啡偏好为无糖") }
        session.recentActions = buildJsonArray { add("已回复会议安排") }
        mock.enqueue(MockResponse().setBody(completion(function("remember_fact",
            """{"scope":"global","entity":"私有实体","fact_key":"私有键","content":"私有内容"}""", "memo"))))
        mock.enqueue(MockResponse().setBody(completion(function("finish", """{"summary":"已核对"}"""))))
        val engine = DecisionEngine(http, options.copy(ui = false), url)
        val trace = TaskTrace()
        val decision = runBlocking {
            engine.decide(listOf("是几点"), "旧回显", command.target_app, command.conversation, 0,
                TaskTools { _, _ -> error("Local memory must not acquire UI") }, trace, session = session)
        }
        assertEquals("finish", decision.tool)
        assertEquals(2, session.run.totalSteps)
        assertFalse(trace.steps.toString().contains("私有"))
        assertFalse(session.run.episodeTraceJson.contains("私有"))
        repeat(2) { i ->
            val body = wire.parseToJsonElement(mock.takeRequest().body.readUtf8()).jsonObject
            val tools = body.getValue("tools").jsonArray.map { it.jsonObject["function"]!!.jsonObject.str("name") }
            assertTrue("remember_fact" in tools)
            assertFalse("record_submission" in tools)
            val messages = body.getValue("messages").jsonArray
            val input = wire.parseToJsonElement(messages[1].jsonObject.str("content")).jsonObject
            assertEquals(session.recentConversation, input["recent_conversation"])
            assertEquals(session.facts, input["memory_facts"])
            assertEquals(session.recentActions, input["recent_actions"])
            assertFalse("last_reply" in input)
            if (i == 1) {
                assertEquals("memo", messages.last().jsonObject.str("tool_call_id"))
                assertTrue(messages.last().jsonObject.str("content").contains("无可用记忆库"))
            }
        }
    }

    @Test fun submissionToolIsCommandOnlyAndLedgerContextFollowsTheLatestCheckpoint() = withModel { mock, url ->
        val session = AgentSession(TaskRun("ledger", maxEpisodes = 2, totalSteps = 14, episodeSteps = 14))
        session.recentActions = buildJsonArray { add("此前提交") }
        session.facts = buildJsonArray { add("阅读偏好") }
        session.recentConversation = buildJsonArray { add("不应进入指令") }
        mock.enqueue(MockResponse().setBody(completion(function("record_submission",
            """{"action":"comment","target":"私有标题","content":"私有正文"}""", "entry"))))
        mock.enqueue(MockResponse().setBody(completion(function("read_ui",
            """{"package_name":"${command.target_app}"}""", "read"))))
        mock.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"已核实"}}]}"""))
        mock.enqueue(MockResponse().setBody(completion(function("finish", """{"summary":"完成"}"""))))
        val trace = TaskTrace()
        val actions = mutableListOf<String>()
        val engine = DecisionEngine(http, options, url)
        runBlocking {
            engine.decide(listOf("核对结果"), null, command.target_app, command.conversation, 7, TaskTools { name, _ ->
                actions += name
                session.recentActions = buildJsonArray { add("已核实的新记录") }
                Observation("[Page] ${command.target_app} / Detail", "page")
            }, trace, "COMMAND", session = session)
        }
        assertEquals(listOf("read_ui"), actions)
        assertFalse(trace.steps.toString().contains("私有"))
        repeat(4) { i ->
            val body = wire.parseToJsonElement(mock.takeRequest().body.readUtf8()).jsonObject
            val messages = body.getValue("messages").jsonArray
            val user = wire.parseToJsonElement(messages[1].jsonObject.str("content")).jsonObject
            val task = if (i == 2) user.getValue("task").jsonObject else user
            if (i != 2) {
                val tools = body["tools"]!!.jsonArray.map { it.jsonObject["function"]!!.jsonObject.str("name") }
                assertTrue("record_submission" in tools)
                assertFalse("reply_notification" in tools)
            }
            if (i == 1) assertTrue(messages.last().jsonObject.str("content").contains("无可用账本"))
            assertFalse("recent_conversation" in task)
            assertEquals(session.facts, task["memory_facts"])
            val expected = if (i < 2) "此前提交" else "已核实的新记录"
            assertEquals(expected, task.getValue("recent_actions").jsonArray.single().jsonPrimitive.content)
            if (i >= 2) assertFalse(body.toString().contains("私有"))
        }
    }

    @Test fun navigationCannotInventButtonsOrSwitchToAnotherTool() = withModel { mock, url ->
        val planner = DecisionEngine(http, options, url)
        fun choose(labels: List<String>) = runBlocking { planner.chooseLabel("下载目录", labels, emptyList()) }
        val labels = listOf("文件", "收藏")
        mock.enqueue(MockResponse().setBody(completion(function("choose", """{"label":"文件"}"""))))
        assertEquals("文件", choose(labels))
        for (bad in listOf(function("choose", """{"label":"发送"}"""), function("reply_notification", """{"label":"收藏"}"""))) {
            mock.enqueue(MockResponse().setBody(completion(bad)))
            assertThrows(Park::class.java) { choose(labels) }
        }
        assertThrows(Park::class.java) { choose(emptyList()) }
        assertEquals(3, mock.requestCount)
        Step("navigate", target_state = "test", allowed_labels = listOf("确认","提交","发送","同意"), label = "目标").validate()
        val planned = wire.parseToJsonElement(mock.takeRequest().body.readUtf8()).jsonObject
        assertEquals("enabled", planned.getValue("thinking").jsonObject.str("type"))
        assertEquals(16384, planned.number("max_tokens"))
        assertEquals("max", planned.str("reasoning_effort"))
    }

    @Test fun missingKeyDoesNotCallModelAndHttpFailuresAreNotRetried() = withModel { mock, url ->
        val missingKey = DecisionEngine(http, options.copy(apiKey = ""), url)
        val park = assertThrows(Park::class.java) { missingKey.testDecision(listOf("你好"), null) }
        assertEquals("EXCEED_COMPLEXITY", park.reason)
        assertEquals(0, mock.requestCount)
        mock.enqueue(MockResponse().setResponseCode(429))
        val engine = DecisionEngine(http, options, url)
        assertThrows(IOException::class.java) { engine.testDecision(listOf("你好"), null) }
        assertEquals(1, mock.requestCount)
    }

    @Test fun modelMayIgnoreOrParkButCannotSendAmbiguousOrSensitiveReplies() {
        withModel { mock, url ->
            val engine = DecisionEngine(http, options, url)
            fun request(body: String): Decision {
                mock.enqueue(MockResponse().setBody(body))
                return engine.testDecision(listOf("问好"), null)
            }
            val ignore = function("ignore", "{}")
            assertEquals(Decision("ignore"), request(completion(ignore)))
            val park = function("save_to_pc_inbox", """{"reason":"需资料","summary":"请核对"}""")
            assertEquals("NEEDS_PC", assertThrows(Park::class.java) { request(completion(park)) }.reason)
            for (raw in listOf(completion(), completion(ignore, ignore), completion(function("run_process", "{}"))))
                assertEquals("INVALID_TOOL", assertThrows(Park::class.java) { request(raw) }.reason)
            for (args in listOf("{}", """{"text":123}""", """{"text":"验证码 123456"}""",
                """{"text":"${"字".repeat(4097)}"}"""))
                assertThrows(Park::class.java) { request(completion(function("reply_notification", args))) }
        }
    }

    @Test fun guardDetectsSecretsAndHonorsOptionalSinglePaymentThreshold() {
        for (text in listOf("登录密码", "请输入验证码", "需要人脸验证", "OTP 1221", "Verification Code")) {
            assertTrue(text, Guard.sensitive(text))
        }
        assertFalse(Guard.sensitive("会议改到十点"))
        assertFalse(Guard.aboveLimit("付款1000元", null))
        assertFalse(Guard.aboveLimit("付款50元，另付50元", 50.0))
        assertTrue(Guard.aboveLimit("金额：1,200.25", 1200.0))
        assertTrue(Guard.aboveLimit("先付20元，之后再付51元", 50.0))
        assertFalse(Guard.aboveLimit("明年2027年交货", 50.0))
    }

    @Test fun bridgeOnlyAcceptsConsistentPairsOfPrivateAddressesAndStrongTokens() {
        Options().validate()
        options.validate()
        options.copy(phoneIp = "100.64.0.1", pcIp = "100.127.255.254").validate()
        options.copy(phoneIp = "192.168.1.6", pcIp = "192.168.1.5").validate()
        for (address in listOf("0.0.0.0", "192.169.1.5", "100.63.1.5", "100.128.1.5", "100.064.1.5", "100.64.1.256")) {
            assertFalse(address, Options.privateIp(address))
        }
        for (invalid in listOf(
            options.copy(token = "short"), options.copy(pcIp = "100.95.2.3"),
            options.copy(phoneIp = ""), options.copy(apiKey = "key\ninjected"),
            options.copy(limit = Double.NaN), options.copy(limit = -1.0), options.copy(model = "a/b"),
        )) assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
    }
}
