@file:Suppress("DEPRECATION")
package dev.steward.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.steward.StewardService
import dev.steward.ScreenTools
import dev.steward.Options
import dev.steward.core.NonBlockingLaneScheduler
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reproduce the MagicOS topology: main display has focus, workspace has neither flag. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackgroundWindowTest {
    private val pkg = "com.example.im"
    private val full = Rect(0, 0, 1440, 2560)
    private fun window(
        id: Int, display: Int = 7, layer: Int = 1, owner: String? = pkg,
        area: Rect = full, focused: Boolean = false, active: Boolean = false,
        type: Int = AccessibilityWindowInfo.TYPE_APPLICATION, edit: Boolean = false,
        password: Boolean = false, sensitive: Boolean = false, label: String? = null
    ): AccessibilityWindowInfo {
        val window = AccessibilityWindowInfo.obtain()
        val shadow = shadowOf(window)
        shadow.setId(id)
        shadow.setDisplayId(display)
        shadow.setLayer(layer)
        shadow.setType(type)
        shadow.setFocused(focused)
        shadow.setActive(active)
        shadow.setBoundsInScreen(area)
        // Only the test double needs the platform's region setter, absent from the SDK stubs.
        window.javaClass.getMethod("setRegionInScreen", Region::class.java).invoke(window, Region(area))
        if (owner != null) {
            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = owner
                className = if (edit) "android.widget.EditText" else "android.widget.Button"
                text = label ?: if (edit) "" else "工作屏按钮"
                isPassword = password
                if (sensitive) isAccessibilityDataSensitive = true
                isVisibleToUser = true
                isEnabled = true
                isClickable = !edit
                isEditable = edit
                isFocused = false
                setBoundsInScreen(area)
            }
            shadowOf(root).setAccessibilityWindowInfo(window)
            shadowOf(root).setRefreshReturnValue(true)
            shadow.setRoot(root)
        }
        return window
    }

    @Test fun unfocusedWindowOnSevenIsSelectedWhileZeroOwnsTheFocus() {
        val main = window(1, display = 0, layer = 99, focused = true, active = true)
        val work = window(70)
        assertFalse(work.isFocused)
        assertFalse(work.isActive)
        val actual = selectTarget(pkg, 7, listOf(main, work))
        assertEquals(70, actual.window.id)
        assertEquals(7, actual.window.displayId)
        assertEquals(full, actual.bounds)
        assertTrue(actual.visible.contains(720, 1280))
    }

    @Test fun unfocusedFallbackNeverRunsOnPrimaryOrForForeignPackages() {
        assertThrows(UiUnavailable::class.java) { selectTarget(pkg, 0, listOf(window(1, display = 0))) }
        val wrong = listOf(window(2, owner = "com.other.im"), window(3, owner = null),
            window(4, type = AccessibilityWindowInfo.TYPE_INPUT_METHOD), window(5, display = 9))
        assertThrows(UiUnavailable::class.java) { selectTarget(pkg, 7, wrong) }
    }

    @Test fun layerOrderIsIndependentOfCollectionOrderAndCoveredRegionsAreExcluded() {
        val lower = window(71, layer = 1)
        val upper = window(72, layer = 8, area = Rect(0, 0, 900, 1600))
        val mask = window(73, layer = 10, owner = "com.other", area = Rect(0, 0, 350, 1600))
        val blank = window(74, layer = 12, area = Rect())
        for (list in listOf(listOf(lower, mask, upper, blank), listOf(blank, upper, lower, mask))) {
            val chosen = selectTarget(pkg, 7, list)
            assertEquals(72, chosen.window.id)
            assertFalse(chosen.visible.contains(30, 50))
            assertTrue(chosen.visible.contains(500, 50))
        }
        val covered = window(75, layer = 20, owner = "com.other", area = Rect(0, 0, 900, 1600))
        assertEquals(71, selectTarget(pkg, 7, listOf(lower, upper, covered)).window.id)
        assertThrows(UiUnavailable::class.java) {
            selectTarget(pkg, 7, listOf(lower, window(76, layer = 50, owner = "com.other")))
        }
    }

    @Test fun focusThenActiveStillWinAndNoFallbackBehindSystemDialog() {
        val active = window(61, layer = 1, active = true)
        val focused = window(62, layer = 2, focused = true, area = Rect(0, 0, 900, 1000))
        val higher = window(63, layer = 6, area = Rect(0, 0, 100, 100))
        assertEquals(62, selectTarget(pkg, 7, listOf(higher, active, focused)).window.id)
        assertEquals(61, selectTarget(pkg, 7, listOf(higher, active)).window.id)
        val system = window(64, layer = 8, type = AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        assertThrows(UiBlocked::class.java) { selectTarget(pkg, 7, listOf(system, active, higher)) }
        val other = window(65, layer = 9, owner = "com.unauthorized", active = true)
        assertThrows(UiBlocked::class.java) { selectTarget(pkg, 7, listOf(other, higher)) }
    }

    private fun withService(test: (StewardAccessibility, Int) -> Unit) {
        val fg = Robolectric.buildService(StewardService::class.java).create()
        val service = Robolectric.buildService(StewardAccessibility::class.java).create()
        val oldPolicy = UiControl.allowed
        val oldCallback = UiControl.onWindow
        try {
            val session = checkNotNull(StewardService.workDisplay)
            session.start(false)
            val display = checkNotNull(session.id)
            assertTrue(display > 0)
            UiControl.allowed = { it == pkg }
            UiControl.service = service.get()
            shadowOf(service.get()).setWindowsOnDisplay(0, listOf(window(1, display = 0, focused = true, active = true)))
            test(service.get(), display)
        } finally {
            UiControl.onWindow = oldCallback
            UiControl.allowed = oldPolicy
            service.destroy()
            fg.destroy()
        }
    }

    private fun event(display: Int, id: Int, type: Int) = AccessibilityEvent.obtain(type).apply {
        packageName = pkg
        className = "$pkg.ChatActivity"
        eventTime = 9_000_000
        javaClass.getMethod("setWindowId", Integer.TYPE).invoke(this, id)
        javaClass.getMethod("setDisplayId", Integer.TYPE).invoke(this, display)
    }

    @Test fun stateClickAndTextEventsBelongOnlyToTheSelectedBackgroundDisplay() = withService { service, display ->
        val high = window(81, display, 5)
        val low = window(80, display, 1)
        shadowOf(service).setWindowsOnDisplay(display, listOf(low, high))
        val calls = mutableListOf<String>()
        UiControl.onWindow = { owner, activity, d, external -> calls += "$owner|$activity|$d|$external" }
        service.onAccessibilityEvent(event(display, 80, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        assertTrue(calls.isEmpty())
        service.onAccessibilityEvent(event(display, 81, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        assertEquals(listOf("$pkg|$pkg.ChatActivity|$display|true"), calls)
        val seq = service.changes(display).value
        service.onAccessibilityEvent(event(display, 81, AccessibilityEvent.TYPE_VIEW_CLICKED))
        service.onAccessibilityEvent(event(display, 81, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED))
        assertEquals(seq + 2, service.changes(display).value)
        assertEquals(0L, service.changes(0).value)
        assertEquals(1, calls.size)
    }

    @Test fun snapshotAndNodeClickUseTheUnfocusedWorkspaceAndStopOnWindowChanges() = withService { service, display ->
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(91, display)))
        runBlocking {
            val page = UiControl.snapshot(pkg, display)
            assertTrue(page.text, page.text.contains("工作屏按钮"))
            val node = service.current(page).nodes.values.single()
            shadowOf(node).setRefreshReturnValue(true)
            val actions = mutableListOf<Int>()
            shadowOf(node).setOnPerformActionListener { code, _ -> actions += code; true }
            UiControl.click(page, 1)
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), actions)
            val previous = UiControl.snapshot(pkg, display)
            shadowOf(service).setWindowsOnDisplay(display, listOf(window(92, display)))
            try { UiControl.click(previous, 1); fail("stale window") }
            catch (_: UiUnavailable) { }
            assertEquals(1, actions.size)
        }
    }

    @Test fun launchReusesVisibleWorkspaceWithoutAnotherSystemStart() = withService { service, display ->
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(94, display)))
        runBlocking {
            val options = Options(packages = setOf(pkg), auto = true, ui = true)
            val tools = ScreenTools(options, NonBlockingLaneScheduler(this)) { display }
            val result = tools.perform("launch_app", buildJsonObject { put("package_name", pkg) })
            assertTrue(result.text, result.text.contains("目标应用已在工作屏"))
            assertTrue(result.text.contains("工作屏按钮"))
            assertTrue(result.replan)
        }
    }

    @Test fun editableUsesVerifiedSetTextWithoutMovingWindowFocusOrUsingMainIme() = withService { service, display ->
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(93, display, edit = true)))
        runBlocking {
            val page = UiControl.snapshot(pkg, display)
            val edit = service.current(page).nodes.values.single()
            assertFalse(edit.isFocused)
            shadowOf(edit).setRefreshReturnValue(true)
            val actions = mutableListOf<Int>()
            shadowOf(edit).setOnPerformActionListener { code, args ->
                actions += code
                if (code == AccessibilityNodeInfo.ACTION_SET_TEXT)
                    edit.text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                true
            }
            UiControl.type(page, 1, "工作屏中文测试")
            assertEquals("工作屏中文测试", edit.text.toString())
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), actions)
        }
    }

    @Test fun marksUseLogicalCoordinatesAndMasksExcludeTheKeyboard() {
        assertEquals(RectF(60f, 140f, 300f, 410f),
            ScreenMarks.project(Rect(120, 280, 600, 820), 720, 1280))
        assertEquals(RectF(0f, 0f, 720f, 1280f), ScreenMarks.project(full, 720, 1280))
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val visible = Region(full)
        visible.op(Rect(0, 1900, 1440, 2560), Region.Op.DIFFERENCE)
        visible.op(Rect(1000, 500, 1240, 750), Region.Op.DIFFERENCE)
        ScreenMarks.draw(bitmap, visible, listOf(Mark(28, Rect(120, 280, 600, 820))))
        assertEquals(Color.WHITE, bitmap.getPixel(270, 350))
        assertNotEquals(Color.WHITE, bitmap.getPixel(64, 144))
        assertNotEquals(Color.WHITE, bitmap.getPixel(60, 300))
        assertNotEquals(Color.WHITE, bitmap.getPixel(550, 320))
        assertNotEquals(Color.WHITE, bitmap.getPixel(360, 1150))
        assertNotEquals(Color.WHITE, bitmap.getPixel(361, 4))
        bitmap.recycle()
    }

    @Test fun marksUseTheUnfocusedWindowsRealIdsAndReturnBoundedJpeg() = withService { service, display ->
        val target = window(120, display, area = Rect(80, 280, 1200, 1800))
        shadowOf(service).setWindowsOnDisplay(display, listOf(target))
        val image = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        val noise = java.util.Random(166)
        image.setPixels(IntArray(720 * 1280) { noise.nextInt() or Color.BLACK }, 0, 720, 0, 0, 720, 1280)
        val result = service.markedFrame(pkg, display, Options()) { image }
        assertTrue(image.isRecycled)
        assertEquals(1, result.count)
        assertTrue(result.page.text.contains("[#1]"))
        assertTrue(result.receipt().contains("1440×2560"))
        assertEquals("工作屏按钮", service.current(result.page).item(1).label)
        assertTrue(result.jpeg.size in 1..350*1024)
        assertEquals(0xff, result.jpeg[0].toInt() and 0xff)
        assertEquals(0xd8, result.jpeg[1].toInt() and 0xff)
        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertEquals(720, decoded.width)
        assertEquals(1280, decoded.height)
        decoded.recycle()
    }

    @Test fun protectedOrMainScreensNeverReadPixelsAndNoFrameIsRecoverable() = withService { service, display ->
        for (protected in listOf(window(121, display, edit = true, password = true),
            window(122, display, edit = true, sensitive = true), window(123, display, label = "确认支付"),
            window(124, display, label = "验证码为：123456"))) {
            shadowOf(service).setWindowsOnDisplay(display, listOf(protected))
            val failure = assertThrows(UiBlocked::class.java) {
                service.markedFrame(pkg, display, Options()) { error("Protected image was read") }
            }
            assertFalse(failure is UiUnavailable)
        }
        assertThrows(UiUnavailable::class.java) {
            service.markedFrame(pkg, 0, Options()) { error("Never read display zero") }
        }
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(125, display)))
        assertThrows(UiUnavailable::class.java) { service.markedFrame(pkg, display, Options()) { null } }
    }

    @Test fun changedWindowDuringCaptureDiscardsAndRecyclesTheImage() = withService { service, display ->
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(126, display)))
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        assertThrows(UiUnavailable::class.java) {
            service.markedFrame(pkg, display, Options()) {
                shadowOf(service).setWindowsOnDisplay(display, listOf(window(127, display)))
                bitmap
            }
        }
        assertTrue(bitmap.isRecycled)
    }

    @Test fun aSameWindowRefreshRechecksSensitiveInputsWithoutRejectingNormalChanges() = withService { service, display ->
        val shadow = shadowOf(service)
        for (protected in listOf(false, true)) {
            shadow.setWindowsOnDisplay(display, listOf(window(130, display)))
            val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
            val result = runCatching {
                service.markedFrame(pkg, display, Options()) {
                    shadow.setWindowsOnDisplay(display, listOf(window(130, display, edit = protected,
                        password = protected, label = "刷新后的内容")))
                    service.changes(display).value++
                    bitmap
                }
            }
            if (protected) {
                assertTrue(result.exceptionOrNull() is UiBlocked)
                assertFalse(result.exceptionOrNull() is UiUnavailable)
            } else assertTrue(result.getOrThrow().page.text.contains("刷新后的内容"))
            assertTrue(bitmap.isRecycled)
        }
    }
}
