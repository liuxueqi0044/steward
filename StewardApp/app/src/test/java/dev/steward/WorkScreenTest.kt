package dev.steward

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkScreenTest {
    private val app = ComponentName("com.example.im", "com.example.im.Main")

    @Test fun fixedSystemRoutesAreBoundToTheWorkersOwnDisplay() {
        val open = WorkScreen.start(8, 8, app, null)
        assertEquals(listOf("/system/bin/cmd","activity","start-activity","--display","8","-n",
            app.flattenToString(),"-a",Intent.ACTION_MAIN,"-c",Intent.CATEGORY_LAUNCHER), open)
        val uri = "example://chat/view?x=1&y=2"
        val deep = WorkScreen.start(8, 8, app, uri)
        assertEquals(listOf("-d", uri), deep.takeLast(2))
        assertTrue(deep.contains(app.flattenToString()))
    }

    @Test fun magicOsTapAndSwipeUseOneDisplayScopedInputOperation() {
        assertEquals(listOf("/system/bin/input", "-d", "8", "tap", "1439", "2559"),
            WorkScreen.touch(8, 8, 1439, 2559, 1439, 2559))
        assertEquals(listOf("/system/bin/input", "-d", "21", "swipe", "0", "1", "600", "900", "300"),
            WorkScreen.touch(21, 21, 0, 1, 600, 900))
        assertEquals(listOf("/system/bin/input", "-d", "21", "swipe", "0", "2559", "0", "0", "300"),
            WorkScreen.touch(21, 21, 0, 2559, 0, 0))
    }

    @Test fun backIsOneFixedKeyOnTheOwnedDisplay() {
        assertEquals(listOf("/system/bin/input", "-d", "17", "keyevent", "4"), WorkScreen.back(17, 17))
    }

    @Test fun cannotTargetPrimaryStaleForeignOrOutOfBoundsDisplays() {
        listOf(null to 8, 8 to 0, 0 to 0, -1 to -1, 8 to 12).forEach { (owned, target) ->
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.back(owned, target) }
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.touch(owned, target, 1, 1, 1, 1) }
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.touch(owned, target, 1, 1, 10, 10) }
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.start(owned, target, app, null) }
        }
        listOf(-1 to 0, 0 to -1, 1440 to 0, 0 to 2560).forEach { (x, y) ->
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.touch(8,8,x,y,1,1) }
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.touch(8,8,1,1,x,y) }
        }
    }

    @Test fun noSystemSettingsAgentOrArbitraryIntentTargets() {
        listOf("com.android.settings", "dev.steward", "com.openai.codex", "com.example.antigravity").forEach {
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.start(8,8,ComponentName(it, "Main"), null) }
        }
        listOf("file:///etc/example", "intent://app", "-n com.fake/.Activity", "javascript:alert(1)").forEach {
            assertThrows(IllegalArgumentException::class.java) { WorkScreen.start(8,8,app,it) }
        }
    }

    @Test fun visionSamplingAccountsForRowAndPixelPaddingWithoutWritingIntoTheSharedBuffer() {
        val start = 7
        val stride = 56
        val src = ByteBuffer.allocateDirect(start + stride * 68)
        src.position(start)
        for (y in 0 until 68) for (x in 0 until 6) {
            val offset = start + y * stride + x * 8
            src.put(offset, (x + 180).toByte())
            src.put(offset + 1, (y + 155).toByte())
            src.put(offset + 2, (x + y).toByte())
        }
        val first = sampleRgba(src, stride, 8, Rect(1, 1, 5, 67), 2)
        val preview = sampleRgba(src, stride, 8, Rect(1, 1, 5, 67), 1)
        try {
            assertEquals(start, src.position())
            assertEquals(2, first.width)
            assertEquals(33, first.height)
            assertEquals(Color.rgb(181, 156, 2), first.getPixel(0, 0))
            assertEquals(Color.rgb(183, 220, 68), first.getPixel(1, 32))
            assertEquals(first.getPixel(1, 32), preview.getPixel(2, 64))
            first.setPixel(0, 0, Color.RED)
            assertEquals(Color.rgb(181, 156, 2), preview.getPixel(0, 0))
            assertEquals(181, src.get(start + stride + 8).toInt() and 255)
        } finally {
            first.recycle()
            preview.recycle()
        }
    }

    @Test fun malformedPlanesAndInvalidCropsAreRejectedBeforeAllocatingTheBitmap() {
        val src = ByteBuffer.allocate(32)
        assertThrows(IllegalArgumentException::class.java) { sampleRgba(src, 16, 4, Rect(0, 0, 4, 3), 1) }
        assertThrows(IllegalArgumentException::class.java) { sampleRgba(src, 16, 3, Rect(0, 0, 4, 2), 1) }
        assertThrows(IllegalArgumentException::class.java) { sampleRgba(src, 16, 4, Rect(-1, 0, 3, 2), 1) }
    }
}
