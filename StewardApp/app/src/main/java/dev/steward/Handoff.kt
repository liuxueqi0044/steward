package dev.steward

import dev.steward.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Materialize a self-contained, immutable handoff before committing its delivery row. */
internal class Handoff(private val db: Ledger, private val box: Mailbox, private val opts: Options) {
    // Only decoded owner instructions and the agent's summary can discuss verification
    // without losing the entire text. Keep the stricter rule for notifications and UI data.
    private fun redact(text: String) = Guard.scrub(text, opts)

    private fun scrub(text: String): String {
        if (Guard.sensitive(text)) return "[验证信息已过滤]"
        return redact(text)
    }

    private fun ownerCommand(row: Signal): Command? =
        if (row.kind == "COMMAND" && opts.accepts(row.packageName))
            runCatching { wire.decodeFromString<Command>(row.text) }.getOrNull()
        else null

    private fun messages(rows: List<Signal>, command: Command?): List<String> = when {
        command != null -> listOf(redact(command.reply_text))
        rows.first().kind == "COMMAND" -> listOf("[指令无法解析]")
        else -> rows.map { scrub(it.text) }
    }

    private fun safeDetail(command: Command?, reason: String, hint: String): String =
        if (command?.strategy == "AGENT_TASK" && (reason == "REPORT" || reason == "NEEDS_PC"))
            redact(hint)
        else scrub(hint)

    private fun JsonObjectBuilder.commandDetails(command: Command?) {
        if (command == null) return
        put("cmd_id", redact(command.cmd_id))
        put("strategy", redact(command.strategy))
        put("auto_execute", command.auto_execute)
        if (command.schedule != null) {
            put("schedule_id", redact(command.ruleId))
            put("schedule_kind", command.schedule.kind.orEmpty())
        }
    }

    fun compact(rows: List<Signal>, id: String, reason: String, hint: String, failure: String): Transfer {
        val row = rows.first()
        val permitted = row.kind == "FILE" || opts.accepts(row.packageName)
        val command = ownerCommand(row)
        val task = Ticket(id, redact(row.packageName), if (permitted) scrub(row.conversation).take(250) else "[已停用]",
            reason, if (permitted) messages(rows.take(20), command).map { it.take(2000) } else emptyList(), emptyList(),
            "生成完整快照失败，原始事件仍保存在手机。", System.currentTimeMillis() / 1000,
            error = scrub(failure) + " · " +
                (if (permitted) safeDetail(command, reason, hint).take(1000) else "目标应用已停用"),
            context = buildJsonObject {
                put("incomplete", true)
                put("event_count", rows.size)
                put("kind", row.kind)
                commandDetails(command)
            })
        return Transfer(id, wire.encodeToString(task))
    }

    suspend fun prepare(
        rows: List<Signal>, id: String, reason: String, hint: String, trace: TaskTrace,
        upload: Boolean = false, rpc: Step? = null
    ): Transfer {
        val first = rows.first()
        val isFile = first.kind == "FILE"
        val permitted = isFile || opts.accepts(first.packageName)
        val command = ownerCommand(first)
        val detail = if (permitted) safeDetail(command, reason, hint) else "目标应用已停用，内容不再同步"
        val prior = if (!permitted || first.kind !in setOf("NOTIFICATION", "COMMAND")) emptyList()
        else db.conversation(first.packageName, first.conversation,
            first.key.takeIf { first.kind == "NOTIFICATION" }, first.id).asReversed()
        // A command contains a title but no Android notification identity. Never conflate namesakes.
        val namesakes = first.kind == "COMMAND" &&
            prior.filter { it.kind == "NOTIFICATION" }.map { it.key }.distinct().size > 1
        val history = if (namesakes) emptyList() else prior.map {
            HistoryLine(if (it.kind == "SENT") "assistant" else "user", scrub(it.text), it.timestamp)
        }
        val body = if (permitted) messages(rows, command) else listOf("[授权已撤销]")
        var local: String? = null
        var remote: String? = null
        var stageError: String? = null
        if (isFile && upload) {
            try {
                local = box.stage(first.key, id)
                remote = id.take(14) + "_" + redact(first.key).takeLast(100)
            } catch (e: Exception) {
                stageError = "附件快照失败，原文件可能已移动或超过 32 MiB（${e.javaClass.simpleName}）"
            }
        }
        val media = mutableListOf<String>()
        val missing = mutableListOf<String>()
        if (permitted && first.kind == "NOTIFICATION" && reason != "PARKED_VERIFY") {
            rows.forEach { event ->
                try {
                    if (media.size >= 15) {
                        if (box.media.has(event.id)) missing += "事件 #${event.id} 超出单工单附件数量"
                    } else {
                        box.media.stage(event.id, first.packageName, id)?.let { media += "inbox/files/$it" }
                    }
                } catch (e: Exception) {
                    missing += "事件 #${event.id} 通知附件不可读取或超过 32 MiB（${e.javaClass.simpleName}）"
                }
            }
        }
        if (trace.file != null && reason == "NEEDS_PC" && !upload)
            stageError = "文件已变化或无法读取，未发送未经核对的新版本"
        // Never rewrite a tool target or reference into a different operation.
        if (rpc != null && stageError == null &&
            (rpc.endpoint?.let { redact(it) != it } == true || rpc.attachments.any { redact(it) != it }))
            stageError = "电脑工具路径或附件名包含敏感信息，已停止调用"
        val checkpoint = if (permitted) db.runById(id) else null
        val metadata = buildJsonObject {
            if (checkpoint != null) {
                put("status", if (reason == "REPORT") "DONE" else if (reason.startsWith("WAITING_")) reason else "PARKED")
                put("episode", checkpoint.episode)
                put("max_episodes", checkpoint.maxEpisodes)
                put("total_steps", checkpoint.totalSteps)
                if (checkpoint.episodeSummary.isNotBlank()) put("episode_summary", redact(checkpoint.episodeSummary))
                if (checkpoint.wakeAtMs > 0) put("wake_at_ms", checkpoint.wakeAtMs)
            }
            put("kind", first.kind)
            put("model", redact(opts.model))
            put("reasoning_effort", opts.reasoningEffort)
            trace.file?.let { file ->
                put("file", JsonObject(file.mapValues { (_, v) ->
                    if (v is JsonPrimitive && v.isString) JsonPrimitive(scrub(v.content)) else v
                }))
            }
            put("display_id", StewardService.activeDisplayId())
            putJsonArray("event_ids") { rows.forEach { add(it.id) } }
            putJsonArray("timestamps_ms") { rows.forEach { add(it.timestamp) } }
            if (trace.skill.isNotEmpty()) put("skill_id", redact(trace.skill))
            if (trace.screen.isNotEmpty()) put("last_ui", trace.screen.lineSequence().joinToString("\n", transform = ::scrub))
            if (trace.observations.isNotEmpty()) putJsonArray("tool_observations") {
                trace.observations.forEach { add(it.lineSequence().joinToString("\n", transform = ::scrub)) }
            }
            commandDetails(command)
            if (namesakes) put("history_note", "同名会话无法唯一定位，未附混合历史")
            if (rpc != null && stageError == null) {
                put("rpc", rpc.endpoint)
                putJsonArray("rpc_files") { rpc.attachments.forEach { add(it) } }
            }
            if (media.isNotEmpty()) putJsonArray("notification_files") { media.forEach { add(it) } }
            if (missing.isNotEmpty()) putJsonArray("missing_attachments") { missing.forEach { add(it) } }
            if (stageError != null) put("attachment_error", stageError)
        }
        val task = Ticket(id, redact(first.packageName), if (permitted) scrub(first.conversation) else "[已停用]",
            if (stageError != null) "ATTACHMENT_ERROR" else reason, body,
            listOfNotNull(remote?.let { "inbox/files/$it" }) + media, detail, System.currentTimeMillis() / 1000,
            history, trace.steps.map(::scrub), (listOfNotNull(stageError ?: detail.takeUnless { reason == "NEEDS_PC_FILE" || reason == "REPORT" }) + missing).joinToString("\n"),
            command?.attachments.orEmpty().map(::redact), metadata)
        return box.pack(task, local, remote)
    }
}
