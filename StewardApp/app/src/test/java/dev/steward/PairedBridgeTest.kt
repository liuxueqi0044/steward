package dev.steward

import dev.steward.core.Command
import dev.steward.core.Schedule
import dev.steward.core.Ticket
import dev.steward.core.Skill
import dev.steward.core.Trigger
import dev.steward.core.Step
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Opt in with STEWARD_BRIDGE_PYTHON. Only synthetic files in a new, temporary mailbox are used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairedBridgeTest {
    private fun call(tool: String, args: JsonObject = buildJsonObject {}): MockResponse = MockResponse().setBody(buildJsonObject {
        putJsonArray("choices") {
            addJsonObject {
                put("finish_reason", "tool_calls")
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", JsonNull)
                    put("reasoning_content", "private-model-transcript")
                    putJsonArray("tool_calls") {
                        addJsonObject {
                            put("id", "call_$tool")
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tool)
                                put("arguments", args.toString())
                            }
                        }
                    }
                }
            }
        }
    }.toString())

    @Test fun pushSkillsAndDraftThenVerifyInboxPairsInvoiceAndExcelRpc() {
        val python = System.getenv("STEWARD_BRIDGE_PYTHON").orEmpty()
        assumeTrue("Set STEWARD_BRIDGE_PYTHON to an absolute Python executable with PcBridge dependencies", python.isNotBlank())
        val app = RuntimeEnvironment.getApplication()
        val loopback = InetAddress.getByName("127.0.0.1")
        for (p in listOf(8787, 8788)) ServerSocket(p, 1, loopback).close()
        val token = UUID.randomUUID().toString()
        val folder = Files.createTempDirectory("steward-paired-").toFile()
        val root = File("../../PcBridge").canonicalFile
        require(File(root, "pcbridge.py").isFile)
        val builder = ProcessBuilder(python, "-B", "pcbridge.py").directory(root)
            .redirectErrorStream(true).redirectOutput(File(folder, "pc.log"))
        builder.environment().apply {
            put("STEWARD_TOKEN", token)
            put("STEWARD_BIND", "127.0.0.1")
            put("STEWARD_PORT", "8788")
            put("STEWARD_HOME", folder.absolutePath)
            put("STEWARD_PHONE_URL", "http://127.0.0.1:8787")
        }
        val child = builder.start()
        val db = StewardDb.get(app).ledger()
        val model = MockWebServer().apply { start(loopback, 0) }
        val apiKey = "mock-paired-api-key"
        val fixture = "synthetic-screen-pixels".toByteArray()
        val encoded = java.util.Base64.getEncoder().encodeToString(fixture)
        val armed = ConcurrentHashMap<String, TaskRun>()
        val runtime = StewardRuntime(app, Options(packages = setOf("com.example.im"),
            auto = true, ui = true, apiKey = apiKey, pcIp = "127.0.0.1", phoneIp = "127.0.0.1", token = token),
            modelEndpoint = "http://127.0.0.1:${model.port}/chat/completions",
            uiFactory = { TaskTools { tool, _ ->
                when (tool) {
                    "read_ui" -> Observation("[Page] #1", "card")
                    "see_screen" -> Observation("工作屏 JPEG 720×1280", "card", image = ScreenImage(fixture, "auto"))
                    else -> error("Unexpected tool")
                }
            } }, wake = object : WakeEffects {
                override fun arm(run: TaskRun) { armed[run.taskId] = run }
                override fun disarm(run: TaskRun) { armed.remove(run.taskId) }
            })
        try {
            runBlocking(Dispatchers.IO) {
                suspend fun until(predicate: suspend () -> Boolean) {
                    withTimeout(20_000) {
                        while (!predicate()) {
                            check(child.isAlive) { File(folder, "pc.log").readText() }
                            delay(100)
                        }
                    }
                }
                until { File(folder, "outbox").isDirectory && File(folder, "skills").isDirectory }
                runtime.start()
                until { StewardService.info.value.contains("127.0.0.1:8787") }
                val inbox = File(folder, "inbox")
                val examples = File(root, "examples")
                fun pair(id: String): Ticket {
                    val ticket = wire.decodeFromString<Ticket>(File(inbox, "$id.json").readText())
                    val brief = File(inbox, "$id.md").readText()
                    assertEquals(id, ticket.task_id)
                    for (value in listOf(id, ticket.source, ticket.conversation, ticket.reason) +
                        ticket.merged_messages + ticket.attachments + ticket.trace) {
                        assertTrue("Missing in $id.md: $value", brief.contains(value))
                    }
                    if (ticket.error.isNotBlank()) assertTrue(brief.contains(ticket.error))
                    return ticket
                }
                fun submitFile(sample: String, name: String): String {
                    val file = File(app.getExternalFilesDir(null), "drop/$name")
                    File(examples, sample).copyTo(file)
                    // Deliver the same event as FileObserver. Native watchers may also deliver it.
                    val dedup = digest("file|$name|${file.lastModified()}|${file.length()}")
                    runtime.accept(Event(dedup = dedup, packageName = "dev.steward.drop", conversation = name,
                        text = name, timestamp = System.currentTimeMillis(), key = name, kind = "FILE"))
                    return dedup
                }
                File(examples, "quotes-old.xlsx").copyTo(File(inbox, "files/quotes-old.xlsx"))
                for (skillId in listOf("extract_invoice_to_pc", "compare_excel")) {
                    val skill = File(examples, "$skillId.json").readText().replace("\"enabled\": false", "\"enabled\": true")
                    File(folder, "skills/$skillId.json").writeText(skill)
                }
                File(root, "examples/cmd_demo.json").copyTo(File(folder, "outbox/cmd_demo.json"))
                // Wait for both hot reload callbacks to complete, not just the SQLite inserts.
                val status = Request.Builder().url("http://127.0.0.1:8788/health")
                    .header("Authorization", "Bearer $token").build()
                val http = client().newBuilder().proxy(Proxy.NO_PROXY).build()
                until {
                    db.skills().size == 2 && db.duplicate("cmd:cmd_demo")?.state == "PARKED" &&
                        http.newCall(status).execute().use { response ->
                            val health = wire.parseToJsonElement(response.body!!.string()).jsonObject
                            assertEquals("0.4.0", health.str("version"))
                            health["deliveries"]!!.jsonObject["sent"]?.jsonPrimitive?.int == 3
                        }
                }
                val draftId = db.duplicate("cmd:cmd_demo")!!.batch
                until { File(inbox, "$draftId.md").isFile }
                val draft = pair(draftId)
                assertEquals("MANUAL", draft.reason)
                assertTrue(draft.error.isNotBlank())
                assertEquals("cmd_demo", draft.context["cmd_id"]!!.jsonPrimitive.content)
                val name = "发票_测试.txt"
                val invoiceKey = submitFile("invoice.txt", name)
                val results = File(folder, "inbox/results")
                until { results.listFiles()?.any { it.name.endsWith(".invoice.json") } == true }
                val result = results.listFiles()!!.single { it.name.endsWith(".invoice.json") }.readText()
                assertTrue(result.contains("135.00"))
                until { db.transfers().isEmpty() }
                assertEquals("NEEDS_PC_FILE", pair(db.duplicate(invoiceKey)!!.batch).reason)
                assertEquals(1, File(folder, "inbox/files").listFiles()!!.count { it.name.endsWith(name) })

                val quoteKey = submitFile("quotes-new.xlsx", "quotes-new.xlsx")
                val out = File(folder, "outbox/files")
                until { out.listFiles()?.any { it.name.startsWith("diff_") && it.extension == "xlsx" } == true }
                until { db.transfers().isEmpty() }
                val quote = pair(db.duplicate(quoteKey)!!.batch)
                assertEquals("/tools/compare_excel", quote.context["rpc"]!!.jsonPrimitive.content)
                assertEquals("inbox/files/quotes-old.xlsx", quote.context["rpc_files"]!!.jsonArray.single().jsonPrimitive.content)
                assertTrue(quote.attachments.single().endsWith("quotes-new.xlsx"))
                val report = out.listFiles()!!.single { it.name.startsWith("diff_${quote.task_id}_") && it.extension == "xlsx" }
                ZipFile(report).use { zip ->
                    val sheet = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().use { it.readText() }
                    // The bridge writes inline string cells, including the original and revised prices.
                    val cells = Regex("<t>([^<]*)</t>").findAll(sheet).map { it.groupValues[1] }.toList()
                    assertEquals(listOf("C2", "120", "135", "C4", "88", "72"), cells.drop(3))
                }

                // Unknown but well-formed routes leave a human-readable ticket and diagnostic.
                val missing = Skill("unknown_tool", Trigger("FILE", listOf("test-unregistered.txt")),
                    listOf(Step("upload_to_pc"), Step("pc_rpc", endpoint = "/tools/unregistered_1")))
                File(folder, "skills/unknown_tool.json").writeText(wire.encodeToString(missing))
                until {
                    db.skills().size == 3 && http.newCall(status).execute().use { response ->
                        wire.parseToJsonElement(response.body!!.string()).jsonObject["deliveries"]!!
                            .jsonObject["sent"]?.jsonPrimitive?.int == 4
                    }
                }
                val failedKey = submitFile("invoice.txt", "test-unregistered.txt")
                until { db.duplicate(failedKey)?.state == "PARKED" && db.transfers().isEmpty() }
                val failed = checkNotNull(db.duplicate(failedKey))
                assertTrue(failed.note.contains("HTTP 404"))
                assertEquals("/tools/unregistered_1", pair(failed.batch).context["rpc"]!!.jsonPrimitive.content)
                val diagnostic = results.listFiles()!!.single { it.name.startsWith("${failed.batch}.error.") }
                assertEquals(404, wire.parseToJsonElement(diagnostic.readText()).jsonObject["http_status"]!!.jsonPrimitive.int)
                runtime.sync()
                assertTrue(db.transfers().isEmpty())

                // Real outbox watcher, phone command ingress, agent loop, durable transfer and
                // PC JSON/Markdown pair. Only the model response is mocked, on loopback.
                val original = "调研关于登录密码、验证码设计的公开文章，不需要任何验证码。\n只整理公开资料。"
                val summary = "已整理关于登录密码与验证码设计的公开文章。\n没有执行登录操作。"
                val command = Command("cmd_report", "com.example.im", "资料调研",
                    strategy = "AGENT_TASK", reply_text = original, auto_execute = true)
                model.enqueue(call("read_ui", buildJsonObject { put("package_name", command.target_app) }))
                model.enqueue(call("see_screen"))
                model.enqueue(call("finish", buildJsonObject { put("summary", summary) }))
                File(folder, "outbox/${command.cmd_id}.json").writeText(wire.encodeToString(command))
                until {
                    val row = db.duplicate("cmd:${command.cmd_id}")
                    row != null && row.state in setOf("DONE", "PARKED") && db.transfers().isEmpty()
                }
                val completed = checkNotNull(db.duplicate("cmd:${command.cmd_id}"))
                assertEquals(completed.note, "DONE", completed.state)
                assertEquals(3, model.requestCount)
                val request = checkNotNull(model.takeRequest(1, TimeUnit.SECONDS))
                val payload = wire.parseToJsonElement(request.body.readUtf8()).jsonObject
                val user = payload.getValue("messages").jsonArray.single { it.jsonObject.str("role") == "user" }
                val input = wire.parseToJsonElement(user.jsonObject.str("content")).jsonObject
                assertEquals("COMMAND", input.str("event_kind"))
                assertEquals(original, input.getValue("incoming").jsonArray.single().jsonPrimitive.content)
                val beforeImage = checkNotNull(model.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
                assertFalse(beforeImage.contains("data:image"))
                val afterImage = checkNotNull(model.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
                assertTrue(afterImage.contains("data:image/jpeg;base64,$encoded"))
                assertTrue(afterImage.contains("private-model-transcript"))
                val resultTicket = pair(completed.batch)
                assertEquals("REPORT", resultTicket.reason)
                assertEquals("", resultTicket.error)
                assertEquals(listOf(original), resultTicket.merged_messages)
                assertEquals(summary, resultTicket.suggested_action)
                assertEquals(command.cmd_id, resultTicket.context.str("cmd_id"))
                assertEquals("AGENT_TASK", resultTicket.context.str("strategy"))
                val brief = File(inbox, "${completed.batch}.md").readText()
                assertTrue(brief.startsWith("# 任务汇报 "))
                assertTrue(brief.contains(summary))
                assertFalse(brief.contains("挂起原因"))
                assertFalse(brief.contains("请由机主主动处理"))
                val material = completed.note + completed.text + brief + File(inbox, "${completed.batch}.json").readText()
                for (secret in listOf(apiKey, token, "private-model-transcript", "data:image", encoded)) {
                    assertFalse("Private content in report", material.contains(secret))
                }

                suspend fun scheduledRoundTrip() {
                    // The real bridge forwards the scheduled envelope. A fake alarm captures the rule,
                    // so this test can deliver duplicate due callbacks without waiting for a real clock.
                    val due = System.currentTimeMillis() - 100L
                    val scheduled = Command("cmd_scheduled_report", command.target_app, "定时调研",
                        strategy = "AGENT_TASK", reply_text = "整理本次定时调研结果", auto_execute = true,
                        max_episodes = 2, allow_wait = true,
                        schedule = Schedule(kind = "ONCE", run_at_epoch_ms = due, schedule_id = "paired_once"))
                    val body = wire.encodeToString(scheduled)
                    val ruleId = "rule_${scheduled.ruleId}"
                    val tick = "tick:$ruleId:$due"
                    File(folder, "outbox/${scheduled.cmd_id}.json").writeText(body)
                    until { armed[ruleId] != null && db.duplicate("cmd:${scheduled.cmd_id}")?.state == "SCHEDULED" }
                    val rule = checkNotNull(armed[ruleId])
                    assertEquals(ruleId, rule.taskId)
                    assertEquals(due, rule.wakeAtMs)
                    assertEquals("ONCE", rule.scheduleKind)
                    assertEquals(2, rule.maxEpisodes)
                    assertEquals(scheduled, wire.decodeFromString<Command>(rule.scheduleSpec))
                    assertEquals(ruleId, db.duplicate("cmd:${scheduled.cmd_id}")!!.batch)
                    assertNull(db.duplicate(tick))
                    assertEquals(3, model.requestCount)

                    // Simulate a lost delivery ACK by replaying the exact same POST at phone ingress.
                    val retry = Request.Builder().url("http://127.0.0.1:8787/outbox")
                        .header("Authorization", "Bearer $token").post(body.toRequestBody(jsonType)).build()
                    http.newCall(retry).execute().use { assertEquals(202, it.code) }
                    assertEquals(rule, db.runById(ruleId))
                    assertEquals(listOf(rule), armed.values.toList())
                    assertEquals(1, db.eventsForBatch(ruleId).size)
                    assertNull(db.duplicate(tick))

                    val resultText = "定时调研已完成，仅执行一次。"
                    model.enqueue(call("finish", buildJsonObject { put("summary", resultText) }))
                    repeat(2) { runtime.onDue(rule.taskId, rule.wakeAtMs) }
                    until { db.duplicate(tick)?.state in setOf("PENDING_SYNC", "DONE", "PARKED") }
                    until { db.duplicate(tick)?.state in setOf("DONE", "PARKED") && db.transfers().isEmpty() }
                    val occurrence = checkNotNull(db.duplicate(tick))
                    assertEquals(occurrence.note, "DONE", occurrence.state)
                    // A fast loopback ACK can precede the first query. Only the PENDING_SYNC → DONE
                    // transaction appends this confirmation to the original pending report note.
                    assertTrue(occurrence.note.contains("报告待上传电脑"))
                    assertTrue(occurrence.note.contains("电脑已确认收到"))
                    assertNotEquals(ruleId, occurrence.batch)
                    assertNotEquals(completed.batch, occurrence.batch)
                    assertEquals("DONE", db.runById(ruleId)?.status)
                    assertEquals(listOf(occurrence), db.eventsForBatch(occurrence.batch))
                    assertEquals(4, model.requestCount)
                    val sent = wire.parseToJsonElement(checkNotNull(model.takeRequest(1, TimeUnit.SECONDS))
                        .body.readUtf8()).jsonObject
                    val task = wire.parseToJsonElement(sent.getValue("messages").jsonArray[1].jsonObject.str("content")).jsonObject
                    assertEquals(2, task.number("max_episodes"))
                    assertEquals(scheduled.reply_text, task.getValue("incoming").jsonArray.single().jsonPrimitive.content)
                    val ticket = pair(occurrence.batch)
                    assertEquals("REPORT", ticket.reason)
                    assertEquals(resultText, ticket.suggested_action)
                    assertEquals(listOf(scheduled.reply_text), ticket.merged_messages)
                    assertEquals(scheduled.cmd_id, ticket.context.str("cmd_id"))
                    assertEquals(scheduled.ruleId, ticket.context.str("schedule_id"))
                    assertEquals("ONCE", ticket.context.str("schedule_kind"))
                    assertEquals("DONE", ticket.context.str("status"))
                    assertEquals(1, ticket.context.number("episode"))
                    assertEquals(2, ticket.context.number("max_episodes"))
                    assertEquals(1, ticket.context.number("total_steps"))
                    val markdown = File(inbox, "${occurrence.batch}.md").readText()
                    assertTrue(markdown.startsWith("# 任务汇报 `${occurrence.batch}`"))
                    assertTrue(markdown.contains("## 执行进度"))
                    assertTrue(markdown.contains("执行阶段  1 / 2"))
                    assertTrue(markdown.contains("累计步数  1"))
                    assertTrue(markdown.contains("定时任务 ID  ${scheduled.ruleId}"))
                    assertTrue(markdown.contains(resultText))
                }
                scheduledRoundTrip()
            }
        } catch (e: Throwable) {
            throw AssertionError("PC output: " + File(folder, "pc.log").readText().takeLast(1200) +
                "\nPhone: " + StewardService.info.value + "\n" +
                runBlocking(Dispatchers.IO) { db.transfers().map { it.error }.toString() }, e)
        } finally {
            runtime.stop()
            child.destroy()
            if (!child.waitFor(5, TimeUnit.SECONDS)) child.destroyForcibly().waitFor()
            model.shutdown()
            folder.deleteRecursively()
        }
    }
}
