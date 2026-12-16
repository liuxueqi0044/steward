package dev.steward

import dev.steward.core.*
import dev.steward.ui.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.withTimeout
import android.os.SystemClock

/** Replay only exact semantic clicks learned from a previous successful local skill. */
class Routes(private val db: Ledger, private val lanes: NonBlockingLaneScheduler, private val brain: DecisionEngine,
             private val limit: Double? = null, private val active: () -> Int = { StewardService.activeDisplayId() }) {
    internal var writes: ActionLedger? = null
    private fun state(p: UiPage) = Topology.fingerprint(p.packageName, p.activity, p.anchors)
    fun displayFor(steps: List<Step>): Int {
        val current = active()
        if (steps.any { it.display_id != 0 && it.display_id != current })
            throw Park("DISPLAY_CHANGED", "技能所需的工作屏当前不可用")
        return current
    }
    private suspend fun checkedPage(pkg: String, display: Int): UiPage {
        if (display != active()) throw Park("DISPLAY_CHANGED", "工作屏已切换")
        val page = UiControl.snapshot(pkg, display)
        if (Guard.aboveLimit(page.text, limit)) throw Park("LIMIT", "当前页面超出设定金额")
        writes?.observed(page)
        return page
    }
    suspend fun run(pkg: String, display: Int, steps: List<Step>, fallback: Boolean): String {
        try {
            return replay(pkg, display, steps)
        } catch (e: Park) {
            val step = steps.singleOrNull()
            if (e.reason != "NO_ROUTE" || !fallback || step?.action != "navigate" || step.allowed_labels.isEmpty()) throw e
            return explore(pkg, display, step)
        }
    }

    private suspend fun explore(pkg: String, display: Int, step: Step): String {
        val candidates = mutableListOf<Transition>()
        val guard = StallGuard()
        val visited = mutableSetOf<Pair<String, String>>()
        repeat(5) {
            val (before, labels) = lanes.withDisplay(display) {
                val page = checkedPage(pkg, display)
                state(page) to UiControl.buttons(page, step.allowed_labels)
            }
            if (before == step.target_state) return before
            if (it == 0) guard.observe(before)
            // No display lock while the API request is in flight.
            val chosen = brain.chooseLabel(step.label!!, labels.filter { before to it !in visited },
                candidates.map { it.intent_label })
            visited += before to chosen
            val to = lanes.withDisplay(display) {
                val live = checkedPage(pkg, display)
                if (state(live) != before || chosen !in UiControl.buttons(live, step.allowed_labels))
                    throw UiBlocked("决策期间页面已切换")
                val start = SystemClock.elapsedRealtime()
                val click = Step("click", label = chosen, display_id = display)
                val after = state(execute(live, click))
                if (after != before) candidates += Transition(before, chosen,
                    wire.encodeToString(click.copy(target_state = after)), after, 1,
                    (SystemClock.elapsedRealtime() - start).toDouble(), pkg)
                after
            }
            if (to == step.target_state) {
                candidates.forEach { db.learn(it) }
                return to
            }
            if (guard.observe(to)) throw Park("PARKED_STALL", "导航连续三次无进展")
        }
        throw Park("NO_ROUTE", "未在五步内到达目标，候选路径未保存")
    }

    private suspend fun replay(pkg: String, display: Int, steps: List<Step>): String =
        lanes.withDisplay(display) {
            withTimeout(20_000L) {
                val guard = StallGuard()
                var last: String? = null
                for (step in steps) {
                    if (display != active()) throw Park("DISPLAY_CHANGED", "工作屏已切换")
                    if (step.action == "launch") {
                        UiControl.launch(pkg, step.uri, display)
                        // A single settle interval after launch, never a background polling loop.
                        kotlinx.coroutines.delay(450)
                        continue
                    }
                    val page = checkedPage(pkg, display)
                    val from = state(page)
                    if (last == null) guard.observe(from)
                    val after = if (step.action == "navigate") {
                        val edges = db.edges(pkg).filter { step.allowed_labels.isEmpty() || it.intent_label in step.allowed_labels }.map { it.edge() }
                        val path = Topology.shortestPath(from, step.target_state!!, edges)
                            ?: throw Park("NO_ROUTE", "缺少已验证路径，起点 $from")
                        var current = page
                        for (edge in path) {
                            val click = wire.decodeFromString<Step>(edge.actionJson)
                            click.validate()
                            if (click.action != "click" || click.target_state != edge.to || state(current) != edge.from)
                                throw UiBlocked("拓扑起点失效")
                            current = execute(current, click.copy(display_id = display), edge.to)
                        }
                        current
                    } else execute(page, step)
                    last = state(after)
                    if (guard.observe(last)) throw Park("PARKED_STALL", "连续三次页面状态没有推进")
                }
                last ?: state(checkedPage(pkg, display))
            }
        }

    private suspend fun execute(page: UiPage, step: Step, expected: String? = null): UiPage {
        val begin = SystemClock.elapsedRealtime()
        if (page.displayId != active()) throw Park("DISPLAY_CHANGED", "工作屏已切换")
        if (Guard.aboveLimit(step.text.orEmpty(), limit)) throw Park("LIMIT", "技能输入超过设定金额")
        if (Guard.sensitive(step.text.orEmpty())) throw Park("PARKED_VERIFY", "技能输入包含验证信息")
        when (step.action) {
            "click" -> {
                val id = UiControl.resolve(page, step.label!!, step.id)
                val entry = writes?.submission(page, "click_node", buildJsonObject { put("id", id) }, id)
                UiControl.click(page, id)
                if (entry != null) writes?.submitted(entry)
            }
            "type" -> {
                UiControl.type(page, UiControl.resolve(page, step.label!!, step.id), step.text!!)
                writes?.typed(page, step.text)
            }
            "tap" -> {
                val entry = writes?.submission(page, "tap", buildJsonObject { put("x", step.x!!); put("y", step.y!!) })
                UiControl.tap(page, step.x!!, step.y!!)
                if (entry != null) writes?.submitted(entry)
            }
            "swipe" -> UiControl.swipe(page, step.x!!, step.y!!, step.to_x!!, step.to_y!!)
            else -> throw UiBlocked("无法执行该界面动作")
        }
        UiControl.awaitChange(page)
        val after = checkedPage(page.packageName, page.displayId)
        val from = state(page)
        val to = state(after)
        val target = expected ?: step.target_state
        if (target != null && to != target) throw UiBlocked("应用页面已改变，停止重放")
        if (step.action == "click" && from != to && step.target_state == to) {
            db.learn(Transition(from, step.label!!, wire.encodeToString(step.copy(id = null)), to,
                1, (SystemClock.elapsedRealtime() - begin).toDouble(), page.packageName))
        }
        return after
    }
}
