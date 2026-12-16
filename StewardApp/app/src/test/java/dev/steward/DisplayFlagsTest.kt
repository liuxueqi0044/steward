package dev.steward

import android.hardware.display.DisplayManager
import org.junit.Assert.*
import org.junit.Test

class DisplayFlagsTest {
    private val base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
    private val coreEnhanced = base or (1 shl 6) or (1 shl 10)
    private val decorEnhanced = coreEnhanced or (1 shl 9)

    @Test fun android14RequestsLocalImeDecorationsAndOwnFocusWithoutBlockingTopFocus() {
        val request = DisplayFlags.create(verifiedShell = true, sdk = 34) { it }
        assertEquals(decorEnhanced or (1 shl 14), request.handle)
        assertEquals(0, request.handle and (1 shl 16))
        assertEquals(base, DisplayFlags.create(verifiedShell = false, sdk = 34) { it }.handle)
        assertEquals(decorEnhanced, DisplayFlags.create(verifiedShell = true, sdk = 33) { it }.handle)
        val calls = mutableListOf<Int>()
        val fallback = DisplayFlags.create(verifiedShell = true, sdk = 34) {
            calls.add(it)
            if (it != base) throw SecurityException()
            it
        }
        assertFalse(fallback.usedEnhancedFlags)
        assertEquals(listOf(decorEnhanced or (1 shl 14), coreEnhanced or (1 shl 14), coreEnhanced, base), calls)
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

    @Test fun shellRequestsDecorationsAndTrustedTouchWithoutDroppingTheBaseFlags() {
        val calls = mutableListOf<Int>()
        val result = DisplayFlags.create(verifiedShell = true) { flags ->
            calls.add(flags)
            "shell"
        }
        assertEquals(listOf(decorEnhanced), calls)
        assertEquals("shell", result.handle)
        assertTrue(result.usedEnhancedFlags)
    }

    @Test fun rejectedOrNullEnhancedRequestFallsBackThroughCoreEnhancedToBase() {
        listOf(SecurityException(), UnsupportedOperationException(), IllegalArgumentException(), null).forEach { failure ->
            val calls = mutableListOf<Int>()
            val result = DisplayFlags.create(verifiedShell = true) { flags ->
                calls.add(flags)
                if (flags != base) {
                    if (failure != null) throw failure
                    null
                } else "fallback"
            }
            assertEquals(listOf(decorEnhanced, coreEnhanced, base), calls)
            assertEquals("fallback", result.handle)
            assertFalse(result.usedEnhancedFlags)
        }
    }

    @Test fun rejectedDecorationsStillSucceedsWithCoreEnhancedFlags() {
        val calls = mutableListOf<Int>()
        val result = DisplayFlags.create(verifiedShell = true, sdk = 34) { flags ->
            calls.add(flags)
            if (flags and (1 shl 9) != 0) throw SecurityException()
            "core"
        }
        assertEquals(listOf(decorEnhanced or (1 shl 14), coreEnhanced or (1 shl 14)), calls)
        assertEquals("core", result.handle)
        assertTrue(result.usedEnhancedFlags)
    }

    @Test fun fallbackNullOrExceptionEndsCreation() {
        val calls = mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags -> calls.add(flags); null }
        }
        assertEquals(listOf(decorEnhanced, coreEnhanced, base), calls)
        calls.clear()
        val denied = SecurityException()
        val thrown = assertThrows(SecurityException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags ->
                calls.add(flags)
                throw denied
            }
        }
        assertSame(denied, thrown)
        assertEquals(listOf(decorEnhanced, coreEnhanced, base), calls)
    }

    @Test fun unrelatedFailureIsNotRetried() {
        val calls = mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) {
            DisplayFlags.create<String>(verifiedShell = true) { flags ->
                calls.add(flags)
                throw IllegalStateException()
            }
        }
        assertEquals(listOf(decorEnhanced), calls)
    }
}
