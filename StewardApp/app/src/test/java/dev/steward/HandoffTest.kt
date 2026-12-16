package dev.steward

import androidx.room.Room
import dev.steward.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class HandoffTest {
    private val pkg = "com.example.im"
    private val opts = Options(packages = setOf(pkg), apiKey = "test-model-secret", token = "test-pairing-token")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: StewardDb
    private lateinit var db: Ledger
    private lateinit var box: Mailbox
    private lateinit var handoff: Handoff
    private var seq = 0L

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(app, StewardDb::class.java).build()
        db = database.ledger()
        // No configured peer, so the actual mailbox only packs local pending data.
        box = Mailbox(app, opts, db, scope)
        handoff = Handoff(db, box, opts)
    }

    @After fun close() {
        scope.cancel()
        box.close()
        database.close()
    }

    private suspend fun add(text: String, room: String = "room-A", title: String = "小张",
                            kind: String = "NOTIFICATION", source: String = pkg): Signal {
        seq++
        val row = Event(dedup = "id-$seq", packageName = source, conversation = title, text = text,
            timestamp = 1_800_000_000_000L + seq, key = room, kind = kind)
        return row.copy(id = db.insert(row)).signal()
    }

    @Test fun handoffUsesUntruncatedConversationHistoryAndOnlyTheRightNotificationKey() = runBlocking(Dispatchers.IO) {
        val earlier = (1..35).map { add("第 ${it} 条历史消息") }
        db.recordReply(earlier.last(), "已回复的文字", "通知直回")
        add("相同标题另一通知", room = "room-B")
        add("不同标题", title = "另一个人")
        add("其他应用", source = "com.example.other")
        val batch = (1..29).map { add("新消息 $it " + "字".repeat(1200)) }
        add("同一会话的后到消息")
        val parked = handoff.prepare(batch, "ticket_history", "PARKED_STALL", "没有进展", TaskTrace())
        val ticket = wire.decodeFromString<Ticket>(parked.ticket)
        assertEquals(36, ticket.history.size)
        assertEquals(earlier.map { HistoryLine("user", it.text, it.timestamp) }, ticket.history.dropLast(1))
        assertEquals("assistant", ticket.history.last().role)
        assertEquals("已回复的文字", ticket.history.last().text)
        assertEquals(batch.map { it.text }, ticket.merged_messages)
        assertEquals(batch.map { it.id }, ticket.context.getValue("event_ids").jsonArray.map { it.jsonPrimitive.long })
        assertEquals(batch.map { it.timestamp }, ticket.context.getValue("timestamps_ms").jsonArray.map { it.jsonPrimitive.long })
        assertEquals("没有进展", ticket.error)
    }

    @Test fun sensitiveTextAndKeysAreRedactedAcrossHistoryBatchUiTraceAndDiagnostic() = runBlocking(Dispatchers.IO) {
        add("历史验证码 384276")
        add("配置 ${opts.apiKey}")
        val batch = listOf(add("正常的付款提醒"), add("OTP 769512"), add("配对 ${opts.token}"))
        val trace = TaskTrace().apply {
            steps += "读取 ${opts.apiKey}"
            steps += "人脸验证 158349"
            screen = "[#1] 订单详情\n[#2] 验证码 501936\n[#3] ${opts.token}"
        }
        val item = handoff.prepare(batch, "ticket_guard", "PARKED_VERIFY", "失败 ${opts.apiKey} ${opts.token}", trace)
        for (secret in listOf("384276", "769512", "158349", "501936", opts.token, opts.apiKey)) {
            assertFalse("Sensitive data in ticket", item.ticket.contains(secret))
        }
        val task = wire.decodeFromString<Ticket>(item.ticket)
        assertEquals("正常的付款提醒", task.merged_messages.first())
        assertTrue(task.context.getValue("last_ui").jsonPrimitive.content.contains("订单详情"))
        assertEquals(2, task.trace.size)
        assertEquals(2, task.history.size)
        assertTrue(task.error.contains("失败"))
    }

    @Test fun ambiguousCommandPreservesAttachmentReferencesWithoutMixingNamesakes() = runBlocking(Dispatchers.IO) {
        add("第一个人")
        add("第二个人", room = "room-B")
        val cmd = Command("cmd_7", pkg, "小张", reply_text = "这里是草稿", attachments = listOf("outbox/files/报价单.xlsx"))
        val event = add(wire.encodeToString(cmd), room = cmd.cmd_id, kind = "COMMAND")
        val item = handoff.prepare(listOf(event), "ticket_cmd", "MANUAL", "待处理", TaskTrace())
        val ticket = wire.decodeFromString<Ticket>(item.ticket)
        assertTrue(ticket.history.isEmpty())
        assertTrue(ticket.context.containsKey("history_note"))
        assertEquals(cmd.cmd_id, ticket.context.getValue("cmd_id").jsonPrimitive.content)
        assertEquals(listOf(cmd.reply_text), ticket.merged_messages)
        assertEquals(cmd.attachments, ticket.command_attachments)
    }

    @Test fun ownerInstructionsAndReportKeepTopicWordsInFullAndCompactHandoffs() = runBlocking(Dispatchers.IO) {
        val original = "调研关于登录密码、验证码设计的公开文章，不需要任何验证码。\n只整理公开资料。"
        val summary = "已整理两篇讨论登录密码与验证码设计的文章。\n没有执行登录操作。"
        for (strategy in listOf("AGENT_TASK", "REMOTE_INPUT_OR_UI")) {
            val cmd = Command("cmd_$strategy", pkg, "小张", strategy, original, auto_execute = strategy == "AGENT_TASK")
            val row = add(wire.encodeToString(cmd), room = cmd.cmd_id, kind = "COMMAND")
            val reason = if (cmd.auto_execute) "REPORT" else "MANUAL"
            val hint = if (cmd.auto_execute) summary else "等待机主处理"
            val full = handoff.prepare(listOf(row), "t_$strategy", reason, hint, TaskTrace())
            val ticket = wire.decodeFromString<Ticket>(full.ticket)
            assertEquals(listOf(original), ticket.merged_messages)
            assertEquals(hint, ticket.suggested_action)
            assertEquals(if (cmd.auto_execute) "" else hint, ticket.error)
            assertEquals(strategy, ticket.context.str("strategy"))
            assertEquals(cmd.auto_execute, ticket.context.getValue("auto_execute").jsonPrimitive.boolean)
            if (strategy == "AGENT_TASK") {
                val request = "有关验证码设计的资料需机主核对来源"
                val pending = handoff.prepare(listOf(row), "t_park", "NEEDS_PC", request, TaskTrace())
                val parked = wire.decodeFromString<Ticket>(pending.ticket)
                assertEquals(listOf(original), parked.merged_messages)
                assertEquals(request, parked.error)
            }

            val fallback = handoff.compact(listOf(row), "t_compact", "MANUAL", "待处理", "IOException")
            val compact = wire.decodeFromString<Ticket>(fallback.ticket)
            assertEquals(listOf(original), compact.merged_messages)
            assertEquals(cmd.cmd_id, compact.context.str("cmd_id"))
            assertTrue(compact.context.getValue("incomplete").jsonPrimitive.boolean)
        }
    }

    @Test fun commandAndSummaryRedactActualSecretsAndImagesWithoutDroppingUsefulText() = runBlocking(Dispatchers.IO) {
        val image = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA"
        val secrets = "验证码：481762，登录密码：P4ssTest!，${opts.token}，${opts.apiKey}，$image"
        val cmd = Command("cmd_secure", pkg, "小张", "AGENT_TASK", "调研公开指南。$secrets",
            attachments = listOf("outbox/files/${opts.apiKey}.txt"), auto_execute = true)
        add("历史验证码 500322")
        val event = add(wire.encodeToString(cmd), room = cmd.cmd_id, kind = "COMMAND")
        val trace = TaskTrace().apply {
            steps += "读取 $image"
            screen = "条目一\nOTP 451922\n$image"
            observations += "条目二\n${opts.token}\n$image"
        }
        val full = handoff.prepare(listOf(event), "t_secure", "REPORT", "只阅读了公开指南。$secrets", trace)
        val compact = handoff.compact(listOf(event), "t_compact", "MANUAL", secrets, "IOException")
        for (transfer in listOf(full, compact)) {
            for (secret in listOf("481762", "P4ssTest", "500322", "451922", opts.token, opts.apiKey,
                    "data:image", "iVBORw0KGgo")) {
                assertFalse("Ticket contains private content", transfer.ticket.contains(secret))
            }
            val ticket = wire.decodeFromString<Ticket>(transfer.ticket)
            assertTrue(ticket.merged_messages.single().contains("调研公开指南"))
        }
        val report = wire.decodeFromString<Ticket>(full.ticket)
        assertTrue(report.suggested_action.contains("只阅读了公开指南"))
        assertTrue(report.error.isEmpty())
        assertTrue(report.context.str("last_ui").contains("条目一"))
        assertTrue(report.context.getValue("tool_observations").toString().contains("条目二"))
    }

    @Test fun revokedOrUnreadableCommandNeverFallsBackToRawEnvelope() = runBlocking(Dispatchers.IO) {
        val cmd = Command("cmd_revoked", "com.example.other", "小张", "AGENT_TASK", "禁止同步的原文")
        val revoked = add(wire.encodeToString(cmd), kind = "COMMAND", source = cmd.target_app)
        val invalid = add("{\"reply_text\":\"禁止同步的原文\"", kind = "COMMAND")
        for (row in listOf(revoked, invalid)) {
            val full = handoff.prepare(listOf(row), "t_broken", "DISABLED", "无法执行", TaskTrace())
            val fallback = handoff.compact(listOf(row), "t_compact", "DISABLED", "无法执行", "IOException")
            for (transfer in listOf(full, fallback)) {
                assertFalse(transfer.ticket.contains("禁止同步的原文"))
                assertFalse(transfer.ticket.contains(cmd.cmd_id))
                assertFalse(transfer.ticket.contains("reply_text"))
            }
        }
    }

    @Test fun privateRpcReferenceIsNeitherEmittedNorRewrittenToAnotherTarget() = runBlocking(Dispatchers.IO) {
        val event = add("核对报价")
        val rpc = Step("pc_rpc", endpoint = "/tools/compare_excel",
            attachments = listOf("inbox/files/${opts.token}.xlsx"))
        val item = handoff.prepare(listOf(event), "t_private", "NEEDS_PC_FILE", "核对报价", TaskTrace(), rpc = rpc)
        assertFalse(item.ticket.contains(opts.token))
        val ticket = wire.decodeFromString<Ticket>(item.ticket)
        assertEquals("ATTACHMENT_ERROR", ticket.reason)
        assertFalse(ticket.context.containsKey("rpc"))
        assertFalse(ticket.context.containsKey("rpc_files"))
    }

    @Test fun packedContextSpillsOnlyAbove512KiBAndReconstructsOriginalUtf8WithoutTruncation() = runBlocking(Dispatchers.IO) {
        val template = Ticket("ticket_overflow", pkg, "客户", "MANUAL", listOf("另附完整记录"),
            listOf("inbox/files/原件.txt"), "检查", 1_800_000_000L, listOf(HistoryLine("user", "", 42)))
        val limit = 512 * 1024
        val padding = limit - wire.encodeToString(template).toByteArray().size
        val exact = template.copy(history = listOf(HistoryLine("user", "a".repeat(padding), 42)))
        val inline = box.pack(exact, null, null)
        assertEquals(limit, inline.ticket.toByteArray().size)
        assertEquals(exact, wire.decodeFromString<Ticket>(inline.ticket))
        val extended = exact.copy(history = exact.history + HistoryLine("assistant", "完整记录，含中文及 👋", 43))
        val packed = box.pack(extended, "ticket_overflow", "原件.txt")
        assertTrue(packed.ticket.toByteArray().size < limit)
        db.queue(packed)
        val brief = wire.decodeFromString<Ticket>(db.transfers().single().ticket)
        assertEquals("ticket_overflow", packed.localFile)
        assertEquals("原件.txt", packed.remoteName)
        val parts = brief.context.getValue("context_parts").jsonArray.map { it.jsonPrimitive.content }
        assertTrue(parts.isNotEmpty())
        assertEquals(template.attachments + parts, brief.attachments)
        val pending = File(RuntimeEnvironment.getApplication().filesDir, "pending")
        val rebuilt = ByteArrayOutputStream()
        for (path in parts) {
            assertTrue(path.startsWith("inbox/files/ticket_overflow.context.json"))
            val part = File(pending, path.substringAfterLast('/'))
            try { part.inputStream().use { it.copyTo(rebuilt) } } finally { part.delete() }
        }
        assertArrayEquals(wire.encodeToString(extended).toByteArray(), rebuilt.toByteArray())
        assertEquals(extended, wire.decodeFromString<Ticket>(rebuilt.toByteArray().decodeToString()))
    }

    @Test fun displaySelectionUsesTheActiveScreenAndRejectsStaleExplicitIds() {
        var screen = 19
        val http = client()
        try {
            val routes = Routes(db, NonBlockingLaneScheduler(scope), DecisionEngine(http, opts), active = { screen })
            val defaults = listOf(Step("launch"), Step("click", label = "确认"))
            val pinned = listOf(Step("launch", display_id = 19))
            assertEquals(19, routes.displayFor(defaults))
            assertEquals(19, routes.displayFor(pinned))
            screen = 20
            assertEquals(20, routes.displayFor(defaults))
            assertEquals("DISPLAY_CHANGED", assertThrows(Park::class.java) { routes.displayFor(pinned) }.reason)
            screen = 0
            assertEquals(0, routes.displayFor(defaults))
            assertEquals("DISPLAY_CHANGED", assertThrows(Park::class.java) { routes.displayFor(pinned) }.reason)
        } finally {
            http.dispatcher.cancelAll()
            http.connectionPool.evictAll()
        }
    }
}
