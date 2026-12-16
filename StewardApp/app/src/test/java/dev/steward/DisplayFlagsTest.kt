package dev.steward

import android.hardware.display.DisplayManager
import org.junit.Assert.*
import org.junit.Test

class DisplayFlagsTest {
    private val base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
    private val enhanced = base or (1 shl 6) or (1 shl 10)

    @Test fun android14RequestsIndependentFocusOnlyOnTrustedShellDisplays() {
        val request = DisplayFlags.create(verifiedShell = true, sdk = 34) { it }
        assertEquals(enhanced or (1 shl 14) or (1 shl 16), request.handle)
        assertEquals(base, DisplayFlags.create(verifiedShell = false, sdk = 34) { it }.handle)
        assertEquals(enhanced, DisplayFlags.create(verifiedShell = true, sdk = 33) { it }.handle)
        val calls = mutableListOf<Int>()
        val fallback = DisplayFlags.create(verifiedShell = true, sdk = 34) {
            calls.add(it)
            if (it != base) throw SecurityException()
            it
        }
        assertFalse(fallback.usedEnhancedFlags)
        assertEquals(listOf(request.handle, base), calls)
    }

    @Test fun localDisplayRequestsOnlyTheOriginalFlags() {
        val calls = mutableListOf<Int>()
        val result = DisplayFlags.create(verifiedShell = false) { flags ->
            calls.add(flags)
            "local"
        }
        assertEquals(listOf(base), calls)
        assertEquals("local", result.handle)
        assertFalse(result.usedEnhancedFlags)
    }

    @Test fun localFailureNeverRetries() {
        val calls = mutableListOf<Int>()
        assertThrows(SecurityException::class.java) {
            DisplayFlags.create<String>(verifiedShell = false) { flags ->
                calls.add(flags)
                throw SecurityException()
            }
        }
        assertEquals(listOf(base), calls)
    }

    @Test fun shellRequestsBothExtraFlagsWithoutDroppingTheBaseFlags() {
        val calls = mutableListOf<Int>()
        val result = DisplayFlags.create(verifiedShell = true) { flags ->
            calls.add(flags)
            "shell"
        }
        assertEquals(listOf(enhanced), calls)
        assertEquals("shell", result.handle)
        assertTrue(result.usedEnhancedFlags)
    }

    @Test fun rejectedOrNullEnhancedRequestFallsBackOnce() {
        listOf(SecurityException(), UnsupportedOperationException(), IllegalArgumentException(), null).forEach { failure ->
            val calls = mutableListOf<Int>()
            val result = DisplayFlags.create(verifiedShell = true) { flags ->
                calls.add(flags)
                if (calls.size == 1) {
                    if (failure != null) throw failure
                    null
                } else "fallback"
            }
            assertEquals(listOf(enhanced, base), calls)
            assertEquals("fallback", result.handle)
            assertFalse(result.usedEnhancedFlags)
        }
    }

    @Test fun fallbackNullOrExceptionEndsCreation() {
        val calls = mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags -> calls.add(flags); null }
        }
        assertEquals(listOf(enhanced, base), calls)
        calls.clear()
        val denied = SecurityException()
        val thrown = assertThrows(SecurityException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags ->
                calls.add(flags)
                throw denied
            }
        }
        assertSame(denied, thrown)
        assertEquals(listOf(enhanced, base), calls)
    }

    @Test fun unrelatedFailureIsNotRetried() {
        val calls = mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags ->
                calls.add(flags)
                throw IllegalStateException()
            }
        }
        assertEquals(listOf(enhanced), calls)
    }
}
