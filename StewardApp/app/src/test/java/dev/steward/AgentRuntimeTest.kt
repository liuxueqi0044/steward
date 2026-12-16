package dev.steward

import dev.steward.core.Skill
import dev.steward.core.Step
import dev.steward.core.Ticket
import dev.steward.core.Trigger
import dev.steward.ui.UiControl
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

/** Real Room, startup drop scan, lane scheduling and HTTP. No configured computer or external API. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentRuntimeTest {
    private val enabled = Options(packages = setOf("com.example.im"), auto = true, ui = true,
        apiKey = "mock-file-agent-key")
    private val original = "文件正文不能进入模型-payload-marker"
    private val summary = "已登记报价单"
    private val reasoningMarker = "server-only-reasoning"

    private fun answer(tool: String): MockResponse {
        val args = buildJsonObject {
            put("summary", summary)
            if (tool == "save_to_pc_inbox") put("reason", "需要电脑核对原件")
        }
        val message = buildJsonObject {
            put("role", "assistant")
            put("content", JsonNull)
            put("reasoning_content", reasoningMarker)
            putJsonArray("tool_calls") {
                addJsonObject {
                    put("id", "file_action_1")
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", tool)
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

    private fun runFile(
        options: Options = enabled, tool: String = "finish", skill: Skill? = null,
        check: suspend (MockWebServer, File, Event, List<Transfer>) -> Unit
    ) {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val dao = db.ledger()
        val mock = MockWebServer()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        var runtime: StewardRuntime? = null
        try {
            mock.enqueue(answer(tool))
            val engine = StewardRuntime(app, options,
                modelEndpoint = "http://127.0.0.1:${mock.port}/chat/completions")
            runtime = engine
            val drop = File(app.getExternalFilesDir(null) ?: app.filesDir, "drop").apply { mkdirs() }
            val file = File(drop, "测试报价单.txt").apply { writeText(original) }
            runBlocking(Dispatchers.IO) {
                if (skill != null) dao.store(SkillRow(skill.skill_id, wire.encodeToString(skill), 1L))
                engine.start()
                val rows = withTimeout(15_000L) {
                    dao.recent().first { batch ->
                        batch.any { it.kind == "FILE" && it.key == file.name && it.state in setOf("DONE", "PARKED") }
                    }
                }
                val row = rows.single { it.kind == "FILE" && it.key == file.name }
                check(mock, file, row, dao.transfers())
            }
        } finally {
            try { runtime?.stop() } finally {
                try { mock.shutdown() } finally { db.close() }
            }
        }
    }

    @Test fun unmatchedFileSuppliesOnlyMetadataAndExplicitHandoffStagesOriginalOffline() =
        runFile(tool = "save_to_pc_inbox") { mock, file, row, transfers ->
            assertEquals(row.note, "PARKED", row.state)
            assertEquals(1, mock.requestCount)
            val request = checkNotNull(mock.takeRequest(1, TimeUnit.SECONDS))
            val body = wire.parseToJsonElement(request.body.readUtf8()).jsonObject
            val turns = body.getValue("messages").jsonArray.map { it.jsonObject }
            val prompt = turns.single { it.str("role") == "user" }.str("content")
            val payload = wire.parseToJsonElement(prompt).jsonObject
            assertEquals("FILE", payload.str("event_kind"))
            assertEquals(fileContext(checkNotNull(file.parentFile), row.signal()), payload["file"])
            assertFalse(body.toString().contains("payload-marker"))
            assertFalse(prompt.contains(file.absolutePath))
            assertFalse(prompt.contains(file.parentFile!!.parentFile!!.name + File.separator + "drop"))
            assertFalse(prompt.contains(enabled.apiKey))
            val transfer = transfers.single()
            assertEquals(row.batch, transfer.taskId)
            val ticket = wire.decodeFromString<Ticket>(transfer.ticket)
            assertEquals(row.batch, ticket.task_id)
            assertTrue(transfer.ticket.contains("需要电脑核对原件"))
            assertFalse(transfer.ticket.contains(reasoningMarker))
            assertEquals("inbox/files/" + checkNotNull(transfer.remoteName), ticket.attachments.single())
            val pending = File(RuntimeEnvironment.getApplication().filesDir, "pending")
            val snapshot = File(pending, checkNotNull(transfer.localFile))
            assertTrue(snapshot.isFile)
            assertNotEquals(file.canonicalFile, snapshot.canonicalFile)
            assertArrayEquals(original.toByteArray(), snapshot.readBytes())
        }

    @Test fun finishWritesSummaryToTheTaskLogWithoutCreatingATicket() =
        runFile { mock, _, row, transfers ->
            assertEquals(row.note, "DONE", row.state)
            assertEquals(1, mock.requestCount)
            assertTrue(row.note, row.note.contains(summary))
            assertFalse(row.note.contains(reasoningMarker))
            assertTrue(transfers.isEmpty())
        }

    @Test fun observationModeNeverInvokesTheModelForUnmatchedFiles() =
        runFile(options = enabled.copy(auto = false, ui = false)) { mock, _, row, transfers ->
            assertEquals(row.note, "DONE", row.state)
            assertEquals(0, mock.requestCount)
            assertTrue(transfers.isEmpty())
        }

    @Test fun automatedRepliesAloneDoNotOptFilesIntoAgentProcessing() =
        runFile(options = enabled.copy(ui = false)) { mock, _, row, transfers ->
            assertEquals(row.note, "DONE", row.state)
            assertEquals(0, mock.requestCount)
            assertTrue(transfers.isEmpty())
        }

    @Test fun matchingLocalIgnoreSkillRetainsPriorityOverTheAgent() {
        val skill = Skill("local_ignore", Trigger("FILE", listOf("报价单")), listOf(Step("ignore")))
        runFile(skill = skill) { mock, _, row, transfers ->
            assertEquals(row.note, "DONE", row.state)
            assertTrue(row.note, row.note.contains(skill.skill_id))
            assertEquals(0, mock.requestCount)
            assertTrue(transfers.isEmpty())
        }
    }
    @Test fun unmatchedAuthorizedExternalWindowRunsOnceWithoutOwnUiFeedback() {
        val app = RuntimeEnvironment.getApplication()
        val db = StewardDb.get(app)
        val mock = MockWebServer()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val runtime = StewardRuntime(app, enabled, modelEndpoint = "http://127.0.0.1:${mock.port}/chat/completions")
        try {
            mock.enqueue(answer("finish"))
            runtime.start()
            UiControl.onWindow("com.example.im", "com.example.im.FromAgent", 0, false)
            UiControl.onWindow("com.other", "com.other.Foreign", 0, true)
            UiControl.onWindow("com.example.im", "com.example.im.OtherScreen", 33, true)
            repeat(2) { UiControl.onWindow("com.example.im", "com.example.im.Main", 0, true) }
            runBlocking(Dispatchers.IO) {
                val event = withTimeout(12_000L) {
                    db.ledger().recent().first { list -> list.any { it.kind == "WINDOW" && it.state == "DONE" } }
                }.single { it.kind == "WINDOW" }
                assertEquals("com.example.im.Main", event.text)
                assertTrue(event.note.contains(summary))
            }
            val body = wire.parseToJsonElement(mock.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
            val payload = wire.parseToJsonElement(body.getValue("messages").jsonArray[1].jsonObject.str("content")).jsonObject
            assertEquals("WINDOW", payload.str("event_kind"))
            assertEquals(1, mock.requestCount)
            assertFalse(body.getValue("tools").toString().contains("reply_notification"))
        } finally {
            runtime.stop()
            mock.shutdown()
            db.close()
        }
    }
}
