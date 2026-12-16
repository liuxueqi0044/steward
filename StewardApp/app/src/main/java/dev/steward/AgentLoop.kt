package dev.steward

import dev.steward.core.StallGuard
import dev.steward.ui.UiBlocked
import dev.steward.ui.UiUnavailable
import dev.steward.ui.UiUnconfirmed
import dev.steward.ui.UiVerification
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal const val COMMAND_TIMEOUT_MS = 600_000L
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
    private val trace: TaskTrace, private val session: AgentSession = AgentSession(TaskRun("transient")),
    private val command: Boolean = session.run.kind == "COMMAND"
) {
    private val state get() = session.run
    private val finalEpisode get() = state.episode == state.maxEpisodes
    private val canWaitForOwner get() = command && session.allowWait
    private val stall = StallGuard(3)
    private val seen = mutableSetOf<String>()
    private val episodeSteps = mutableListOf<String>()
    private var askedForTool = false
    private var lastPage: String? = null

    private fun summary(value: String) = Guard.scrub(value.trim(), options)

    /** Atomically close the step with its redacted recovery note and any terminal result. */
    private suspend fun closeStep(next: TaskRun, receipt: String? = null) {
        val label = trace.steps.last() + (receipt?.let { " → $it" } ?: "")
        episodeSteps += Guard.scrub(label, options).take(512)
        session.checkpoint(next.copy(episodeTraceJson = JsonArray(episodeSteps.map(::JsonPrimitive)).toString()))
    }

    private data class Result(
        val feedback: String,
        val terminal: Decision? = null,
        val park: Park? = null,
        val skip: String? = null,
        val image: ScreenImage? = null
    )

    private suspend fun execute(name: String, args: JsonObject): Observation {
        return try {
            tools.perform(name, args)
        } catch (e: UiUnavailable) {
            val next = if (name == "see_screen") "未发送画面，请继续使用 read_ui 或稍后再看。" else "请重新读取界面或调整路径。"
            Observation("未执行，${e.message}。$next", "ui-unavailable", true)
        } catch (e: UiUnconfirmed) {
            Observation("动作结果未确认，${e.message}。请先 read_ui 核对，禁止重复提交。", "pending-verification", true)
        } catch (e: UiBlocked) {
            if (name != "see_screen" || (e is UiVerification && canWaitForOwner)) throw e
            // A protected image must never be returned. Action tools independently enforce the same boundary.
            Observation("未发送画面，${e.message}。受保护操作需本人处理。", "vision-protected", true)
        } catch (e: Park) {
            if (e.reason != "READ_REQUIRED") throw e
            Observation("未执行，请先调用 launch_app 或 read_ui 获取当前页面。", "read-required", true)
        }
    }

    private suspend fun dispatch(ref: CallRef): Result {
        val (name, args) = ref.validated(specs)
        if (name == "type_text" || name == "reply_notification") {
            val text = args.str("text")
            if (Guard.scrub(text, options) != text) throw Park("PARKED_VERIFY", "模型输入包含敏感凭据或图像数据")
            if (Guard.aboveLimit(text, options.limit)) throw Park("LIMIT", "模型输入超过机主金额阈值")
        }
        if (name == "update_scratchpad" && state.scratchStreak >= 2)
            throw Park("PARKED_STALL", "连续两次更新草稿后未执行其他步骤，已停止操作")
        val step = state.copy(totalSteps = state.totalSteps + 1, episodeSteps = state.episodeSteps + 1,
            scratchStreak = if (name == "update_scratchpad") state.scratchStreak + 1 else 0)
        val safe = args.entries.joinToString(" ") { (k, v) ->
            val value = v.jsonPrimitive
            val visible = !value.isString || (k == "package_name" && options.accepts(value.content)) ||
                (k == "detail" && value.content in imageDetails)
            if (visible) "$k=${summary(value.content)}" else "$k=[已省略]"
        }
        trace.steps += "${step.totalSteps}  $name $safe".trimEnd()
        return when (name) {
            "finish", "ignore" -> {
                if (state.pendingAction) {
                    val hint = "前次动作结果未确认，尚未结束。请先 read_ui 核对，无法核实时请转交电脑，禁止重复提交。"
                    closeStep(step, hint)
                    return Result(hint, skip = "有待核对的动作，本步骤未执行。")
                }
                val answer = if (name == "finish") summary(args.str("summary")) else "模型判断本次任务无需操作（ignore）"
                closeStep(step.copy(status = "DONE", terminalResult = answer))
                Result(if (name == "finish") "已记录完成摘要。" else "已忽略此事件。",
                    terminal = Decision(name, if (name == "finish") answer else ""),
                    skip = "本轮已结束，未执行此步骤。")
            }
            "save_to_pc_inbox" -> {
                val hint = summary(args.str("reason")) + " · " + summary(args.str("summary"))
                closeStep(step.copy(status = "PARKED", terminalResult = hint))
                Result("已接受转交请求。", park = Park("NEEDS_PC", hint),
                    skip = "本轮已转交，未执行此步骤。")
            }
            "update_scratchpad" -> {
                closeStep(step.copy(planJson = summary(args.str("plan")).take(2_000),
                    scratchpad = summary(args.str("notes")).take(2_000)))
                Result("已更新草稿，后续请参考 working_memory。")
            }
            "wait_for_reply" -> waitForReply(step, args)
            "remember_fact", "record_submission" -> {
                // A local fact upsert or ledger entry never acquires a display or moves its stall guard.
                val result = if (name == "remember_fact") session.remember(args) else session.recordSubmission(args)
                val receipt = Guard.scrub(result.text, options)
                closeStep(step)
                trace.observations += receipt
                Result(receipt, skip = if (result.replan) "请先核对上一步的记录结果，本步骤未执行。" else null)
            }
            else -> try {
                observe(name, args, step)
            } catch (e: UiVerification) {
                if (!canWaitForOwner) throw e
                val pkg = session.currentPackage
                if (!options.accepts(pkg)) throw Park("NOT_AUTHORIZED", "核验页面应用未获授权")
                suspendTask(step, "WAITING_USER", pkg, "", 30,
                    "机主已处理验证。请核对重新读取的页面及上次动作结果，不要重复提交。")
            }
        }
    }

    private suspend fun waitForReply(step: TaskRun, args: JsonObject): Result {
        val pkg = args.str("package_name")
        if (!command || !options.accepts(pkg)) throw Park("NOT_AUTHORIZED", "未授权等待该应用的回复")
        if (step.pendingAction) throw Park("PARKED_VERIFY", "上一步结果未确认，不能开始等待回复")
        val conversation = args.str("conversation")
        val minutes = args.number("timeout_minutes")
        val instruction = args.str("resume_instruction")
        if (conversation.length !in 1..255 || conversation != conversation.trim() ||
            conversation.any { it.isISOControl() || it.category == CharCategory.FORMAT || it in "\u2028\u2029" } ||
            Guard.sensitive(conversation) || Guard.scrub(conversation, options) != conversation ||
            minutes !in 1..1440 || instruction.isBlank() || instruction.length > 2_000)
            throw Park("INVALID_TOOL", "等待回复的会话、时限或续办说明无效")
        return suspendTask(step, "WAITING_REPLY", pkg, conversation, minutes, summary(instruction).take(2_000))
    }

    private suspend fun suspendTask(
        step: TaskRun, status: String, pkg: String, conversation: String, minutes: Int, instruction: String
    ): Result {
        if ((finalEpisode && step.episodeSteps >= MAX_AGENT_STEPS) || step.totalSteps >= step.maxEpisodes * MAX_AGENT_STEPS) {
            closeStep(step, "步数已用完，未进入等待")
            throw stepLimit()
        }
        val note = if (status == "WAITING_USER") "等待机主核验" else "等待会话回复"
        closeStep(step.copy(status = status, pendingAction = false, wakePkg = pkg,
            wakeConversation = conversation, wakeInstruction = instruction, wakeEvent = "",
            wakeAtMs = System.currentTimeMillis() + minutes * 60_000L), note)
        return Result(note, terminal = Decision(status), skip = "已暂停任务，本步骤未执行。")
    }

    private suspend fun observe(name: String, args: JsonObject, step: TaskRun): Result {
        val mutation = name != "read_ui" && name != "see_screen"
        val result = when {
            name == "reply_notification" && step.repliedNotification ->
                Observation("本任务已提交过通知回复，本次未再次发送。", "replied", true)
            mutation && step.pendingAction ->
                Observation("前次动作尚未确认。请先 read_ui 核对结果，禁止重复提交。", "pending-verification", true)
            else -> {
                // A cancellation, process death or unknown exception leaves this durable fence set.
                if (mutation) session.checkpoint(step.copy(pendingAction = true))
                execute(name, args)
            }
        }
        val pending = result.state == "pending-verification" ||
            (step.pendingAction && !(name == "read_ui" && !result.replan))
        val replied = step.repliedNotification || (name == "reply_notification" && result.state == "replied")
        closeStep(step.copy(pendingAction = pending, repliedNotification = replied), checkpointReceipt(name, result))
        val text = Guard.scrub(result.text, options)
        trace.observations += text
        trace.steps[trace.steps.lastIndex] += " → " + receiptTitle(text)
        val isUi = name != "reply_notification"
        val changed = isUi && lastPage != null && lastPage != result.state
        if (isUi) {
            lastPage = result.state
            if (text.contains("[Page]")) trace.screen = text
        }
        if (stall.observe(if (result.image != null) "vision:${result.state}" else result.state)) {
            return Result(text, park = Park("PARKED_STALL", "连续三步无进展，已停止操作"),
                skip = "任务已停滞，本步骤未执行。")
        }
        return Result(text, image = result.image?.takeIf { name == "see_screen" },
            skip = if (result.replan || changed) "前序动作已导致页面变化或未能完成，本步骤未执行，请结合最新结果继续决策。" else null)
    }

    private suspend fun safeDispatch(ref: CallRef): Result = try {
        dispatch(ref)
    } catch (e: Park) {
        Result(e.hint, park = e, skip = "任务已挂起，本步骤未执行。")
    } catch (e: UiBlocked) {
        Result("需要机主核验，已停止操作。", park = Park("PARKED_VERIFY", e.message ?: "需机主核验"),
            skip = "任务已挂起，本步骤未执行。")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Unknown effects cannot safely be replayed. Still close every ID in this turn.
        Result("执行异常，未自动重试。", park = Park("EXECUTION_ERROR", "执行结果未确认（${e.javaClass.simpleName}），请机主核对"),
            skip = "前序结果未确认，本步骤未执行。")
    }

    suspend fun run(
        transcript: MutableList<JsonObject>,
        task: JsonObject? = null,
        summarize: suspend (TaskRun, List<String>) -> String = { _, _ -> throw stepLimit() },
        request: suspend (JsonArray) -> String
    ): Decision {
        if (state.pendingAction) throw Park("EXECUTION_ERROR", "上次动作结果未确认，禁止自动重放，请机主核对")
        if (state.status !in setOf("RUNNING", "RESUMING", "COMPACTING") ||
            (state.status == "COMPACTING" && (state.episodeSteps == 0 || finalEpisode)))
            throw Park("INTERRUPTED", "任务已关闭或检查点状态无效，禁止重放")
        if (state.maxEpisodes !in 1..MAX_EPISODES || state.episode !in 1..state.maxEpisodes ||
            state.episodeSteps !in 0..MAX_AGENT_STEPS || state.totalSteps !in 0..(state.maxEpisodes * MAX_AGENT_STEPS))
            throw Park("STEP_LIMIT", "任务检查点预算无效")
        var resumedSteps = restoredSteps(state, options)
        episodeSteps += resumedSteps
        trace.steps += resumedSteps
        while (true) {
            currentCoroutineContext().ensureActive()
            if (task != null) {
                val user = buildJsonObject {
                    put("role", "user")
                    put("content", episodePayload(task, session, options, resumedSteps).toString())
                }
                if (transcript.size == 1) transcript += user else transcript[1] = user
            }
            foldOldPages(transcript)
            if (state.totalSteps >= state.maxEpisodes * MAX_AGENT_STEPS) throw stepLimit()
            if (state.episodeSteps >= MAX_AGENT_STEPS || state.status == "COMPACTING" ||
                (!finalEpisode && state.episodeSteps > 0 && exceedsEpisodeLimit(transcript))) {
                if (finalEpisode) throw stepLimit()
                session.checkpoint(state.copy(status = "COMPACTING"))
                // No image crosses an episode boundary. A last-turn image has not been seen yet.
                val lastContent = transcript.lastOrNull()?.get("content") as? JsonArray
                val warning = if (lastContent?.any { it.jsonObject.str("type") == "image_url" } == true)
                    "本段最后请求的画面尚未送达，若需核实请重新查看。" else ""
                val summary = (warning + summarize(state, episodeSteps.toList())).take(EPISODE_SUMMARY_LIMIT)
                // Publish the next episode only after its full, scrubbed summary is durable.
                session.checkpoint(state.copy(status = "RUNNING", episode = state.episode + 1,
                    episodeSteps = 0, episodeSummary = summary, episodeTraceJson = ""))
                episodeSteps.clear()
                seen.clear()
                askedForTool = false
                resumedSteps = emptyList()
                transcript.subList(1, transcript.size).clear()
                continue
            }
            val turn = parseTurn(request(JsonArray(transcript.toList())), seen)
            // The forced post-verification read belongs only to the first live decision.
            session.verifiedPage = ""
            // Retain every assistant field, including reasoning_content, exactly once per turn.
            transcript += turn.assistant
            if (turn.calls.isEmpty()) {
                if (askedForTool) throw Park("INVALID_TOOL", "缺少任务完成或下一步工具调用")
                askedForTool = true
                transcript += buildJsonObject {
                    put("role", "user")
                    put("content", "请使用工具继续。完成任务后调用 finish，给出简洁的实际结果。")
                }
                continue
            }
            val pictures = mutableListOf<Pair<String, ScreenImage>>()
            var skipReason: String? = null
            var terminal: Decision? = null
            var stop: Park? = null
            var skipped = 0
            for (ref in turn.calls) {
                currentCoroutineContext().ensureActive()
                if (skipReason == null && (state.episodeSteps >= MAX_AGENT_STEPS ||
                        state.totalSteps >= state.maxEpisodes * MAX_AGENT_STEPS))
                    skipReason = "已达到本段工具预算，本步骤未执行。"
                val feedback = if (skipReason != null) {
                    skipped++
                    skipReason
                } else {
                    val result = safeDispatch(ref)
                    result.image?.let {
                        if (pictures.size == IMAGE_HISTORY) pictures.removeAt(0)
                        pictures += ref.id to it
                    }
                    terminal = result.terminal
                    stop = result.park
                    skipReason = result.skip
                    result.feedback
                }
                // Even skipped and terminal calls have one result. Never interleave another assistant turn.
                transcript += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", ref.id)
                    put("content", feedback)
                }
            }
            if (skipped > 0) trace.steps += "本轮另有 $skipped 个调用未执行"
            stop?.let { throw it }
            terminal?.let { return it }
            val remaining = MAX_AGENT_STEPS - state.episodeSteps
            val reminder = if (finalEpisode && remaining in 1..4) {
                "【预算提醒】最后一段还剩 $remaining 步。预留最后一步给 finish，汇报已核实的信息和未完成项；确需电脑处理再转交。"
            } else null
            appendScreenMessage(transcript, pictures, reminder)
        }
    }

    private fun stepLimit() = Park("STEP_LIMIT", "已用完 ${state.maxEpisodes} 段预算，累计 ${state.totalSteps} 步，等待机主接手")
}
