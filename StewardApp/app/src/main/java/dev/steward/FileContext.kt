package dev.steward

import dev.steward.core.Signal
import dev.steward.core.isSafeFileName
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Metadata only. Do not open the document, follow a link, or forward provider errors or paths. */
internal fun fileContext(drop: File, event: Signal): JsonObject = buildJsonObject {
    if (event.kind != "FILE") {
        put("status", "invalid_event")
        return@buildJsonObject
    }
    val name = event.key
    if (!isSafeFileName(name)) {
        put("status", "invalid_name")
        return@buildJsonObject
    }
    put("name", name)
    put("extension", name.substringAfterLast('.', "").lowercase())
    try {
        val folder = drop.toPath()
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) {
            put("status", "unreadable")
            return@buildJsonObject
        }
        val path = folder.resolve(name)
        val info = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        when {
            !info.isRegularFile -> put("status", "not_regular")
            !Files.isReadable(path) -> put("status", "unreadable")
            else -> {
                put("status", "available")
                put("size_bytes", info.size())
                put("modified_at_ms", info.lastModifiedTime().toMillis())
            }
        }
    } catch (_: NoSuchFileException) {
        put("status", "missing")
    } catch (_: InvalidPathException) {
        put("status", "invalid_name")
    } catch (_: IOException) {
        put("status", "unreadable")
    } catch (_: SecurityException) {
        put("status", "unreadable")
    }
}
