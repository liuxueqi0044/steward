package dev.steward

import dev.steward.core.StallGuard
import dev.steward.ui.UiBlocked
import dev.steward.ui.UiUnavailable
import dev.steward.ui.UiUnconfirmed
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal const val MAX_AGENT_STEPS = 16
internal const val COMMAND_STEPS = 24
internal const val AGENT_TASK_TIMEOUT_MS = 300_000L
internal suspend fun <T> withinAgentDeadline(block: suspend () -> T): T =
    withTimeout(AGENT_TASK_TIMEOUT_MS) { block() }

/** Validate the envelope and IDs before any side effect. Parse individual arguments in execution order. */
internal data class CallRef(val id: String, val raw: JsonObject) {
    fun validated(specs: List<ToolSpec>): Pair<String, JsonObject> {
        try {
            require(raw.str("type") == "function")
            val function = raw.getValue("function").jsonObject
            val name = function.str("name")
            val spec = specs.find { it.name == name } ?: throw Park("INVALID_TOOL", "工具未开放")
            val arguments = function.getValue("arguments").jsonPrimitive
            require(arguments.isString)
            val args = wire.parseToJsonElement(arguments.content).jsonObject
            spec.validate(args)
            return name to args
        } catch (e: Park) { throw e }
        catch (_: Exception) { throw Park("INVALID_TOOL", "工具参数格式不正确") }
    }
}

internal data class ModelTurn(val assistant: JsonObject, val calls: List<CallRef>)

internal fun parseTurn(raw: String, seen: MutableSet<String> = mutableSetOf()): ModelTurn {
    try {
        val choices = wire.parseToJsonElement(raw).jsonObject.getValue("choices").jsonArray
        require(choices.size == 1)
        val choice = choices[0].jsonObject
        if (choice["finish_reason"]?.jsonPrimitive?.contentOrNull == "length")
            throw Park("MODEL_TRUNCATED", "达到模型输出上限，本轮未执行")
        val assistant = choice.getValue("message").jsonObject
        require(assistant.str("role") == "assistant")
        val calls = (assistant["tool_calls"] as? JsonArray).orEmpty().map { value ->
            val call = value.jsonObject
            val key = call.getValue("id").jsonPrimitive
            require(key.isString && key.content.isNotBlank() && key.content.length <= 256)
            if (!seen.add(key.content)) throw Park("INVALID_TOOL", "模型返回重复调用 ID，未重复执行")
            CallRef(key.content, call)
        }
        if (calls.isEmpty()) require(!assistant["content"]?.jsonPrimitive?.contentOrNull.isNullOrBlank())
        return ModelTurn(assistant, calls)
    } catch (e: Park) { throw e }
    catch (_: Exception) { throw Park("INVALID_TOOL", "模型响应缺少有效的工具调用或调用编号") }
}

/** One instance per task. The private model transcript never enters Room, the inbox or the UI log. */
internal class AgentLoop(
    private val options: Options, private val specs: List<ToolSpec>, private val tools: TaskTools,
    private val trace: TaskTrace, private val stepBudget: Int = MAX_AGENT_STEPS
) {
    private var executed = 0
    private val stall = StallGuard(3)
    private val seen = mutableSetOf<String>()
    private var askedForTool = false
    private var lastPage: String? = null

    private fun summary(value: String) = Guard.scrub(value.trim(), options)

    private suspend fun execute(name: String, args: JsonObject): Observation {
        if (name == "type_text" || name == "reply_notification") {
            val text = args.str("text")
            if (Guard.scrub(text, options) != text) throw Park("PARKED_VERIFY", "模型输入包含敏感凭据或图像数据")
            if (Guard.aboveLimit(text, options.limit)) throw Park("LIMIT", "模型输入超过机主金额阈值")
        }
        return try {
            tools.perform(name, args)
        } catch (e: UiUnavailable) {
            val next = if (name == "see_screen") "未发送画面，请继续使用 read_ui 或稍后再看。" else "请重新读取界面或调整路径。"
            Observation("未执行，${e.message}。$next", "ui-unavailable", true)
        } catch (e: UiUnconfirmed) {
            Observation("动作结果未确认，${e.message}。请先 read_ui 核对，禁止重复提交。", "pending-verification", true)
        } catch (e: UiBlocked) {
            if (name != "see_screen") throw e
            // A protected image must never be returned. Action tools independently enforce the same boundary.
            Observation("未发送画面，${e.message}。受保护操作需本人处理。", "vision-protected", true)
        } catch (e: Park) {
            if (e.reason != "READ_REQUIRED") throw e
            Observation("未执行，请先调用 launch_app 或 read_ui 获取当前页面。", "read-required", true)
        }
    }

    suspend fun run(
        transcript: MutableList<JsonObject>,
        request: suspend (JsonArray) -> String
    ): Decision {
        repeat(stepBudget) {
            currentCoroutineContext().ensureActive()
            val turn = parseTurn(request(JsonArray(transcript.toList())), seen)
            // Retain every assistant field, including reasoning_content, exactly once per turn.
            transcript += turn.assistant
            if (turn.calls.isEmpty()) {
                if (askedForTool) throw Park("INVALID_TOOL", "缺少任务完成或下一步工具调用")
                askedForTool = true
                transcript += buildJsonObject {
                    put("role", "user")
                    put("content", "请使用工具继续。完成任务后调用 finish，给出简洁的实际结果。")
                }
                return@repeat
            }
            val pictures = mutableListOf<Pair<String, ScreenImage>>()
            var terminal: Decision? = null
            var stop: Park? = null
            var skipReason: String? = null
            var skipped = 0
            for (ref in turn.calls) {
                currentCoroutineContext().ensureActive()
                val feedback = when {
                    skipReason != null -> {
                        skipped++
                        skipReason
                    }
                    executed >= stepBudget -> {
                        skipped++
                        stop = stepLimit()
                        skipReason = "已达到工具预算，本步骤未执行。"
                        skipReason
                    }
                    else -> try {
                        val (name, args) = ref.validated(specs)
                        executed++
                        val safe = args.entries.joinToString(" ") { (k, v) ->
                            if (k in setOf("text", "summary", "uri", "reason")) "$k=[已省略]" else "$k=${summary(v.jsonPrimitive.content)}"
                        }
                        trace.steps += "$executed  $name $safe".trimEnd()
                        when (name) {
                            "finish", "ignore" -> {
                                terminal = Decision(name, if (name == "finish") summary(args.str("summary")) else "")
                                skipReason = "本轮已结束，未执行此步骤。"
                                if (name == "finish") "已记录完成摘要。" else "已忽略此事件。"
                            }
                            "save_to_pc_inbox" -> {
                                stop = Park("NEEDS_PC", summary(args.str("reason")) + " · " + summary(args.str("summary")))
                                skipReason = "本轮已转交，未执行此步骤。"
                                "已接受转交请求。"
                            }
                            else -> {
                                val result = execute(name, args)
                                val text = Guard.scrub(result.text, options)
                                if (name == "see_screen" && result.image != null) {
                                    if (pictures.size == IMAGE_HISTORY) pictures.removeAt(0)
                                    pictures += ref.id to result.image
                                }
                                trace.observations += text
                                trace.steps[trace.steps.lastIndex] += " → " + text.substringBefore('\n').take(100)
                                val isUi = name != "reply_notification"
                                val changed = isUi && lastPage != null && lastPage != result.state
                                if (isUi) {
                                    lastPage = result.state
                                    if (text.contains("[Page]")) trace.screen = text
                                }
                                if (stall.observe(if (result.image != null) "vision:${result.state}" else result.state)) {
                                    stop = Park("PARKED_STALL", "连续三步无进展，已停止操作")
                                    skipReason = "任务已停滞，本步骤未执行。"
                                } else if (result.replan || changed) {
                                    skipReason = "前序动作已导致页面变化或未能完成，本步骤未执行，请结合最新结果继续决策。"
                                }
                                text
                            }
                        }
                    } catch (e: Park) {
                        stop = e
                        skipReason = "任务已挂起，本步骤未执行。"
                        e.hint
                    } catch (e: UiBlocked) {
                        stop = Park("PARKED_VERIFY", e.message ?: "需机主核验")
                        skipReason = "任务已挂起，本步骤未执行。"
                        "需要机主核验，已停止操作。"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Unknown effects cannot safely be replayed. Still close every ID in this turn.
                        stop = Park("EXECUTION_ERROR", "执行结果未确认（${e.javaClass.simpleName}），请机主核对")
                        skipReason = "前序结果未确认，本步骤未执行。"
                        "执行异常，未自动重试。"
                    }
                }
                // Even skipped and terminal calls have one result. Never interleave another assistant turn.
                transcript += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", ref.id)
                    put("content", feedback)
                }
            }
            val remaining = stepBudget - executed
            val reminder = if (stop == null && terminal == null && remaining in 1..4) {
                "【预算提醒】已执行 $executed/$stepBudget 步，还剩 $remaining 步。预留最后一步给 finish，汇报已核实的信息和未完成项；确需电脑处理再转交。"
            } else null
            // OpenAI tool IDs must all be closed before a new user message.
            if (pictures.isNotEmpty() && stop == null) appendScreenMessage(transcript, pictures, reminder)
            if (skipped > 0) trace.steps += "本轮另有 $skipped 个调用未执行"
            stop?.let { throw it }
            terminal?.let { return it }
            if (executed >= stepBudget) throw stepLimit()
            if (pictures.isEmpty() && reminder != null) {
                transcript += buildJsonObject {
                    put("role", "user")
                    put("content", reminder)
                }
            }
        }
        throw stepLimit()
    }

    private fun stepLimit() = Park("STEP_LIMIT", "已达 $stepBudget 步上限，等待机主接手")
}
