package dev.steward

import org.junit.Assert.*
import org.junit.Test

class PrivateNetworkTest {
    @Test fun acceptOnlyCanonicalLoopbackTailscaleAndPrivateIPv4() {
        for (ip in listOf("192.168.1.6", "192.168.0.0", "192.168.255.255", "10.0.0.1", "10.255.255.254",
            "172.16.0.1", "172.31.255.254", "127.0.0.1", "100.64.0.1", "100.127.255.255"))
            assertTrue(ip, Options.privateIp(ip))
        for (ip in listOf("192.169.1.1", "192.167.1.1", "172.15.255.255", "172.32.0.1", "11.0.0.1",
            "9.255.255.255", "100.128.0.1", "100.63.0.1", "169.254.20.1", "0.0.0.0", "8.8.8.8",
            "10.01.0.1", "10.0.0.1:8787", "10.0.0.1 ", "10.0.0.1.example", "10.0.0.257", "127.0.0.2"))
            assertFalse(ip, Options.privateIp(ip))
        Options(phoneIp = "192.168.1.6", pcIp = "192.168.1.10", token = "a".repeat(32)).validate()
    }

    @Test fun knownInteractiveAgentsAreExcludedEvenWhenAddedToTheList() {
        for (pkg in listOf("com.openai.codex", "com.google.antigravity", "com.google.android.apps.bard",
            "com.anthropic.claude", "com.openai.chatgpt", "com.example.gemini")) {
            assertFalse(pkg, Options(packages = setOf(pkg)).accepts(pkg))
        }
        assertTrue(Options(packages = setOf("com.example.messages")).accepts("com.example.messages"))
    }

    @Test fun baselineTracksNewUpdatedDeletedAndRecreatedFilesWithoutDuplicatingEntries() {
        val first = TreeEntry("a", "one.txt", 1, 4)
        val second = first.copy(id = "b", name = "two.txt")
        val start = planTree(null, listOf(first))
        assertTrue(start.changed.isEmpty())
        val next = planTree(start.snapshot, listOf(first, second, second))
        assertEquals(listOf(second), next.changed)
        val modified = first.copy(modified = 2)
        val result = planTree(next.snapshot, listOf(modified))
        assertEquals(listOf(modified), result.changed)
        assertEquals(listOf(second), planTree(result.snapshot, listOf(modified, second)).changed)
    }
}
