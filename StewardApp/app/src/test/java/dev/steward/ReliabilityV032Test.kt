package dev.steward

import dev.steward.core.*
import dev.steward.ui.UiItem
import dev.steward.ui.UiSemantics
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/** Regression coverage for V0.3.1 / V0.3.2 reliability, leak prevention and isolation fixes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReliabilityV032Test {
    private val pkg = "com.example.im"
    private val opts = Options(packages = setOf(pkg), auto = true, ui = true, apiKey = "test-v032-key")

    private fun toolResponse(id: String, name: String, args: JsonObject): MockResponse {
        val message = buildJsonObject {
            put("role", "assistant")
            put("content", JsonNull)
            putJsonArray("tool_calls") {
                addJsonObject {
                    put("id", id)
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", name)
                        put("arguments", args.toString())
                    }
                }
            }
        }
        return MockResponse().setBody(buildJsonObject {
            putJsonArray("choices") {
                addJsonObject { put("message", message); put("finish_reason", "tool_calls") }
            }
        }.toString())
    }

    @Test fun mergedBatchRetainsRealMessageEvenWhenTrailingMessageMatchesLastReply() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        val mock = MockWebServer()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        var runtime: StewardRuntime? = null
        try {
            mock.enqueue(toolResponse("c1", "finish", buildJsonObject { put("summary", "已处理报价核对") }))
            val engine = StewardRuntime(app, opts, modelEndpoint = "http://127.0.0.1:${mock.port}/chat/completions")
            runtime = engine
            runBlocking(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                dao.remember(Memory("$pkg|客户A", "收到。", now - 10_000L))
                engine.start()
                engine.accept(Event(dedup = "echo-mix-1", packageName = pkg, conversation = "客户A",
                    text = "请帮我核对一下今天的报价。", timestamp = now, key = "k1", kind = "NOTIFICATION"))
                engine.accept(Event(dedup = "echo-mix-2", packageName = pkg, conversation = "客户A",
                    text = "收到。", timestamp = now + 50, key = "k1", kind = "NOTIFICATION"))
                val rows = withTimeout(15_000L) {
                    dao.recent().first { batch ->
                        batch.any { it.dedup == "echo-mix-1" && it.state in setOf("DONE", "PARKED") }
                    }
                }
                val first = rows.single { it.dedup == "echo-mix-1" }
                assertEquals("DONE", first.state)
                assertTrue(first.note.contains("已处理报价核对"))
                assertEquals(1, mock.requestCount)
                val body = mock.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
                assertTrue(body.contains("请帮我核对一下今天的报价。"))
                assertFalse(body.contains("\"收到。\""))
            }
        } finally {
            runtime?.stop()
            mock.shutdown()
            db.close()
        }
    }

    @Test fun skillFileUploadRejectsStaleQueuedEventWhenFileIsReplacedBeforeExecution() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        var runtime: StewardRuntime? = null
        try {
            val engine = StewardRuntime(app, opts)
            runtime = engine
            val drop = File(app.getExternalFilesDir(null) ?: app.filesDir, "drop").apply { mkdirs() }
            val file = File(drop, "quote.xlsx").apply { writeText("version-1") }
            val oldDedup = digest("file|${file.name}|${file.lastModified()}|${file.length()}")
            runBlocking(Dispatchers.IO) {
                val skill = Skill("upload_quote", Trigger("FILE", listOf("quote.xlsx")),
                    listOf(Step("upload_to_pc")))
                dao.store(SkillRow(skill.skill_id, wire.encodeToString(skill), 1L))
                // Queue stale v1 event as if persisted before a restart, then overwrite the file on disk.
                dao.insert(Event(dedup = oldDedup, packageName = "dev.steward.drop", conversation = file.name,
                    text = file.name, timestamp = System.currentTimeMillis() - 5000, key = file.name, kind = "FILE"))
                file.writeText("version-2-much-longer-content")
                file.setLastModified(System.currentTimeMillis() + 2000)
                engine.start()
                val stale = withTimeout(15_000L) {
                    dao.recent().first { batch ->
                        batch.any { it.dedup == oldDedup && it.state in setOf("DONE", "PARKED") }
                    }.single { it.dedup == oldDedup }
                }
                assertEquals("PARKED", stale.state)
                assertTrue(stale.note.contains("ATTACHMENT_ERROR"))
                assertTrue(stale.note.contains("文件已被替换"))
            }
        } finally {
            runtime?.stop()
            File(app.getExternalFilesDir(null) ?: app.filesDir, "drop/quote.xlsx").delete()
            db.close()
        }
    }

    @Test fun reportStaysPendingSyncUntilPcConfirmsReceiptAndTransitionsToDoneAfterAck() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        val model = MockWebServer()
        model.start(InetAddress.getByName("127.0.0.1"), 0)
        var runtime: StewardRuntime? = null
        try {
            model.enqueue(toolResponse("fin1", "finish", buildJsonObject { put("summary", "调研结论") }))
            // Deliberately no PC configured so transfer stays queued without HTTP ACK.
            val engine = StewardRuntime(app, opts, modelEndpoint = "http://127.0.0.1:${model.port}/chat/completions")
            runtime = engine
            runBlocking(Dispatchers.IO) {
                val cmd = Command("cmd_ack_test", pkg, "汇报测试", strategy = "AGENT_TASK",
                    reply_text = "测试任务", auto_execute = true)
                engine.start()
                engine.accept(Event(dedup = "cmd:${cmd.cmd_id}", packageName = pkg, conversation = cmd.conversation,
                    text = wire.encodeToString(cmd), timestamp = System.currentTimeMillis(),
                    key = cmd.cmd_id, kind = "COMMAND"))
                val pending = withTimeout(15_000L) {
                    dao.recent().first { batch ->
                        batch.any { it.dedup == "cmd:${cmd.cmd_id}" && it.state == "PENDING_SYNC" }
                    }.single { it.dedup == "cmd:${cmd.cmd_id}" }
                }
                assertEquals("PENDING_SYNC", pending.state)
                assertTrue(pending.note.contains("报告待上传电脑"))
                assertEquals(1, dao.transfers().size)
                dao.delivered(pending.batch)
                val acked = checkNotNull(dao.duplicate("cmd:${cmd.cmd_id}"))
                assertEquals("DONE", acked.state)
                assertTrue(acked.note.contains("电脑已确认收到"))
                assertTrue(dao.transfers().isEmpty())
            }
        } finally {
            runtime?.stop()
            model.shutdown()
            db.close()
        }
    }

    @Test fun workscreenOnlyRejectsPrimaryDisplayFallback() = runBlocking {
        val strict = opts.copy(workscreenOnly = true)
        val tools = ScreenTools(strict, NonBlockingLaneScheduler(this)) { 0 }
        val error = assertThrows(Park::class.java) {
            runBlocking { tools.perform("read_ui", buildJsonObject { put("package_name", pkg) }) }
        }
        assertEquals("DISPLAY_REQUIRED", error.reason)
    }

    @Test fun browsePageWithPricesDoesNotTriggerPaymentContextWhileCheckoutDoes() {
        val article = listOf(
            UiItem(1, null, 0, "一块小板，让 AI 操作真实 iPhone！测试板约 500 元", "", "", 500, 300),
            UiItem(2, null, 0, "点赞 97", "", "", 1200, 2500, button = true)
        )
        assertFalse(UiSemantics.isPaymentContext(article, "小红书"))
        val checkout = listOf(
            UiItem(1, null, 0, "应付金额：¥501.00", "", "", 500, 300),
            UiItem(2, null, 0, "确认付款", "", "", 500, 2200, button = true)
        )
        assertTrue(UiSemantics.isPaymentContext(checkout, "收银台"))
    }

    @Test fun visionAndBudgetReminderMergeIntoOneUserMessageWithoutConsecutiveUsers() {
        val transcript = mutableListOf<JsonObject>()
        transcript += buildJsonObject { put("role", "system"); put("content", "sys") }
        transcript += buildJsonObject { put("role", "user"); put("content", "start") }
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val engine = DecisionEngine(client(), opts, "http://127.0.0.1:${server.port}/chat/completions")
            repeat(12) { i ->
                server.enqueue(toolResponse("r$i", "read_ui", buildJsonObject { put("package_name", pkg) }))
            }
            server.enqueue(toolResponse("vis13", "see_screen", buildJsonObject { }))
            server.enqueue(toolResponse("fin14", "finish", buildJsonObject { put("summary", "完成") }))
            var n = 0
            val img = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
            runBlocking {
                val res = engine.decide(listOf("调研"), null, pkg, "测试", 16, TaskTools { name, _ ->
                    if (name == "see_screen") Observation("工作屏", "vis-${++n}", image = ScreenImage(img, "auto"))
                    else Observation("[Page] p${++n}", "s$n")
                }, TaskTrace(), "COMMAND", session = AgentSession(TaskRun("one", maxEpisodes = 1)))
                assertEquals("finish", res.tool)
            }
            // Inspect the final request right after step 13 (see_screen + budget reminder).
            var lastReq = ""
            repeat(server.requestCount) { lastReq = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8() }
            val messages = wire.parseToJsonElement(lastReq).jsonObject.getValue("messages").jsonArray
                .map { it.jsonObject }
            for (i in 1 until messages.size) {
                assertFalse("Consecutive user messages at $i",
                    messages[i - 1].str("role") == "user" && messages[i].str("role") == "user")
            }
            val tail = messages.last()
            assertEquals("user", tail.str("role"))
            val blocks = tail.getValue("content").jsonArray.toString()
            assertTrue(blocks.contains("image_url"))
            assertTrue(blocks.contains("预算提醒"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun sweepOutgoingDeletesExpiredAttachmentsAndPruneCapsHistory() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
        val box = Mailbox(app, opts, dao, scope)
        try {
            val staleDir = File(app.cacheDir, "outgoing/stale-dir").apply { mkdirs() }
            val staleFile = File(staleDir, "old.pdf").apply { writeText("old") }
            staleFile.setLastModified(System.currentTimeMillis() - 900_000L)
            staleDir.setLastModified(System.currentTimeMillis() - 900_000L)
            val freshDir = File(app.cacheDir, "outgoing/fresh-dir").apply { mkdirs() }
            val freshFile = File(freshDir, "new.pdf").apply { writeText("new") }
            box.sweepOutgoing(600_000L)
            assertFalse(staleDir.exists())
            assertTrue(freshFile.exists())
            freshDir.deleteRecursively()

            runBlocking(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                dao.insert(Event(dedup = "old-done", packageName = pkg, conversation = "c", text = "old",
                    timestamp = now - 40L * 86400_000L, key = "k", kind = "NOTIFICATION", state = "DONE",
                    changed = now - 40L * 86400_000L))
                dao.insert(Event(dedup = "old-parked", packageName = pkg, conversation = "c", text = "keep",
                    timestamp = now - 40L * 86400_000L, key = "k", kind = "NOTIFICATION", state = "PARKED",
                    changed = now - 40L * 86400_000L))
                val removed = dao.prune(now - 30L * 86400_000L)
                assertTrue(removed >= 1)
                assertNull(dao.duplicate("old-done"))
                assertNotNull(dao.duplicate("old-parked"))
                repeat(120) { i ->
                    dao.insert(Event(dedup = "hist-$i", packageName = pkg, conversation = "big-chat",
                        text = "msg-$i", timestamp = now + i, key = "k-big", kind = "NOTIFICATION", state = "DONE"))
                }
                val recent = dao.conversation(pkg, "big-chat", "k-big", Long.MAX_VALUE)
                assertEquals(100, recent.size)
                assertEquals("msg-119", recent.first().text)
                assertEquals("msg-20", recent.last().text)
            }
        } finally {
            box.close()
            db.close()
        }
    }
}
