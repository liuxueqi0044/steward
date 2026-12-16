package dev.steward

import dev.steward.core.Signal
import java.io.File
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileContextTest {
    @get:Rule val temp = TemporaryFolder()

    private fun event(name: String) =
        Signal(7, "dev.steward.drop", "private-conversation", "private-text", 99L, name, "FILE")

    @Test fun onlyStatMetadataReachesTheModelForAnUnmatchedFile() {
        val drop = temp.newFolder("drop")
        val file = File(drop, "报价单.修订.PDF").apply { writeText("仅限本地查看的正文-secret") }
        val result = fileContext(drop, event(file.name))
        assertEquals(setOf("status", "name", "extension", "size_bytes", "modified_at_ms"), result.keys)
        assertEquals("available", result.getValue("status").jsonPrimitive.content)
        assertEquals(file.name, result.getValue("name").jsonPrimitive.content)
        assertEquals("pdf", result.getValue("extension").jsonPrimitive.content)
        assertEquals(file.length(), result.getValue("size_bytes").jsonPrimitive.long)
        assertEquals(file.lastModified(), result.getValue("modified_at_ms").jsonPrimitive.long)
        assertFalse(result.toString().contains("secret"))
        assertFalse(result.toString().contains("private-"))
        assertFalse(result.toString().contains(checkNotNull(drop.parentFile).name))
    }

    @Test fun missingFilesAndDirectoriesNeverGetInventedSizes() {
        val drop = temp.newFolder("drop")
        val folder = temp.newFolder("drop", "nested")
        for ((name, status) in listOf("moved.pdf" to "missing", folder.name to "not_regular")) {
            val result = fileContext(drop, event(name))
            assertEquals(status, result.getValue("status").jsonPrimitive.content)
            assertFalse(result.containsKey("size_bytes"))
            assertFalse(result.containsKey("modified_at_ms"))
        }
        assertEquals("unreadable", fileContext(folder.resolve("absent"), event("x.pdf"))
            .getValue("status").jsonPrimitive.content)
    }

    @Test fun traversalAbsoluteReferencesAndNonFileEventsReturnOnlyAStatus() {
        val drop = temp.newFolder("drop")
        val secret = temp.newFile("token.txt").apply { writeText("sensitive") }
        for (name in listOf("../token.txt", "..\\token.txt", secret.absolutePath, "nested/a", "C:\\data\\token.txt")) {
            val result = fileContext(drop, event(name))
            assertEquals(setOf("status"), result.keys)
            assertEquals("invalid_name", result.getValue("status").jsonPrimitive.content)
        }
        val other = fileContext(drop, event("token.txt").copy(kind = "NOTIFICATION"))
        assertEquals(setOf("status"), other.keys)
        assertEquals("invalid_event", other.getValue("status").jsonPrimitive.content)
    }
}
