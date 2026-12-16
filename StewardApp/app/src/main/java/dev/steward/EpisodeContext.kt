package dev.steward

import kotlinx.serialization.json.*

internal const val MAX_AGENT_STEPS = 16
internal const val DEFAULT_COMMAND_EPISODES = 3
internal const val MAX_EPISODES = 5
internal const val EPISODE_CHAR_LIMIT = 28_000
internal const val EPISODE_SUMMARY_LIMIT = 600
private const val PAGE_HISTORY = 3
private val pageIdentity = Regex("""\[Page] ([A-Za-z0-9_.]+ / [A-Za-z0-9_.$]+)(?=\s|$)""")

/** Keep the receipt and page identity, never a stale node number or old DOM. */
internal fun receiptTitle(text: String): String {
    val status = text.substringBefore("[Page]").lineSequence().first().trim().take(100)
    val page = text.substringAfter("[Page]", "").lineSequence().first()
        .substringBefore(" (display=").trim().take(150)
    return listOf(page, status).filter(String::isNotEmpty).joinToString(" · ")
}

/** Only static result categories and the package/activity are safe across process death.
 * A node's text, an exception message and a screenshot never become a recovery instruction. */
internal fun checkpointReceipt(name: String, result: Observation): String {
    val status = when (result.state) {
        "replied" -> "通知回复已提交，勿重发"
        "no-remote-input" -> "无直回句柄，未发送"
        "pending-verification" -> "结果待核对，勿重发"
        "ui-unavailable", "read-required", "vision-unavailable", "vision-protected", "vision-detail" -> "未执行"
        else -> when {
            name == "read_ui" -> "已读取页面"
            name == "see_screen" -> "已请求画面"
            name == "launch_app" -> "已核对窗口"
            result.text.startsWith("页面已变化，本次动作未执行") -> "页面已变化，未执行"
            else -> "动作已提交，核对后继续"
        }
    }
    val page = pageIdentity.find(result.text)?.groupValues?.get(1)?.take(150)
    return if (page == null) status else "$page · $status"
}

internal fun restoredSteps(run: TaskRun, options: Options): List<String> {
    if (run.episodeTraceJson.isBlank()) return emptyList()
    return try {
        val steps = wire.parseToJsonElement(run.episodeTraceJson).jsonArray
        require(steps.size <= run.episodeSteps)
        steps.map {
            val item = it.jsonPrimitive
            require(item.isString && item.content.length <= 512)
            Guard.scrub(item.content, options)
        }
    } catch (_: Exception) {
        throw Park("INTERRUPTED", "上次执行记录不完整，请机主核对")
    }
}

/** Change only closed tool receipts. All assistant fields and every call ID stay intact. */
internal fun foldOldPages(transcript: MutableList<JsonObject>) {
    var pages = 0
    for (i in transcript.indices.reversed()) {
        val message = transcript[i]
        if (message.str("role") != "tool") continue
        val text = message.str("content")
        if (!text.contains("[Page]") || ++pages <= PAGE_HISTORY) continue
        val folded = "[历史页面已折叠] " + receiptTitle(text)
        transcript[i] = JsonObject(message + ("content" to JsonPrimitive(folded.trimEnd())))
    }
}

/** Count serialized text, including reasoning and tool arguments. A JPEG is budgeted by
 * IMAGE_HISTORY instead: counting its base64 would discard it before the model saw it. */
internal fun exceedsEpisodeLimit(transcript: List<JsonObject>): Boolean {
    var chars = 2 + (transcript.size - 1).coerceAtLeast(0) // [] and separators
    for (message in transcript) {
        val blocks = message["content"] as? JsonArray
        val text = if (blocks != null && message.str("role") == "user") {
            val retained = blocks.filterNot { it.jsonObject.str("type") == "image_url" }
            JsonObject(message + ("content" to JsonArray(retained)))
        } else message
        chars += text.toString().length
        if (chars > EPISODE_CHAR_LIMIT) return true
    }
    return false
}

/** The original event is immutable. Rebuild only its first user message from the checkpoint. */
internal fun episodePayload(
    task: JsonObject, session: AgentSession, options: Options, resumedSteps: List<String> = emptyList(),
    includeVerifiedPage: Boolean = true
): JsonObject = buildJsonObject {
    val run = session.run
    task.forEach { (key, value) -> put(key, value) }
    if (task["event_kind"]?.jsonPrimitive?.content == "NOTIFICATION" && session.recentConversation.isNotEmpty())
        put("recent_conversation", session.recentConversation)
    if (session.facts.isNotEmpty()) put("memory_facts", session.facts)
    if (session.recentActions.isNotEmpty()) put("recent_actions", session.recentActions)
    put("episode", run.episode)
    put("max_episodes", run.maxEpisodes)
    put("total_steps", run.totalSteps)
    put("episode_steps", run.episodeSteps)
    if (run.planJson.isNotBlank() || run.scratchpad.isNotBlank()) putJsonObject("working_memory") {
        put("plan", Guard.scrub(run.planJson, options).take(2_000))
        put("notes", Guard.scrub(run.scratchpad, options).take(2_000))
    }
    if (run.episodeSummary.isNotBlank())
        put("episode_summary", Guard.scrub(run.episodeSummary, options).take(EPISODE_SUMMARY_LIMIT))
    if (run.repliedNotification) put("replied_notification", true)
    if (run.wakeEvent.isNotBlank()) put("wakeup_event", Guard.scrub(run.wakeEvent, options))
    if (run.wakeInstruction.isNotBlank()) put("resume_instruction", Guard.scrub(run.wakeInstruction, options).take(2_000))
    if (includeVerifiedPage && session.verifiedPage.isNotBlank())
        put("verified_page", Guard.scrub(session.verifiedPage, options))
    if (run.pendingAction) put("pending_verification", "上一步结果未确认，请先读取页面，禁止重复提交。")
    if (resumedSteps.isNotEmpty()) {
        putJsonArray("resumed_steps") { resumedSteps.takeLast(6).forEach { add(it) } }
        put("resume_notice", "任务从检查点恢复。请先核对页面，已提交的动作不得重复执行。")
    }
}
