package dev.steward.ui

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.steward.Guard
import dev.steward.Options
import dev.steward.StewardService
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

internal fun AccessibilityNodeInfo.checkInput() {
    if (isPassword || isPassword(inputType) ||
        (Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive) ||
        isEditable && (UiSemantics.requiresUser(hintText) || UiSemantics.requiresUser(contentDescription))
    ) throw UiVerification("敏感输入或验证页面需要本人操作")
}

internal fun AccessibilityNodeInfo.value(): String = if (isShowingHintText) "" else text?.toString().orEmpty()

internal class Target(
    val window: AccessibilityWindowInfo, val root: AccessibilityNodeInfo,
    val bounds: Rect, val visible: Region
)

/** Use the same selection rule for snapshots, node revalidation and external window events. */
internal fun selectTarget(pkg: String, displayId: Int, all: List<AccessibilityWindowInfo>): Target {
    val windows = all.filter { it.displayId == displayId }
    val preferred = windows.firstOrNull { it.isFocused && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?: windows.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

    fun visibleTarget(window: AccessibilityWindowInfo, root: AccessibilityNodeInfo): Target? {
        val bounds = Rect().also(window::getBoundsInScreen)
        if (bounds.isEmpty) return null
        val visible = Region().also(window::getRegionInScreen)
        if (!visible.op(bounds, Region.Op.INTERSECT)) return null
        for (other in windows) {
            if (other.layer > window.layer) {
                val covered = Region().also(other::getRegionInScreen)
                if (!visible.op(covered, Region.Op.DIFFERENCE)) return null
            }
        }
        return Target(window, root, bounds, visible)
    }

    if (preferred != null) {
        if (preferred.type != AccessibilityWindowInfo.TYPE_APPLICATION)
            throw UiBlocked("当前窗口不属于目标应用屏幕")
        val root = preferred.root ?: throw UiUnavailable("当前应用窗口尚未就绪")
        val foreground = root.packageName?.toString() ?: throw UiUnavailable("当前应用窗口尚未就绪")
        if (foreground != pkg) {
            if (!UiControl.permitted(foreground)) throw UiBlocked("前台应用未获授权")
            throw UiUnavailable("当前窗口已切换，请重新核对目标应用")
        }
        return visibleTarget(preferred, root) ?: throw UiUnavailable("当前窗口不可见")
    }

    // MagicOS retains both active and focused on display 0 while the user's other display is visible.
    if (displayId > 0) {
        for (candidate in windows.sortedByDescending { it.layer }) {
            if (candidate.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = candidate.root ?: continue
            if (root.packageName?.toString() != pkg) continue
            visibleTarget(candidate, root)?.let { return it }
        }
        throw UiUnavailable("工作屏上未找到该应用的可见窗口")
    }
    throw UiUnavailable("指定屏幕没有活动应用")
}

internal class Frame(
    val page: UiPage,
    val target: Target,
    val generation: Long,
    val stateGeneration: Long,
    val rows: List<UiItem>,
    val ids: Map<Int, UiItem>,
    val nodes: Map<Int, AccessibilityNodeInfo>
) {
    val at = SystemClock.elapsedRealtime()
    fun item(id: Int) = ids[id] ?: throw UiUnavailable("该编号不属于当前页")
}

class StewardAccessibility : AccessibilityService() {
    private val cache = ConcurrentHashMap<Int, Frame>()
    private val expiry = Handler(Looper.getMainLooper())
    private val activities = ConcurrentHashMap<Int, Pair<String, String>>()
    private val revisions = ConcurrentHashMap<Int, MutableStateFlow<Long>>()
    private val stateRevisions = ConcurrentHashMap<Int, MutableStateFlow<Long>>()

    private val windowSince = ConcurrentHashMap<Int, Long>()
    internal fun windowSinceMs(display: Int) = windowSince[display] ?: 0L

    internal fun changes(displayId: Int) = revisions.computeIfAbsent(displayId) { MutableStateFlow(0L) }
    internal fun stateChanges(displayId: Int) = stateRevisions.computeIfAbsent(displayId) { MutableStateFlow(0L) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        UiControl.service = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (!UiControl.permitted(pkg)) return
        val windows = windowsOnAllDisplays
        val reported = if (Build.VERSION.SDK_INT >= 33) event.displayId else -1
        for (i in 0 until windows.size()) {
            val displayId = windows.keyAt(i)
            if (reported >= 0 && displayId != reported) continue
            val candidates = windows.valueAt(i)
            val window = candidates.firstOrNull { it.displayId == displayId && it.id == event.windowId } ?: continue
            val seq = changes(displayId)
            seq.value += 1
            val stateEvent = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            if (stateEvent) {
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    // Accessibility timestamps use uptime. ImageReader arrival uses elapsed realtime.
                    val age = (SystemClock.uptimeMillis() - event.eventTime).coerceAtLeast(0L)
                    windowSince[displayId] = SystemClock.elapsedRealtime() - age
                }
                stateChanges(displayId).value += 1
                cache.remove(displayId)
            }
            if (!stateEvent && event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
            val name = event.className?.toString().orEmpty()
            val activityEvent = stateEvent && window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                isActivityClass(pkg, name)
            if (activityEvent) {
                if (displayId > 0) {
                    if (displayId != StewardService.activeDisplayId()) return
                    // A background window can be visible but inactive. Do not dispatch from a
                    // lower layer or a different package just because its event arrived last.
                    val selected = try { selectTarget(pkg, displayId, candidates) }
                    catch (_: UiBlocked) { return }
                    catch (_: RuntimeException) { return } // stale binder snapshots during app changes
                    if (selected.window.id != window.id) return
                }
                activities[displayId] = pkg to name
            }
            val external = activityEvent && window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                (window.isFocused || window.isActive || displayId > 0) &&
                UiControl.externalTransition(displayId, event.eventTime)
            UiControl.onWindow(pkg, activity(pkg, displayId), displayId, external)
            return
        }
    }

    private fun isActivityClass(pkg: String, name: String): Boolean {
        if (name.isBlank() || !name.contains('.')) return false
        if (name.startsWith("$pkg.")) return true
        val lower = name.lowercase()
        if (lower.startsWith("android.") || lower.startsWith("androidx.") ||
            lower.startsWith("com.android.internal.") || lower.startsWith("java.")) return false
        val simple = name.substringAfterLast('.')
        return simple.endsWith("Activity") || simple.endsWith("UI") ||
            (!simple.endsWith("Layout") && !simple.endsWith("View") && !simple.endsWith("Dialog") &&
                !simple.endsWith("PopupWindow") && !simple.endsWith("Toast"))
    }

    private fun activity(pkg: String, displayId: Int) =
        activities[displayId]?.takeIf { it.first == pkg }?.second ?: "Window"

    override fun onInterrupt() {
        cache.clear()
        expiry.removeCallbacksAndMessages(null)
        activities.clear()
        windowSince.clear()
        revisions.values.forEach { it.value += 1 }
        stateRevisions.values.forEach { it.value += 1 }
    }

    private fun detach() {
        if (UiControl.service === this) UiControl.service = null
        onInterrupt()
    }

    override fun onDestroy() {
        detach()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        detach()
        return super.onUnbind(intent)
    }

    internal fun ensureAllowed(pkg: String) {
        if (UiControl.service !== this || !UiControl.permitted(pkg)) throw UiBlocked("应用未获界面操作授权")
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) throw UiBlocked("设备已锁定")
    }

    private fun target(pkg: String, displayId: Int): Target {
        ensureAllowed(pkg)
        if (displayId != StewardService.activeDisplayId() ||
            getSystemService(DisplayManager::class.java).getDisplay(displayId)?.isValid != true
        ) throw UiBlocked("指定屏幕不可用")
        val windows = windowsOnAllDisplays[displayId] ?: throw UiUnavailable("指定屏幕的窗口尚未就绪")
        return selectTarget(pkg, displayId, windows)
    }

    /** No periodic read. Traverse only on a user-approved action, without retaining an event's text. */
    internal fun capture(pkg: String, displayId: Int, vision: Options? = null): Frame {
        cache.remove(displayId)
        val stateSeq = stateChanges(displayId).value
        val target = target(pkg, displayId)
        val root = target.root
        val nodes = mutableMapOf<Int, AccessibilityNodeInfo>()
        val rows = mutableListOf<UiItem>()
        val anchors = linkedSetOf<String>()
        val lists = hashSetOf<Int>()
        val cut = UiSemantics.walk(root, { it.childCount }, { node, index -> node.getChild(index) }) { node, slot, parent ->
            if (!node.isVisibleToUser || node.packageName?.toString() != pkg) return@walk false
            val rect = Rect().also(node::getBoundsInScreen)
            if (!rect.intersect(target.bounds) || rect.isEmpty || target.visible.quickReject(rect)) return@walk false
            node.checkInput()
            val label = if (node.isEditable) node.value() else node.value().ifBlank { node.contentDescription?.toString().orEmpty() }
            // Text is redacted on rendering. Pixels cannot be redacted by the text serializer.
            if (vision != null && (Guard.scrub(label, vision) != label || UiSemantics.redact(label) != label))
                throw UiBlocked("画面包含验证信息，未发送截图")
            val inList = parent in lists
            val type = node.className?.toString().orEmpty()
            if (inList || type.endsWith("RecyclerView") || type.endsWith("ListView") ||
                node.collectionInfo != null && node.isScrollable) lists += slot
            val anchor = node.viewIdResourceName.orEmpty()
            if (anchors.size < 12 && anchor.isNotBlank()) anchors += anchor
            val childCount = node.childCount
            val row = UiItem(
                slot, parent, childCount, label, node.hintText?.toString().orEmpty(), anchor,
                rect.centerX(), rect.centerY(), node.isClickable, node.isEditable, node.isScrollable,
                node.isHeading, node.isEnabled, inList, type.endsWith("Button"),
                node.contentDescription?.toString().orEmpty()
            )
            if (row.interactive) nodes[slot] = node
            rows += row
            true
        }
        val windowTitle = target.window.title?.toString().orEmpty()
        if (UiSemantics.isPaymentContext(rows, windowTitle)) {
            UiSemantics.checkLimit(rows, StewardService.runtime?.options?.limit, windowTitle)
        }
        val flat = UiSemantics.flatten(rows)
        val name = activity(pkg, displayId)
        val bounds = target.bounds
        UiSemantics.checkPage(flat, name, windowTitle, bounds.top, bounds.height(),
            root.className?.toString()?.endsWith("Dialog") == true)
        val ids = UiSemantics.select(flat, maxChars = 4800, maxItems = 120).mapIndexed { i, item -> i + 1 to item }.toMap()
        val summary = buildString {
            append("[Page] $pkg / $name (display=$displayId, " + bounds.width() + "x" + bounds.height() + ")")
            if (cut || ids.size < flat.size) append(" [partial]")
            ids.forEach { (id, row) -> append('\n').append(row.render(id)) }
        }
        if (stateSeq != stateChanges(displayId).value) throw UiUnavailable("读取期间页面发生变化")
        val finalSeq = changes(displayId).value
        val page = UiPage(pkg, name, displayId, anchors.toList(), summary, finalSeq, ids)
        val frame = Frame(page, target, finalSeq, stateSeq, UiSemantics.semanticRows(flat), ids, nodes)
        cache[displayId] = frame
        // A single expiry per capture. The callback holds no page or node reference.
        expiry.postDelayed({
            cache[displayId]?.let { old ->
                if (SystemClock.elapsedRealtime() - old.at >= 12_000) cache.remove(displayId, old)
            }
        }, 12_000L)
        return frame
    }

    /** A delayed AccessibilityEvent must not leave the same page usable for another action. */
    internal fun consume(frame: Frame) {
        val display = frame.page.displayId
        if (!cache.remove(display, frame) || stateChanges(display).value != frame.stateGeneration) {
            throw UiUnavailable("操作前页面已变化")
        }
    }

    internal fun current(page: UiPage): Frame {
        val frame = cache[page.displayId]
        if (frame == null || frame.page !== page ||
            SystemClock.elapsedRealtime() - frame.at > 12_000 ||
            stateChanges(page.displayId).value != frame.stateGeneration
        ) throw UiUnavailable("页面已更新，请重新读取")
        sameWindow(frame)
        return frame
    }

    internal fun sameWindow(frame: Frame): Target {
        val page = frame.page
        val selected = target(page.packageName, page.displayId)
        if (selected.window.id != frame.target.window.id || selected.bounds != frame.target.bounds) {
            throw UiUnavailable("窗口已切换")
        }
        return selected
    }

    internal fun live(frame: Frame, item: UiItem): AccessibilityNodeInfo {
        val visible = sameWindow(frame).visible
        val node = frame.nodes[item.slot] ?: throw UiUnavailable("无法操作该节点")
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled ||
            node.windowId != frame.target.window.id || node.packageName?.toString() != frame.page.packageName ||
            node.viewIdResourceName.orEmpty() != item.anchor
        ) throw UiUnavailable("节点已失效")
        node.checkInput()
        val bounds = Rect().also(node::getBoundsInScreen)
        if (!bounds.contains(item.x, item.y) || !visible.contains(item.x, item.y)) throw UiUnavailable("目标已移动或被遮挡")
        return node
    }
}
