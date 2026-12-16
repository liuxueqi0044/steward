package dev.steward

import dev.steward.core.Signal
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContextMemoryTest {
    @org.junit.After fun closeRoom() = StewardDb.get(RuntimeEnvironment.getApplication()).close()
    private val pkg = "com.example.im"
    private val options = Options(setOf(pkg), auto = true, ui = true, apiKey = "local-test-key")
    private val db get() = StewardDb.get(RuntimeEnvironment.getApplication()).ledger()
    private val first = Signal(100, pkg, "小林", "小林喜欢什么饮品", 100, "notify-5", "NOTIFICATION")

    private fun event(i: Int, text: String = "消息$i") = Event(i.toLong(), "n$i", pkg, first.conversation,
        text, i.toLong(), first.key, if (i % 2 == 0) "NOTIFICATION" else "SENT", "DONE")

    @Test fun historyFiltersAllThreeIdentityFieldsAndExcludesTheCurrentBatch() = runBlocking(Dispatchers.IO) {
        for (i in 1..15) db.insert(event(i))
        db.insert(event(16, "同名会话").copy(key = "other"))
        db.insert(event(17, "其他应用").copy(packageName = "dev.other.app"))
        db.insert(event(18, "其他会话").copy(conversation = "小李"))
        db.insert(event(100, "本批消息"))
        val rows = shortHistory(db, first, options)
        assertEquals((6..15).map { "消息$it" }, rows.map { it.jsonObject.str("content") })
        assertEquals("user", rows.first().jsonObject.str("role"))
        assertEquals("assistant", rows.last().jsonObject.str("role"))
    }

    @Test fun historyBoundsEscapedTextAndStripsCredentials() = runBlocking(Dispatchers.IO) {
        repeat(10) { db.insert(event(it+1, "新消息".repeat(200) + "\n".repeat(50))) }
        db.insert(event(20, "验证码 846132 本次 ${options.apiKey}"))
        val history = shortHistory(db, first, options)
        assertTrue(history.toString().length <= 2400)
        assertTrue(history.size in 2..10)
        assertTrue(history.all { it.jsonObject.str("content").length <= 300 })
        assertFalse(history.toString().contains("846132"))
        assertFalse(history.toString().contains(options.apiKey))
    }

    private fun response(id: Int, name: String, args: JsonObject) = MockResponse().setBody(buildJsonObject {
        putJsonArray("choices") { addJsonObject { putJsonObject("message") {
            put("role", "assistant")
            putJsonArray("tool_calls") { addJsonObject {
                put("id", "c$id"); put("type", "function")
                putJsonObject("function") { put("name", name); put("arguments", args.toString()) }
            } }
        } } }
    }.toString())

    @Test fun rememberedFactReachesNextRequestAndFutureTaskWithNoAdditionalModelCall() = runBlocking(Dispatchers.IO) {
        val model = MockWebServer()
        model.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val id = "memory-test"
            db.insert(event(3, "茶水安排"))
            val session = AgentSession(TaskRun(id, source = pkg, kind = first.kind), db)
            session.prepare(options, first, first.text)
            val args = buildJsonObject {
                put("scope", "chat:$pkg|小林"); put("entity", "小林")
                put("fact_key", "饮品"); put("content", "小林偏好红茶")
            }
            model.enqueue(response(1,"remember_fact",args))
            model.enqueue(response(2,"finish",buildJsonObject { put("summary", "已记住偏好") }))
            val trace = TaskTrace()
            val engine = DecisionEngine(client().newBuilder().proxy(Proxy.NO_PROXY).build(), options,
                "http://127.0.0.1:${model.port}/chat/completions")
            val reply = engine.decide(listOf(first.text),null,pkg, first.conversation,0,
                TaskTools { _, _ -> error("Must not acquire UI") },trace,session = session)
            assertEquals("finish", reply.tool)
            assertEquals(2, model.requestCount)
            fun user(): JsonObject {
                val body = wire.parseToJsonElement(model.takeRequest(1,TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
                return wire.parseToJsonElement(body.getValue("messages").jsonArray[1].jsonObject.str("content")).jsonObject
            }
            val start = user()
            assertTrue(start.getValue("recent_conversation").toString().contains("茶水安排"))
            assertTrue(user().getValue("memory_facts").toString().contains("小林偏好红茶"))
            assertFalse(trace.steps.toString().contains("小林偏好红茶"))
            assertFalse(db.runById(id)!!.episodeTraceJson.contains("小林偏好红茶"))
            val later = AgentSession(TaskRun("future"), db)
            later.prepare(options, first, "小林饮品")
            assertEquals(1, later.facts.size)
            assertEquals(2, model.requestCount)
        } finally { model.shutdown() }
    }
}
