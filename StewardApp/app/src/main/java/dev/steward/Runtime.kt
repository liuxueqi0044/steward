package dev.steward

import android.content.Context
import android.os.FileObserver
import android.os.SystemClock
import dev.steward.core.*
import dev.steward.ui.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString

class StewardRuntime internal constructor(
    ctx: Context, val options: Options, modelEndpoint: String = DEEPSEEK_ENDPOINT,
    private val uiFactory: (() -> TaskTools)? = null
) {
    private companion object {
        // Stop and rebind in order across runtime instances when the owner saves new settings.
        val listeners = Executors.newSingleThreadExecutor { Thread(it, "steward-listener").apply { isDaemon = true } }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
        StewardService.info.value = "运行错误 · ${t.javaClass.simpleName}"
    })
    private val db = StewardDb.get(ctx).ledger()
    val handles = Handles(ctx)
    private val http = client()
    private val brain = DecisionEngine(http, options, modelEndpoint)
    private val lanes = NonBlockingLaneScheduler(scope)
    private val routes = Routes(db, lanes, brain, options.limit)
    private val merge = InterruptCoalescer(scope, SystemClock::elapsedRealtime) { submit(it) }
    private data class Arrival(val row: Event, val uri: android.net.Uri?, val mime: String)
    private val queue = Channel<Arrival>(Channel.UNLIMITED)
    private val box = Mailbox(ctx, options, db, scope)
    private val handoff = Handoff(db, box, options)
    @Volatile private var skills: List<Skill> = emptyList()
    @Volatile private var server: PhoneServer? = null
    @Volatile private var recovered = false
    private val windows = ConcurrentHashMap<Int, String>()
    private val uiLeases = ConcurrentHashMap<Int, Mutex>()
    private val observer = object : FileObserver(box.drop, CLOSE_WRITE or MOVED_TO) {
        override fun onEvent(event: Int, path: String?) {
            if (path == null || !isSafeFileName(path)) return
            scope.launch { fileArrived(File(box.drop, path)) }
        }
    }

    private fun fileVersion(file: File) = digest("file|${file.name}|${file.lastModified()}|${file.length()}")

    private fun fileArrived(file: File) {
        if (!file.isFile || !isSafeFileName(file.name)) return
        accept(Event(dedup = fileVersion(file),
            packageName = "dev.steward.drop", conversation = file.name, text = file.name,
            timestamp = System.currentTimeMillis(), key = file.name, kind = "FILE"))
    }

    fun start() {
        UiControl.overwriteDraft = options.overwriteDraft
        UiControl.allowed = { options.ui && options.auto && options.accepts(it) }
        UiControl.onWindow = { pkg, activity, display, external ->
            val high = options.auto && options.ui && options.accepts(pkg)
            val matched = skills.any { it.matches("WINDOW", pkg, activity) }
            if (windows.put(display, "$pkg/$activity") != "$pkg/$activity" &&
                (matched || (high && external && display == StewardService.activeDisplayId()))) {
                accept(Event(dedup = UUID.randomUUID().toString(), packageName = pkg,
                    conversation = "窗口 $display", text = activity, timestamp = System.currentTimeMillis(),
                    key = display.toString(), kind = "WINDOW"))
            }
        }
        scope.launch {
            reloadSkills()
            runCatching { db.prune(System.currentTimeMillis() - 30L * 24 * 3600_000L) }
            runCatching { box.sweepOutgoing() }
            // Never retry an operation whose external side effect might already have committed.
            db.interrupted().groupBy { it.batch }.forEach { (id, rows) ->
                park(rows.map { it.signal() }, id, "INTERRUPTED", "进程中断，结果未知，禁止自动重发")
            }
            db.pending().forEach { enqueue(it.signal()) }
            recovered = true
            observer.startWatching()
            box.drop.listFiles()?.forEach { fileArrived(it) }
            if (options.phoneIp.isNotBlank()) listeners.execute { bind() }
            else StewardService.info.value = "运行中 · 本地模式"
            for ((row, uri, mime) in queue) {
                val id = db.insert(row)
                if (id > 0) {
                    if (uri != null) runCatching { box.media.remember(id, uri, mime) }
                        .onFailure { StewardService.info.value = "无法保存通知附件引用" }
                    enqueue(row.copy(id = id).signal())
                }
            }
        }
    }

    private fun bind() {
        if (!scope.isActive || server != null) return
        val receiver = PhoneServer(options, ::receiveCommand, { skill ->
            check(scope.isActive)
            db.store(SkillRow(skill.skill_id, wire.encodeToString(skill), System.currentTimeMillis()))
            reloadSkills()
        })
        try {
            receiver.start()
            if (!scope.isActive) { receiver.stop(); return }
            server = receiver
            StewardService.info.value = "运行中 · ${options.phoneIp}:8787"
            box.sync()
        } catch (e: Exception) {
            runCatching { receiver.stop() }
            if (!scope.isActive) return
            StewardService.info.value = "本地运行 · 监听失败 ${e.javaClass.simpleName}"
        }
    }

    fun sync() {
        if (!recovered || options.pcIp.isBlank()) return
        listeners.execute { if (scope.isActive) { if (server == null) bind() else box.sync() } }
    }
    fun accept(row: Event, uri: android.net.Uri? = null, mime: String = "") {
        queue.trySend(Arrival(row, uri, mime))
    }
    suspend fun importDocument(uri: android.net.Uri) = withContext(Dispatchers.IO) {
        check(scope.isActive)
        // The FileObserver and this call may race. The unique event key makes the second one a no-op.
        fileArrived(box.importDocument(uri))
    }
    fun demo() {
        val batch = UUID.randomUUID().toString()
        listOf("在吗", "明早的会", "改到十点", "收到请回复。").forEachIndexed { i, text ->
            accept(Event(dedup = "demo:$batch:$i", packageName = "dev.steward.demo", conversation = "离线演练",
                text = text, timestamp = System.currentTimeMillis(), key = batch, kind = "DEMO"))
        }
    }
    fun stop() {
        UiControl.allowed = { false }
        UiControl.overwriteDraft = false
        UiControl.onWindow = { _, _, _, _ -> }
        queue.close()
        scope.cancel()
        observer.stopWatching()
        handles.clear()
        box.close()
        http.dispatcher.cancelAll()
        listeners.execute {
            val old = server
            server = null
            old?.stop()
        }
    }
    private suspend fun reloadSkills() {
        skills = db.skills().map { wire.decodeFromString<Skill>(it.body) }
    }
    private suspend fun receiveCommand(cmd: Command): Boolean {
        if (!scope.isActive) return false
        val row = Event(dedup = "cmd:${cmd.cmd_id}", packageName = cmd.target_app,
            conversation = cmd.conversation, text = wire.encodeToString(cmd),
            timestamp = System.currentTimeMillis(), key = cmd.cmd_id, kind = "COMMAND")
        val id = db.insert(row)
        if (id < 0) return db.duplicate(row.dedup)?.text == row.text
        enqueue(row.copy(id = id).signal())
        return true
    }
    private suspend fun enqueue(signal: Signal) {
        if (signal.kind == "NOTIFICATION" || signal.kind == "DEMO") merge.offer(signal)
        else submit(listOf(signal))
    }
    private fun submit(rows: List<Signal>) {
        val first = rows.first()
        val id = "t_" + UUID.randomUUID().toString().replace("-", "")
        val ids = rows.map { it.id }
        lanes.submit(first.laneKey) {
            val start = System.currentTimeMillis()
            if (!db.claim(ids, id, "已合并 ${rows.size} 条")) return@submit
            val trace = TaskTrace()
            try {
                val result = withinAgentDeadline { process(rows, id, trace) }
                val timing = "等待 ${start - first.timestamp}ms · 执行 ${System.currentTimeMillis() - start}ms"
                val log = (listOf("${result.note} · $timing") + trace.steps).joinToString("\n")
                db.finish(ids, result.state, id, log, result.transfer)
                if (result.transfer != null) box.wake()
                forgetMedia(rows)
            } catch (e: TimeoutCancellationException) { park(rows, id, "TIMEOUT", "操作或模型等待超时，请核对最后一步", trace) }
            catch (e: CancellationException) { throw e }
            catch (e: Park) { park(rows, id, e.reason, e.hint, trace) }
            catch (e: UiBlocked) { park(rows, id, "PARKED_VERIFY", e.message ?: "界面无法确认", trace) }
            catch (e: IOException) { park(rows, id, "NETWORK", e.javaClass.simpleName + " · " + (e.message ?: "网络不可用"), trace) }
            catch (e: Exception) {
                park(rows, id, "EXECUTION_ERROR", e.javaClass.simpleName + " · " + (e.message ?: "执行异常"), trace)
            }
        }
    }

    private suspend fun park(rows: List<Signal>, id: String, reason: String, hint: String, trace: TaskTrace = TaskTrace()) {
        val first = rows.first()
        val upload = first.kind == "FILE" && options.auto && reason != "PARKED_VERIFY" &&
            ((reason == "NEEDS_PC" && options.ui && trace.skill.isEmpty() &&
                trace.file?.str("status") == "available" && fileContext(box.drop, first) == trace.file) ||
             skills.firstOrNull { it.matches("FILE", first.packageName, first.text) }?.steps?.any {
                 it.action in setOf("upload_to_pc", "pc_rpc", "park")
             } == true)
        val transfer = if (first.kind == "DEMO") null else try {
            handoff.prepare(rows, id, reason, hint, trace, upload = upload)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // Even if an attachment cannot be staged, do not strand the job in RUNNING.
            handoff.compact(rows, id, reason, hint, e.javaClass.simpleName)
        }
        db.finish(rows.map { it.id }, "PARKED", id,
            (listOf("$reason · $hint") + trace.steps).joinToString("\n"), transfer)
        if (transfer != null) box.wake()
        forgetMedia(rows)
    }

    private fun forgetMedia(rows: List<Signal>) {
        rows.filter { it.kind == "NOTIFICATION" }.forEach { runCatching { box.media.forget(it.id) } }
    }

    private data class Outcome(val note: String, val transfer: Transfer? = null, val state: String = "DONE")

    private suspend fun process(rows: List<Signal>, id: String, trace: TaskTrace): Outcome {
        val rawLast = rows.last()
        if (rawLast.kind == "DEMO") return Outcome("演练合并 ${rows.size} 条 · 无外发")
        if (rawLast.kind != "FILE" && !options.accepts(rawLast.packageName)) throw Park("DISABLED", "应用未授权")
        val memory = db.memory(rawLast.memoryKey)
        val effectiveRows = if (rawLast.kind == "NOTIFICATION" && memory != null &&
            System.currentTimeMillis() - memory.savedAt < 600_000
        ) {
            val filtered = rows.filterNot { it.text == memory.lastReply }
            if (filtered.isEmpty()) return Outcome("已忽略回复回显")
            filtered
        } else rows
        val e = effectiveRows.last()
        val text = effectiveRows.joinToString("\n") { it.text }
        if (e.kind != "COMMAND" && Guard.sensitive(text)) throw Park("PARKED_VERIFY", "验证类内容已过滤")
        if (Guard.aboveLimit(text, options.limit)) throw Park("LIMIT", "超出设定金额")
        if (e.kind == "COMMAND") {
            val cmd = wire.decodeFromString<Command>(text)
            cmd.validate()
            if (!cmd.auto_execute) throw Park("MANUAL", "电脑指令关闭了自动执行")
            if (cmd.strategy == "AGENT_TASK") {
                if (!options.auto || !options.ui) throw Park("DISABLED", "请开启高自治模式以执行电脑委派任务")
                val initial = StewardService.activeDisplayId()
                if (options.workscreenOnly && initial <= 0) throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
                return uiLeases.getOrPut(initial) { Mutex() }.withLock {
                    val display = StewardService.activeDisplayId()
                    if (options.workscreenOnly && display <= 0) throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
                    val agent = AgentActions(uiFactory?.invoke() ?: ScreenTools(options, lanes), options.ui) { false }
                    val decision = brain.decide(listOf(cmd.reply_text), null, e.packageName, e.conversation,
                        display, agent, trace, "COMMAND", null)
                    when (decision.tool) {
                        "finish" -> {
                            val report = handoff.prepare(effectiveRows, id, "REPORT", decision.text, trace)
                            Outcome("任务完成，报告待上传电脑 · ${decision.text}", report, "PENDING_SYNC")
                        }
                        "ignore" -> {
                            val report = handoff.prepare(effectiveRows, id, "REPORT", "模型判断本次任务无需操作（ignore）", trace)
                            Outcome("模型忽略，回执待上传电脑", report, "PENDING_SYNC")
                        }
                        else -> throw Park("EXCEED_COMPLEXITY", decision.text.ifBlank { "需电脑处理" })
                    }
                }
            }
            return Outcome(reply(e, cmd.reply_text, cmd.strategy, cmd.attachments))
        }
        if (e.kind == "FILE") {
            trace.file = fileContext(box.drop, e)
            val info = checkNotNull(trace.file)
            if (info.str("status") != "available") throw Park("ATTACHMENT_ERROR", "文件不可读取或已移走")
            val expected = fileVersion(File(box.drop, e.key))
            if (db.eventKey(e.id) != expected) throw Park("ATTACHMENT_ERROR", "文件已被替换，等待新版本事件")
        }
        val skill = skills.firstOrNull { it.matches(e.kind, e.packageName, text) }
        if (skill != null) {
            trace.skill = skill.skill_id
            val steps = skill.steps
            val actions = steps.map { it.action }
            if (actions.first() == "ignore") return Outcome("规则忽略 · ${skill.skill_id}")
            if (actions.first() == "park") throw Park("MANUAL", "技能要求转交电脑")
            if ("upload_to_pc" in actions || "pc_rpc" in actions) {
                if (!options.auto) throw Park("DISABLED", "未启用自动执行")
                val upload = "upload_to_pc" in actions
                if (upload && e.kind != "FILE") throw Park("NEEDS_PC_FILE", "请将待处理文件放入授权目录")
                require(actions == listOf("upload_to_pc") || actions == listOf("upload_to_pc", "pc_rpc") ||
                    actions == listOf("pc_rpc"))
                val rpc = steps.singleOrNull { it.action == "pc_rpc" }
                rpc?.validate()
                trace.steps += actions.joinToString(" → ") + (rpc?.endpoint?.let { " $it" } ?: "")
                val transfer = handoff.prepare(effectiveRows, id, "NEEDS_PC_FILE", "处理附件", trace,
                    upload = upload || e.kind == "FILE", rpc = rpc)
                if (e.kind == "FILE" && transfer.localFile == null) throw Park("ATTACHMENT_ERROR", "无法准备附件")
                return Outcome("已加入电脑处理队列", transfer)
            }
            if (actions == listOf("reply") && e.kind == "NOTIFICATION") {
                return Outcome(reply(e, steps.single().text!!))
            }
            if (!options.auto || !options.ui || skill.trigger.package_name != e.packageName ||
                steps.map { it.display_id }.distinct().size != 1 || steps.size > 24 ||
                actions.any { it !in setOf("launch","click","type","tap","swipe","navigate") })
                throw Park("DISABLED", "请检查界面授权、目标包与技能动作组合")
            val screen = routes.displayFor(steps)
            if (options.workscreenOnly && screen <= 0) throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
            if (e.kind == "WINDOW" && e.key != screen.toString()) throw Park("DISABLED", "窗口与技能屏幕不一致")
            trace.steps += "技能 ${skill.skill_id} · 屏幕 #$screen · " + actions.joinToString(" → ")
            val hash = routes.run(e.packageName, screen, steps, !skill.fallback_llm.isNullOrBlank())
            return Outcome("技能 ${skill.skill_id} · 到达 $hash")
        }
        if (e.kind != "NOTIFICATION" && (!options.auto || !options.ui || e.kind !in setOf("FILE", "WINDOW")))
            return Outcome("未匹配技能，保留本地")
        if (!options.auto) throw Park("MANUAL", "观察模式，未调用模型或发送回复")
        val display = StewardService.activeDisplayId()
        if (e.kind == "WINDOW" && e.key != display.toString()) return Outcome("窗口不在当前工作屏")
        if (options.workscreenOnly && display <= 0 && e.kind == "WINDOW")
            throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
        val agent = AgentActions(uiFactory?.invoke() ?: ScreenTools(options, lanes), options.ui) { replyText ->
            if (e.kind != "NOTIFICATION" || !options.accepts(e.packageName))
                throw Park("NOT_AUTHORIZED", "事件没有可回复的通知会话")
            currentCoroutineContext().ensureActive()
            if (!handles.send(e, replyText, null)) false
            else {
                db.recordReply(e, replyText, "通知直回已提交")
                true
            }
        }
        val decision = brain.decide(effectiveRows.map { it.text }, memory?.lastReply, e.packageName, e.conversation,
            display, agent, trace, e.kind, trace.file)
        return when (decision.tool) {
            "finish" -> Outcome("任务完成 · ${decision.text}")
            "ignore" -> Outcome("模型忽略")
            else -> throw Park("EXCEED_COMPLEXITY", decision.text.ifBlank { "需电脑处理" })
        }
    }

    private suspend fun reply(e: Signal, text: String, strategy: String = "REMOTE_INPUT_OR_UI",
                              files: List<String> = emptyList()): String {
        if (!options.auto || !options.accepts(e.packageName)) throw Park("DISABLED", "自动回复未授权")
        if (Guard.sensitive(text) || Guard.aboveLimit(text, options.limit)) throw Park("PARKED_VERIFY", "回复触发限制")
        if (files.size > 1 || (files.isNotEmpty() && strategy == "UI"))
            throw Park("NEEDS_PC_FILE", "当前仅支持通知接口原子发送一个附件")
        val file = files.singleOrNull()?.let { box.attachment(it) }
        currentCoroutineContext().ensureActive()
        val channel = if (strategy != "UI" && handles.send(e, text, file)) "通知直回已提交"
        else {
            if (strategy == "REMOTE_INPUT" || !options.ui || file != null)
                throw Park("PARKED_VERIFY", "无可用通知直回句柄，未发送")
            val display = StewardService.activeDisplayId()
            if (options.workscreenOnly && display <= 0) throw Park("DISPLAY_REQUIRED", "独立工作屏未开启（已启用仅工作屏模式）")
            lanes.withDisplay(display) {
                if (StewardService.activeDisplayId() != display) throw Park("DISPLAY_CHANGED", "工作屏已切换")
                UiControl.reply(e.packageName, e.conversation, text, display)
            }
            "界面回复已提交"
        }
        db.recordReply(e, text, channel)
        return channel
    }
}
