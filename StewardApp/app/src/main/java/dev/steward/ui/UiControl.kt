package dev.steward.ui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityOptions
import android.app.ActivityManager
import dev.steward.DisplaySession
import dev.steward.StewardService
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Path
import android.graphics.Region
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.steward.core.validDeepLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object UiControl {
    @Volatile var allowed: (String) -> Boolean = { false }
    @Volatile var overwriteDraft: Boolean = false
    @Volatile var onWindow: (String, String, Int, Boolean) -> Unit = { _, _, _, _ -> }
    private val actionUntil = ConcurrentHashMap<Int, Long>()
    // A state-change caused by our own actions is feedback, not a new autonomous task.
    internal fun externalTransition(display: Int, time: Long): Boolean = time > (actionUntil[display] ?: -1L)
    @Volatile internal var service: StewardAccessibility? = null
    val connected: Boolean get() = service != null
    private val screens = ConcurrentHashMap<Int, Mutex>()
    private val excluded = setOf(
        "android", "com.android.systemui", "com.android.settings",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller"
    )

    internal fun permitted(pkg: String) =
        pkg.isNotBlank() && pkg != service?.packageName && pkg !in excluded && allowed(pkg)

    internal suspend fun <T> run(
        pkg: String, displayId: Int, mutating: Boolean = false, operation: suspend StewardAccessibility.() -> T
    ): T = withContext(Dispatchers.IO) {
        if (displayId < 0 || !permitted(pkg)) throw UiBlocked("未授权该应用或屏幕不可用")
        screens.computeIfAbsent(displayId) { Mutex() }.withLock {
            val session = service ?: throw UiBlocked("请先开启 Steward 无障碍服务")
            try {
                session.ensureAllowed(pkg)
                if (mutating) actionUntil[displayId] = Long.MAX_VALUE
                try { session.operation() }
                finally {
                    if (mutating) actionUntil[displayId] = SystemClock.uptimeMillis() + 2_000L
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: dev.steward.Park) {
                throw e
            } catch (e: UiBlocked) {
                throw e
            } catch (e: SecurityException) {
                throw UiBlocked("系统拒绝访问当前界面，请核对权限", e)
            } catch (e: Exception) {
                if (!mutating) throw UiUnavailable("暂时无法读取界面（${e.javaClass.simpleName}）")
                throw UiUnconfirmed("界面操作结果未确认，请核对结果，禁止重复提交（${e.javaClass.simpleName}）", e)
            }
        }
    }

    suspend fun snapshot(pkg: String, displayId: Int = 0): UiPage =
        run(pkg, displayId) { capture(pkg, displayId).page }

    suspend fun resolve(page: UiPage, label: String, id: Int? = null): Int =
        run(page.packageName, page.displayId) {
            val frame = current(page)
            UiSemantics.resolve(frame.rows, frame.ids, label, id)
        }

    suspend fun buttons(page: UiPage, allowed: List<String>): List<String> =
        run(page.packageName, page.displayId) {
            val frame = current(page)
            allowed.distinct().filter { label -> UiSemantics.uniqueButton(frame.rows, frame.ids, label) }
        }

    suspend fun awaitChange(page: UiPage, timeoutMs: Long = 1000) {
        val session = service ?: throw UiBlocked("无障碍服务已关闭")
        session.ensureAllowed(page.packageName)
        withTimeoutOrNull(timeoutMs) {
            session.changes(page.displayId).first { it != page.generation }
        }
    }

    suspend fun click(page: UiPage, id: Int) = run(page.packageName, page.displayId, mutating = true) {
        val frame = current(page)
        activate(frame, frame.item(id))
    }

    /** GLOBAL_ACTION_BACK cannot specify a display. Prefer the page's own Back button. */
    suspend fun back(page: UiPage) = back(page, DisplaySession::backIfRemote)

    internal suspend fun back(
        page: UiPage, sendKey: DisplaySession.(String, Int) -> Boolean
    ) = run(page.packageName, page.displayId, mutating = true) {
        val frame = current(page)
        val bounds = frame.target.bounds
        val up = frame.rows.singleOrNull {
            it.button && it.enabled && !it.inList && it.y - bounds.top in 0..bounds.height() / 5 &&
                it.label.trim().lowercase() in setOf("返回", "后退", "向上导航", "back", "navigate up")
        }
        if (up != null) return@run activate(frame, up)
        if (page.displayId != android.view.Display.DEFAULT_DISPLAY) {
            // A key targets the display, not a particular accessibility node. On MagicOS a
            // workspace may have no focus flags, but it must still have this app on top.
            val displayId = page.displayId
            val screen = StewardService.workDisplay ?: throw UiBlocked("工作屏已释放")
            if (displayId <= 0 || displayId != screen.id) throw UiBlocked("工作屏已切换")
            val windows = windowsOnAllDisplays[displayId] ?: throw UiUnavailable("工作屏窗口尚未就绪")
            val target = selectTarget(page.packageName, displayId, windows)
            val covered = windows.any {
                it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.id != target.window.id && it.layer >= target.window.layer
            }
            if (covered || target.bounds != bounds ||
                target.window.id != frame.target.window.id || target.root.windowId != target.window.id
            ) throw UiUnavailable("无法核对工作屏最上层窗口，未执行返回")
            ensureAllowed(page.packageName)
            consume(frame)
            if (!screen.sendKey(page.packageName, displayId))
                throw UiUnavailable("本地工作屏没有可核验的返回按钮，未执行返回")
            return@run
        }
        val windows = windowsOnAllDisplays
        val focused = (0 until windows.size()).flatMap { windows.valueAt(it) }.filter { it.isFocused }
        val selected = focused.singleOrNull()
        if (selected == null || !selected.isActive || selected.displayId != page.displayId ||
            selected.id != frame.target.window.id || rootInActiveWindow?.windowId != selected.id) {
            throw UiUnavailable("返回操作未执行，请重新核对目标窗口")
        }
        if (page.displayId != StewardService.activeDisplayId()) throw UiBlocked("工作屏已切换")
        consume(frame)
        if (!performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) throw UiUnavailable("系统未接受返回")
    }

    private fun StewardAccessibility.activate(frame: Frame, item: UiItem) {
        val node = live(frame, item)
        if (!item.button || !node.isClickable) throw UiUnavailable("控件不可点击")
        consume(frame)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw UiUnavailable("系统未接受点击")
    }

    suspend fun type(page: UiPage, id: Int, text: String) = run(page.packageName, page.displayId, mutating = true) {
        val frame = current(page)
        enter(frame, frame.item(id), text, null)
    }

    /** A reply never navigates by fuzzy name. Require the same header and editor before and after typing. */
    suspend fun reply(pkg: String, conversation: String, text: String, displayId: Int = 0) = run(pkg, displayId, mutating = true) {
        val before = capture(pkg, displayId)
        val editor = before.editor(conversation, "", overwriteDraft)
        enter(before, editor, text, conversation)
        afterInput {
            val after = capture(pkg, displayId)
            val filled = after.editor(conversation, text)
            if (before.nodes[editor.slot] != after.nodes[filled.slot]) throw UiBlocked("输入期间切换了会话")
            activate(after, UiSemantics.sendButton(after.rows, filled, after.target.bounds.height()))
        }
    }

    // A stale window after a write attempt is not evidence that the write never happened.
    private fun <T> afterInput(block: () -> T): T = try {
        block()
    } catch (e: UiUnavailable) {
        throw UiUnconfirmed("已尝试输入，需核对结果，禁止重复提交（${e.message}）", e)
    }

    private fun Frame.editor(conversation: String, draft: String, replace: Boolean = false) =
        UiSemantics.editor(rows, conversation, draft, target.bounds.top, target.bounds.height(), replace)

    private fun normalizeTyped(s: String): String =
        s.replace(Regex("[\\uFFFC\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]"), "")
            .replace('\u00A0', ' ')
            .trim()

    /** Snapshot the original value and never overwrite changes made during an attempt. */
    private suspend fun StewardAccessibility.enter(frame: Frame, item: UiItem, text: String, conversation: String?) {
        val pkg = frame.page.packageName
        val displayId = frame.page.displayId
        val revision = changes(displayId)
        val original = live(frame, item)
        val draft = original.value()
        val replace = (conversation == null || overwriteDraft) && draft.isNotEmpty()
        if (text.isBlank() || text.length > 4096) throw UiUnavailable("输入文字为空或过长")
        if (!item.edit || !original.isEditable) throw UiUnavailable("目标控件不可编辑")
        if (!replace && draft.isNotEmpty()) throw UiUnavailable("输入框已有草稿，本次未覆盖，请保留原文")
        if (draft != item.label || stateChanges(displayId).value != frame.stateGeneration)
            throw UiUnavailable("输入前页面或草稿已变化，请重新读取")

        suspend fun awaitChange(seq: Long) {
            withTimeoutOrNull(320L) { revision.first { it != seq } }
        }

        fun draftUnchanged(): Boolean {
            ensureAllowed(pkg)
            if (!original.refresh() || original.packageName?.toString() != pkg ||
                original.windowId != frame.target.window.id || !original.isEditable ||
                stateChanges(displayId).value != frame.stateGeneration) return false
            original.checkInput()
            return original.value() == draft
        }

        suspend fun confirmed(previous: Long): Boolean {
            ensureAllowed(pkg)
            if (!original.refresh()) throw UiUnconfirmed("输入框已失效")
            original.checkInput()
            if (normalizeTyped(original.value()) != normalizeTyped(text) || conversation != null) awaitChange(previous)
            if (!original.refresh() || original.packageName?.toString() != pkg || !original.isEditable) {
                throw UiUnconfirmed("输入结果无法核对")
            }
            original.checkInput()
            val actual = original.value()
            val normActual = normalizeTyped(actual)
            val normExpected = normalizeTyped(text)
            val normDraft = normalizeTyped(draft)
            return when {
                actual == text || normActual == normExpected -> true
                normActual.isEmpty() -> false
                normActual == normDraft -> false
                conversation == null -> true
                else -> throw UiBlocked("输入结果与预期不一致")
            }
        }

        fun focused(): AccessibilityNodeInfo = afterInput {
            val now = capture(pkg, displayId)
            val row = now.rows.singleOrNull { it.edit && now.nodes[it.slot] == original }
                ?: throw UiUnconfirmed("原输入框已不在当前页面")
            if (conversation != null && now.editor(conversation, "", replace) != row) throw UiBlocked("会话已变化")
            val node = live(now, row)
            if (!node.isFocused) throw UiUnconfirmed("无法安全定位输入框")
            if (node.value().isNotEmpty()) {
                if (!replace || (conversation != null && !overwriteDraft) || node.value() != draft) throw UiUnconfirmed("输入框草稿已变更")
                val selection = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, draft.length)
                }
                if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection) ||
                    !node.refresh() || !node.isFocused || node.value() != draft ||
                    node.textSelectionStart != 0 || node.textSelectionEnd != draft.length) {
                    throw UiUnconfirmed("无法完整选中原草稿，已停止输入")
                }
                node.checkInput()
            }
            node
        }

        var previous = revision.value
        val values = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        consume(frame)
        val accepted = original.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, values)
        if (accepted && confirmed(previous)) return
        if (!original.isFocused) {
            previous = revision.value
            if (!original.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                if (!accepted && draftUnchanged()) throw UiUnavailable("系统未接受输入，也未能聚焦输入框")
                throw UiUnconfirmed("已尝试输入，无法聚焦输入框，请核对结果")
            }
            awaitChange(previous)
        }
        val target = focused()
        previous = revision.value
        val pasted = withContext(Dispatchers.Main.immediate) {
            StewardIme.active?.paste(pkg, displayId, text) {
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } == true
        }
        if (pasted && confirmed(previous)) return
        focused()
        previous = revision.value
        val committed = withContext(Dispatchers.Main.immediate) {
            StewardIme.active?.commit(pkg, displayId, text) == true
        }
        if (!accepted && !pasted && !committed && draftUnchanged())
            throw UiUnavailable("系统和输入法均未接受输入，原文未变化")
        if (!committed || !confirmed(previous)) throw UiUnconfirmed("输入结果未确认，请检查输入法或手动核对")
    }

    suspend fun launch(pkg: String, uri: String? = null, displayId: Int = 0) = run(pkg, displayId, mutating = true) {
        val intent = if (uri == null) {
            packageManager.getLaunchIntentForPackage(pkg) ?: throw UiUnavailable("目标应用没有可用的启动入口")
        } else {
            if (!validDeepLink(uri)) throw UiBlocked("不支持该链接")
            Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        intent.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (displayId != StewardService.activeDisplayId()) throw UiBlocked("工作屏已切换")
        val component = intent.resolveActivity(packageManager) ?: throw UiUnavailable("找不到授权应用入口")
        if (component.packageName != pkg) throw UiBlocked("入口不属于授权应用")
        intent.component = component
        if (displayId > 0) {
            val screen = StewardService.workDisplay ?: throw UiBlocked("工作屏已释放")
            if (screen.launchIfRemote(intent, displayId)) return@run
            if (!getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(this, displayId, intent))
                throw UiUnavailable("该应用无法在当前工作屏启动，未执行启动")
        }
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        try {
            startActivity(intent, options.toBundle())
        } catch (_: ActivityNotFoundException) {
            throw UiUnavailable("应用入口已失效，未启动")
        }
    }

    suspend fun tap(page: UiPage, x: Int, y: Int) = gesture(page, x, y, x, y)
    suspend fun swipe(page: UiPage, x: Int, y: Int, toX: Int, toY: Int) =
        gesture(page, x, y, toX, toY)

    private suspend fun gesture(page: UiPage, x: Int, y: Int, toX: Int, toY: Int) =
        run(page.packageName, page.displayId, mutating = true) {
            val prior = current(page)
            val now = capture(page.packageName, page.displayId)
            val visible = now.target.visible
            if (now.page.activity != page.activity || now.page.anchors != page.anchors ||
                now.target.window.id != prior.target.window.id ||
                !visible.contains(x, y) || !visible.contains(toX, toY) ||
                Region(minOf(x, toX), minOf(y, toY), maxOf(x, toX) + 1, maxOf(y, toY) + 1)
                    .op(visible, Region.Op.DIFFERENCE)
            ) throw UiUnavailable("画面已变化或手势路径被遮挡")
            if (page.displayId != StewardService.activeDisplayId()) throw UiBlocked("工作屏已切换")
            consume(current(now.page))
            if (page.displayId > 0) {
                val screen = StewardService.workDisplay ?: throw UiBlocked("工作屏已释放")
                if (screen.touchIfRemote(page.packageName, page.displayId, x, y, toX, toY)) return@run
            }
            val swipe = x != toX || y != toY
            val path = Path().apply {
                moveTo(x.toFloat(), y.toFloat())
                if (swipe) lineTo(toX.toFloat(), toY.toFloat())
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, if (swipe) 300L else 55L)
            val gesture = GestureDescription.Builder().setDisplayId(page.displayId).addStroke(stroke).build()
            val ok = withTimeoutOrNull(2000L) {
                suspendCancellableCoroutine { result ->
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription) = result.resume(true)
                        override fun onCancelled(gestureDescription: GestureDescription) = result.resume(false)
                    }
                    if (!dispatchGesture(gesture, callback, null))
                        result.resumeWithException(UiUnavailable("系统未接受手势"))
                }
            }
            if (ok != true) throw UiUnconfirmed("系统取消手势或未及时返回结果")
        }
}
