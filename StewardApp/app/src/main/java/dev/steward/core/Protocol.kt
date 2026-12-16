package dev.steward.core

import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

private val identifier = Regex("[A-Za-z0-9_-]{1,96}")
private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")
private val reservedName = Regex("(?i)CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³]")
private const val OUTBOX_FILES = "outbox/files/"
private val rpcPath = Regex("/tools/[A-Za-z0-9_-]{1,96}")
fun validToolPath(value: String?): Boolean = value != null && rpcPath.matches(value)

/** Only a single path component can cross the phone/Windows bridge. */
fun isSafeFileName(name: String): Boolean =
    name.codePointCount(0, name.length) in 1..180 &&
        name == name.trim() && !name.startsWith('.') && !name.endsWith('.') &&
        name.none { it.isISOControl() || it in "<>:\"/\\|?*" } &&
        !reservedName.matches(name.substringBefore('.').trimEnd())

private fun validId(value: String) = identifier.matches(value) && !reservedName.matches(value)
private fun validPackage(value: String) = value.length <= 255 && packageName.matches(value)

@Serializable
data class Schedule(
    val kind: String? = null, val run_at_epoch_ms: Long? = null, val daily_hhmm: String? = null,
    val enabled: Boolean = true, val schedule_id: String? = null
) {
    fun validate() {
        require(kind == null && !enabled || kind == "ONCE" || kind == "DAILY") { "仅支持 ONCE 或 DAILY" }
        require(schedule_id == null || validId(schedule_id)) { "无效的 schedule_id" }
        require(run_at_epoch_ms == null || run_at_epoch_ms in 1..253402300799999L) { "时间戳超出范围" }
        require(daily_hhmm == null || daily_hhmm.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) { "时间应为 HH:mm" }
        if (enabled) require(if (kind == "ONCE") run_at_epoch_ms != null else daily_hhmm != null) { "未指定定时时间" }
    }
}

@Serializable
data class Command(
    val cmd_id: String,
    val target_app: String,
    val conversation: String,
    val strategy: String = "REMOTE_INPUT_OR_UI",
    val reply_text: String = "",
    val attachments: List<String> = emptyList(),
    val auto_execute: Boolean = false,
    val max_episodes: Int = 3,
    val allow_wait: Boolean = false,
    val schedule: Schedule? = null,
    val schedule_id: String? = null,
) {
    val ruleId: String get() = schedule?.schedule_id ?: schedule_id ?: cmd_id
    fun validate() {
        require(max_episodes in 1..5) { "max_episodes 应为 1 至 5" }
        require(validId(cmd_id)) { "无效的 cmd_id" }
        require(validPackage(target_app)) { "无效的 target_app" }
        require(conversation.isNotBlank() && conversation.none { it.isISOControl() }) { "会话名无效" }
        require(strategy in setOf("REMOTE_INPUT_OR_UI", "REMOTE_INPUT", "UI", "AGENT_TASK")) { "不支持的回复策略" }
        require(schedule_id == null || (schedule != null && validId(schedule_id))) { "无效的定时标识" }
        if (schedule != null) {
            schedule.validate()
            require(strategy == "AGENT_TASK") { "定时规则只支持 AGENT_TASK" }
            require(schedule_id == null || schedule.schedule_id == null || schedule_id == schedule.schedule_id)
            if (schedule.enabled) require(auto_execute && reply_text.isNotBlank()) { "定时任务需明确授权和指令" }
        }
        require(schedule?.enabled == false || reply_text.isNotBlank() || attachments.isNotEmpty()) { "回复内容和附件不能同时为空" }
        require(attachments.size <= 16) { "附件不能超过 16 个" }
        require(attachments.all {
            it.startsWith(OUTBOX_FILES) && isSafeFileName(it.removePrefix(OUTBOX_FILES))
        }) { "附件必须为 outbox/files/ 下的单个文件名" }
    }
}

@Serializable
data class HistoryLine(val role: String, val text: String, val timestamp: Long)

@Serializable
data class Ticket(
    val task_id: String,
    val source: String,
    val conversation: String,
    val reason: String,
    val merged_messages: List<String>,
    val attachments: List<String>,
    val suggested_action: String,
    val created_at: Long,
    val history: List<HistoryLine> = emptyList(),
    val trace: List<String> = emptyList(),
    val error: String = "",
    val command_attachments: List<String> = emptyList(),
    val context: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class Skill(
    val skill_id: String,
    val trigger: Trigger,
    val steps: List<Step>,
    val fallback_llm: String? = null,
    val enabled: Boolean = true,
) {
    fun validate() {
        require(validId(skill_id)) { "无效的 skill_id" }
        require(trigger.type in setOf("NOTIFICATION", "FILE", "NOTIFICATION_OR_FILE", "WINDOW")) {
            "不支持的触发事件"
        }
        require(trigger.package_name == null || validPackage(trigger.package_name)) { "无效的触发包名" }
        require(trigger.keywords.isNotEmpty() && trigger.keywords.none { it.isBlank() }) { "关键词不得为空" }
        require(steps.isNotEmpty()) { "技能必须包含执行步骤" }
        steps.forEach { it.validate() }
    }

    fun matches(kind: String, pkg: String, text: String): Boolean {
        if (!enabled || (trigger.package_name != null && trigger.package_name != pkg)) return false
        val accepts = when (trigger.type) {
            "NOTIFICATION_OR_FILE" -> kind == "NOTIFICATION" || kind == "FILE"
            "NOTIFICATION", "FILE", "WINDOW" -> trigger.type == kind
            else -> false
        }
        return accepts && trigger.keywords.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
    }
}

@Serializable
data class Trigger(
    val type: String,
    val keywords: List<String>,
    val package_name: String? = null,
)

@Serializable
data class Step(
    val action: String,
    val text: String? = null,
    val id: Int? = null,
    val dest: String? = null,
    val endpoint: String? = null,
    val uri: String? = null,
    val target_state: String? = null,
    val display_id: Int = 0,
    val x: Int? = null,
    val y: Int? = null,
    val to_x: Int? = null,
    val to_y: Int? = null,
    val label: String? = null,
    val allowed_labels: List<String> = emptyList(),
    val attachments: List<String> = emptyList(),
) {
    fun validate() {
        require(display_id >= 0 && (id == null || id > 0)) { "屏幕或节点编号无效" }
        require(attachments.isEmpty() || (action == "pc_rpc" && attachments.size <= 15 &&
            attachments.all { it.startsWith("inbox/files/") && isSafeFileName(it.removePrefix("inbox/files/")) }))
        when (action) {
            "ignore", "park" -> Unit
            "reply" -> require(!text.isNullOrBlank()) { "reply 需要回复文本" }
            "launch" -> if (uri != null) require(validDeepLink(uri)) { "不支持的启动链接" }
            "click", "type" -> {
                require(!label.isNullOrBlank()) { "click/type 需要精确的节点标签" }
                if (action == "type") require(text != null) { "type 需要输入文本" }
            }
            "navigate" -> {
                require(!target_state.isNullOrBlank()) { "navigate 需要目标页面指纹" }
                if (allowed_labels.isNotEmpty()) {
                    require(!label.isNullOrBlank() && label.length <= 100)
                    require(allowed_labels.size <= 20 && allowed_labels.all { it.isNotBlank() && it.length <= 64 })
                }
            }
            "upload_to_pc" -> require(dest == null || dest == "inbox/files/" || dest == "inbox/invoices/") {
                "不支持的上传目录"
            }
            "pc_rpc" -> require(validToolPath(endpoint)) { "工具路径须为 /tools/ 下的单个名称" }
            "tap", "swipe" -> {
                require(x != null && x >= 0 && y != null && y >= 0) { "缺少有效的触控起点" }
                if (action == "swipe") {
                    require(to_x != null && to_x >= 0 && to_y != null && to_y >= 0) { "缺少有效的滑动终点" }
                }
            }
            else -> throw IllegalArgumentException("不支持的技能动作")
        }
    }
}

private val blockedSchemes = setOf(
    "http", "file", "content", "intent", "javascript", "data", "tel", "sms", "mailto",
    "android-app", "android.resource", "smsto", "mms", "mmsto", "voicemail", "package", "market",
)

/** Only hierarchical app links. The Android launcher must also set the target package. */
internal fun validDeepLink(value: String): Boolean {
    if (value.length > 2048) return false
    val link = try {
        URI(value)
    } catch (_: java.net.URISyntaxException) {
        return false
    }
    val scheme = link.scheme?.lowercase() ?: return false
    return scheme !in blockedSchemes && !link.host.isNullOrEmpty() && link.userInfo == null
}
