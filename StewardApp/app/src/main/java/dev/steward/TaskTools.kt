package dev.steward

import dev.steward.core.*
import dev.steward.ui.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

/** All tools use JSON primitives. No process, RPC path, file path or external host is model-selectable. */
internal data class ToolSpec(
    val name: String, val help: String, val strings: Set<String> = emptySet(),
    val integers: Set<String> = emptySet(), val optional: Set<String> = emptySet()
) {
    val fields get() = strings + integers
    val schema = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", help)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    fields.forEach { key -> putJsonObject(key) {
                        put("type", if (key in strings) "string" else "integer")
                        if (name == "wait_for_reply" && key == "conversation") put("maxLength", 255)
                        if (name == "wait_for_reply" && key == "resume_instruction") put("maxLength", 2000)
                        if (name == "wait_for_reply" && key == "timeout_minutes") {
                            put("minimum", 1); put("maximum", 1440)
                        }
                        if (name == "update_scratchpad") put("maxLength", 2000)
                        if (name == "remember_fact") {
                            val max = mapOf("scope" to 512, "entity" to 80, "fact_key" to 64, "content" to 600)
                            max[key]?.let { put("maxLength", it) }
                            if (key == "ttl_days") { put("minimum", 1); put("maximum", 365); put("default", 90) }
                        }
                        if (name == "record_submission" && key == "action")
                            putJsonArray("enum") { add("comment"); add("publish"); add("send") }
                        if (key == "detail") {
                            putJsonArray("enum") { imageDetails.forEach { add(it) } }
                            put("default", "auto")
                        }
                    } }
                }
                putJsonArray("required") { (fields - optional).forEach { add(it) } }
                put("additionalProperties", false)
            }
        }
    }

    fun validate(args: JsonObject) {
        if (!fields.containsAll(args.keys) || !args.keys.containsAll(fields - optional))
            throw Park("INVALID_TOOL", "${name} 参数不完整或包含未知字段")
        for ((key, value) in args) {
            val item = value as? JsonPrimitive
            val valid = item != null && if (key in strings) {
                item.isString && if (name == "update_scratchpad") item.content.length <= 2000
                else item.content.isNotBlank() && item.content.length <= 4096
            } else !item.isString && item.intOrNull?.let { it >= (if (key == "id") 1 else 0) && it <= 1_000_000 } == true
            if (!valid) throw Park("INVALID_TOOL", "$name 的 $key 类型或长度无效")
        }
    }
}

internal val messageTools = listOf(
    ToolSpec("remember_fact", "保存可复用、已核实且不敏感的事实。同范围、实体和键会覆写。范围仅 global、app:当前包名 或 chat:当前包名|当前会话。默认 90 天。", setOf("scope","entity","fact_key","content"), setOf("ttl_days"), setOf("ttl_days")),
    ToolSpec("update_scratchpad", "更新本任务的计划与已核实笔记。每项最多 2000 字，可留空。", setOf("plan", "notes")),
    ToolSpec("reply_notification", "向来源会话提交一次通知直回，读取结果再继续。没有句柄时未发送。", setOf("text")),
    ToolSpec("save_to_pc_inbox", "保存工单和上下文后结束；reason 是原因，summary 是机主接手所需摘要。", setOf("reason", "summary")),
    ToolSpec("finish", "所有任务已完成，写入仅供机主查看的结果摘要。不会发送消息。", setOf("summary")),
    ToolSpec("ignore", "本次事件不需要处理，直接忽略。")
)
internal val waitTools = listOf(
    ToolSpec("wait_for_reply", "等待指定授权应用和会话的新回复。保存当前计划后休眠，1 至 1440 分钟内收到回复或超时后继续。",
        setOf("package_name", "conversation", "resume_instruction"), setOf("timeout_minutes"))
)
internal val submissionTools = listOf(
    ToolSpec("record_submission", "无文字按钮提交且核实后补登记，不执行发送。action 为 comment、publish 或 send，target 填帖子标题或会话名，content 原样填本次草稿。", setOf("action","target","content"))
)
internal val screenTools = listOf(
    ToolSpec("launch_app", "在当前工作屏启动授权应用，可选应用内链接。优先省略 display_id。", setOf("package_name","uri"), setOf("display_id"), setOf("uri","display_id")),
    ToolSpec("read_ui", "读取当前工作屏上指定应用的可见控件树。以最新结果的编号为准。", setOf("package_name"), setOf("display_id"), setOf("display_id")),
    ToolSpec("see_screen", "先用 launch_app 或 read_ui 定位应用。按需查看当前工作屏图像、控件编号及原屏坐标。", setOf("detail"), optional = setOf("detail")),
    ToolSpec("click_node", "点击最新页面上编号为 id 的控件。", integers = setOf("id")),
    ToolSpec("type_text", "向最新页面中编号为 id 的编辑框输入文字。", setOf("text"), setOf("id")),
    ToolSpec("tap", "在最新授权窗口内轻触，优先使用控件编号。", integers = setOf("x","y")),
    ToolSpec("swipe", "从 x,y 滑动至 to_x,to_y。", integers = setOf("x","y","to_x","to_y")),
    ToolSpec("press_back", "在最新授权窗口返回上一页。")
)

data class Observation(val text: String, val state: String, val replan: Boolean = false, val image: ScreenImage? = null)

fun interface TaskTools {
    suspend fun perform(name: String, args: JsonObject): Observation
}

internal fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
internal fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.int

/** Per-task references, never shared across conversations. Network waits run outside withDisplay. */
internal class ScreenTools(
    private val options: Options, private val lanes: NonBlockingLaneScheduler,
    private val active: () -> Int = { StewardService.activeDisplayId() }
) : TaskTools {
    internal var session: AgentSession? = null
    private var page: UiPage? = null
    private var lastTarget: String? = null
    private val initialScreen = active()

    private fun UiPage.fingerprint() = digest("${packageName}|${displayId}|${activity}|${anchors}|${text}")

    private suspend fun capture(pkg: String, display: Int): UiPage = UiControl.snapshot(pkg, display)

    private suspend fun captureWithRetry(
        pkg: String, display: Int, attempts: Int = 3, retryDelayMs: Long = 250L,
        retryUnauthorized: Boolean = false
    ): UiPage {
        var last: UiBlocked? = null
        repeat(attempts) { i ->
            try { return capture(pkg, display) }
            catch (e: UiUnavailable) {
                last = e
                if (i + 1 < attempts) delay(retryDelayMs)
            } catch (e: UiBlocked) {
                if (!retryUnauthorized || e.message != "前台应用未获授权" || i + 1 >= attempts) throw e
                last = e
                delay(retryDelayMs)
            }
        }
        throw last!!
    }

    private fun observe(p: UiPage, status: String, replan: Boolean = false): Observation {
        page = p
        session?.actions?.observed(p)
        val filtered = Guard.scrub(p.text, options)
        return Observation(status + "\n" + filtered, p.fingerprint(), replan)
    }

    override suspend fun perform(name: String, args: JsonObject): Observation {
        val old = page
        val screen = active()
        if (screen != initialScreen) throw Park("DISPLAY_CHANGED", "执行期间工作屏已切换")
        if (options.workscreenOnly && screen <= 0)
            throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
        if (name == "see_screen" && screen == 0)
            return Observation("主屏没有工作屏画面，未截图。请继续用 read_ui。", "vision-unavailable", true)
        val pkg = args["package_name"]?.jsonPrimitive?.content ?: old?.packageName
            ?: lastTarget?.takeIf { name == "see_screen" }
            ?: throw Park("READ_REQUIRED", "操作前需要读取页面")
        if (!options.auto || !options.ui || !options.accepts(pkg)) throw Park("NOT_AUTHORIZED", "应用或界面操作未授权")
        val requested = args["display_id"]?.jsonPrimitive?.int ?: screen
        if (requested != screen) throw Park("DISPLAY_CHANGED", "只允许使用当前工作屏 #$screen")
        val uri = args["uri"]?.jsonPrimitive?.content
        if (uri != null && !validDeepLink(uri)) throw Park("INVALID_TOOL", "不支持的应用链接")
        return lanes.withDisplay(screen) {
            currentCoroutineContext().ensureActive()
            if (active() != screen) throw Park("DISPLAY_CHANGED", "工作屏已切换")
            lastTarget = pkg
            if (name == "see_screen") {
                val detail = args["detail"]?.jsonPrimitive?.content ?: "auto"
                if (detail !in imageDetails)
                    return@withDisplay Observation("未截图，detail 请用 low、auto 或 high。", "vision-detail", true)
                var lastShotErr: UiUnavailable? = null
                var shot: MarkedFrame? = null
                repeat(3) { i ->
                    if (shot != null) return@repeat
                    try {
                        shot = UiControl.run(pkg, screen) {
                            markedFrame(pkg, screen, options) { since -> StewardService.workDisplay?.visionFrame(screen, since) }
                        }
                    } catch (e: UiUnavailable) {
                        lastShotErr = e
                        if (i < 2) delay(200)
                    }
                }
                val captured = shot ?: throw lastShotErr!!
                page = captured.page
                session?.actions?.observed(captured.page)
                return@withDisplay Observation(captured.receipt(), captured.page.fingerprint(), image = ScreenImage(captured.jpeg, detail))
            }
            if (name == "launch_app") {
                page = null
                // Reuse a verified visible app on a secondary display. On MagicOS, starting
                // the very same task again may be refused or move it onto the main display.
                if (screen > 0 && uri == null) {
                    val visible = try { capture(pkg, screen) }
                    catch (_: UiUnavailable) { null }
                    catch (e: UiBlocked) { if (e.message == "前台应用未获授权") null else throw e }
                    if (visible != null) return@withDisplay observe(visible, "目标应用已在工作屏，已读取当前页面", replan = true)
                }
                UiControl.launch(pkg, uri, screen)
                delay(750)
                return@withDisplay afterAction(
                    pkg, screen, "已启动并核对窗口", old,
                    attempts = 4, retryDelayMs = 450L, retryUnauthorized = true
                )
            }
            if (name == "read_ui") {
                page = null
                return@withDisplay observe(captureWithRetry(pkg, screen), "当前页面")
            }
            if (old == null || old.displayId != screen || old.packageName != pkg)
                throw Park("DISPLAY_CHANGED", "原工作屏已失效，请重新读取")
            val live = captureWithRetry(pkg, screen)
            val sameText = old.fingerprint() == live.fingerprint()
            val resolvedId = when (name) {
                "click_node", "type_text" -> {
                    val reqId = args.number("id")
                    if (sameText) reqId
                    else UiSemantics.resolveStableTarget(old, live, reqId)
                        ?: return@withDisplay observe(live, "页面已变化，本次动作未执行，请使用新编号", replan = true)
                }
                else -> {
                    if (!sameText && !UiSemantics.structurallySame(old, live))
                        return@withDisplay observe(live, "页面已变化，本次动作未执行，请使用新编号", replan = true)
                    null
                }
            }
            val ledger = session?.actions
            val action = if (name == "click_node" || name == "tap")
                ledger?.submission(live, name, args, resolvedId) else null
            // Invalidate the old action target before submitting. An uncertain result requires a fresh read.
            page = null
            when (name) {
                "click_node" -> UiControl.click(live, checkNotNull(resolvedId))
                "type_text" -> UiControl.type(live, checkNotNull(resolvedId), args.str("text"))
                "tap" -> UiControl.tap(live, args.number("x"), args.number("y"))
                "swipe" -> UiControl.swipe(live, args.number("x"), args.number("y"), args.number("to_x"), args.number("to_y"))
                "press_back" -> UiControl.back(live)
                else -> throw Park("INVALID_TOOL", "未开放的界面动作")
            }
            if (name == "type_text") ledger?.typed(live, args.str("text"))
            if (action != null) {
                ledger?.submitted(action)
                session?.refreshActions()
            }
            UiControl.awaitChange(live)
            // Coalesce follow-up accessibility events from a single action before reading once.
            delay(200)
            afterAction(pkg, screen, "动作已提交，请核对结果", live, attempts = 3, retryDelayMs = 250L)
        }
    }
    private suspend fun afterAction(
        pkg: String, screen: Int, status: String, before: UiPage?,
        attempts: Int = 3, retryDelayMs: Long = 250L, retryUnauthorized: Boolean = false
    ): Observation {
        page = null
        val after = try { captureWithRetry(pkg, screen, attempts, retryDelayMs, retryUnauthorized) }
        catch (_: UiUnavailable) {
            // This differs from a preflight failure. The actual effect might have completed.
            return Observation("动作已提交，页面暂不可读。请先重新读取界面核对，禁止重复提交。",
                "pending-verification", replan = true)
        }
        return observe(after, status, before == null || before.fingerprint() != after.fingerprint())
    }
}

/** Separate the live notification handle from UI actions. One successful submission per source task. */
internal class AgentActions(
    private val screen: TaskTools,
    private val uiEnabled: Boolean,
    private val send: suspend (String) -> Boolean
) : TaskTools {
    private var submitted = false

    override suspend fun perform(name: String, args: JsonObject): Observation {
        if (name != "reply_notification") return screen.perform(name, args)
        if (submitted) return Observation("本任务已提交过通知回复，本次未再次发送。", "replied", true)
        if (!send(args.str("text").trim())) {
            val next = if (uiEnabled) "如需回复，请用 launch_app 和 read_ui 定位原会话，核对会话名后操作。"
                else "未开启界面操作，需要回复时请转交电脑。"
            return Observation("通知直回不可用（无 RemoteInput 句柄），未发送。$next", "no-remote-input", true)
        }
        submitted = true
        return Observation("通知回复已提交，请勿重复发送。可继续其他任务或调用 finish。", "replied")
    }
}
