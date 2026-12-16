@file:Suppress("DEPRECATION")
package dev.steward.ui

import android.graphics.Rect
import android.graphics.Region
import android.os.RemoteException
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.steward.StewardService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackTest {
    private val pkg = "com.example.im"
    private fun window(
        display: Int, id: Int = 12, owner: String = pkg, label: String = "页面",
        bounds: Rect = Rect(0, 0, 1440, 2560), layer: Int = 1, editor: Boolean = false
    ): AccessibilityWindowInfo {
        val window = AccessibilityWindowInfo.obtain()
        val w = shadowOf(window)
        w.setId(id)
        w.setDisplayId(display)
        w.setLayer(layer)
        w.setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        w.setActive(display == 0)
        w.setFocused(display == 0)
        w.setBoundsInScreen(bounds)
        window.javaClass.getMethod("setRegionInScreen", Region::class.java).invoke(window, Region(bounds))
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = owner
            className = if (editor) "android.widget.EditText" else "android.widget.Button"
            text = label
            isVisibleToUser = true
            isEnabled = true
            isClickable = !editor
            isEditable = editor
            isFocused = false
            setBoundsInScreen(Rect(bounds.left, bounds.top, bounds.left + 100, bounds.top + 100))
        }
        shadowOf(root).setAccessibilityWindowInfo(window)
        shadowOf(root).setRefreshReturnValue(true)
        w.setRoot(root)
        return window
    }

    /** The primary display owns focus throughout all of these operations. */
    private fun workspace(block: suspend (StewardAccessibility, Int) -> Unit) {
        val fg = Robolectric.buildService(StewardService::class.java).create()
        val service = Robolectric.buildService(StewardAccessibility::class.java).create()
        val previous = UiControl.allowed
        try {
            val screen = checkNotNull(StewardService.workDisplay)
            screen.start(false)
            val display = checkNotNull(screen.id)
            assertTrue(display > 0)
            UiControl.service = service.get()
            UiControl.allowed = { it == pkg }
            shadowOf(service.get()).setWindowsOnDisplay(0, listOf(window(0, id = 1)))
            shadowOf(service.get()).setWindowsOnDisplay(display, listOf(window(display)))
            runBlocking { block(service.get(), display) }
            assertTrue(shadowOf(service.get()).globalActionsPerformed.isEmpty())
        } finally {
            UiControl.allowed = previous
            service.destroy()
            fg.destroy()
        }
    }

    @Test fun verifiedButtonHasPriorityEvenIfClickIsRejected() = workspace { service, display ->
        shadowOf(service).setWindowsOnDisplay(display, listOf(window(display, label = "返回")))
        for (accepted in listOf(true, false)) {
            val page = UiControl.snapshot(pkg, display)
            val button = service.current(page).nodes.values.single()
            val actions = mutableListOf<Int>()
            shadowOf(button).setRefreshReturnValue(true)
            shadowOf(button).setOnPerformActionListener { action, _ -> actions += action; accepted }
            val result = runCatching { UiControl.back(page) { _, _ -> error("额外按键") } }
            if (accepted) result.getOrThrow() else assertTrue(result.exceptionOrNull() is UiUnavailable)
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), actions)
            assertTrue(runCatching { UiControl.back(page) }.exceptionOrNull() is UiUnavailable)
        }
    }

    @Test fun aMissingButtonPermitsOneScopedKeyAndConsumesItsSnapshot() = workspace { _, display ->
        val page = UiControl.snapshot(pkg, display)
        val calls = mutableListOf<Pair<String, Int>>()
        UiControl.back(page) { owner, id ->
            assertSame(StewardService.workDisplay, this)
            calls += owner to id
            true
        }
        val retry = runCatching { UiControl.back(page) { owner, id -> calls += owner to id; true } }
        assertTrue(retry.exceptionOrNull() is UiUnavailable)
        assertEquals(listOf(pkg to display), calls)
    }

    @Test fun ordinaryContentChangeDoesNotInvalidateBackButAWindowChangeDoes() = workspace { service, display ->
        var sent = 0
        val page = UiControl.snapshot(pkg, display)
        service.changes(display).value++
        UiControl.back(page) { _, _ -> sent++; true }
        val changed = UiControl.snapshot(pkg, display)
        service.stateChanges(display).value++
        val error = runCatching { UiControl.back(changed) { _, _ -> sent++; true } }.exceptionOrNull()
        assertTrue(error is UiUnavailable)
        assertEquals(1, sent)
    }

    @Test fun noLocalFallbackAndNoRetryAfterRemoteFailure() = workspace { _, display ->
        val local = UiControl.snapshot(pkg, display)
        val noRoute = runCatching { UiControl.back(local) }.exceptionOrNull()
        assertTrue(noRoute is UiUnavailable && noRoute.message.orEmpty().contains("本地工作屏"))
        val page = UiControl.snapshot(pkg, display)
        var calls = 0
        val error = runCatching { UiControl.back(page) { _, _ -> calls++; throw RemoteException() } }.exceptionOrNull()
        assertTrue(error is UiBlocked && error !is UiUnavailable)
        assertTrue(runCatching { UiControl.back(page) { _, _ -> calls++; true } }.exceptionOrNull() is UiUnavailable)
        assertEquals(1, calls)
    }

    @Test fun windowSwitchOcclusionAndRevocationAllPreventSendingAKey() = workspace { service, display ->
        var calls = 0
        suspend fun attempt(page: UiPage) = runCatching { UiControl.back(page) { _, _ -> calls++; true } }.exceptionOrNull()
        val old = UiControl.snapshot(pkg, display)
        val current = window(display, id = 13)
        shadowOf(service).setWindowsOnDisplay(display, listOf(current))
        assertTrue(attempt(old) is UiUnavailable)
        val page = UiControl.snapshot(pkg, display)
        val overlay = window(display, 92, "com.example.other", bounds = Rect(900, 0, 1200, 400), layer = 8)
        shadowOf(service).setWindowsOnDisplay(display, listOf(current, overlay))
        assertTrue(attempt(page) is UiUnavailable)
        UiControl.allowed = { false }
        val denied = attempt(page)
        assertTrue(denied is UiBlocked && denied !is UiUnavailable)
        assertEquals(0, calls)
    }

    @Test fun readErrorsAreRecoverableButPermissionDenialsAreNot() = workspace { _, display ->
        val read = runCatching { UiControl.run<Unit>(pkg, display) { throw IllegalStateException() } }
        assertTrue(read.exceptionOrNull() is UiUnavailable)
        val denied = runCatching { UiControl.run<Unit>(pkg, display) { throw SecurityException() } }.exceptionOrNull()
        assertTrue(denied is UiBlocked && denied !is UiUnavailable)
    }

    @Test fun rejectedInputCanOnlyBeReplannedWhenTheDraftIsUnchanged() = workspace { service, display ->
        for (changed in listOf(false, true)) {
            shadowOf(service).setWindowsOnDisplay(display, listOf(window(display, label = "原文", editor = true)))
            val page = UiControl.snapshot(pkg, display)
            val editor = service.current(page).nodes.values.single()
            shadowOf(editor).setRefreshReturnValue(true)
            shadowOf(editor).setOnPerformActionListener { action, _ ->
                if (changed && action == AccessibilityNodeInfo.ACTION_SET_TEXT) editor.text = "新文本"
                false
            }
            val failure = runCatching { UiControl.type(page, 1, "新文本") }.exceptionOrNull()
            assertTrue(failure is UiBlocked)
            assertEquals(!changed, failure is UiUnavailable)
        }
    }

    @Test fun visionNeverReadsPrimaryForeignOrReleasedDisplays() = workspace { _, display ->
        val screen = checkNotNull(StewardService.workDisplay)
        assertNull(screen.visionFrame(0))
        assertNull(screen.visionFrame(display + 1))
        screen.close()
        assertNull(screen.visionFrame(display))
    }
}
