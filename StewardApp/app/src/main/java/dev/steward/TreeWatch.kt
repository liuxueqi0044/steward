package dev.steward

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.steward.core.isSafeFileName
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Only direct, completed documents from the user-selected tree can enter the private drop folder. */
internal data class TreeEntry(val id: String, val name: String, val modified: Long, val bytes: Long) {
    val fingerprint = digest("$id\u0000$name\u0000$modified\u0000$bytes")
}

internal data class TreePlan(val snapshot: Set<String>, val changed: List<TreeEntry>)

/** No initial bulk import. A later scan only processes changed versions, including the first after restart. */
internal fun planTree(previous: Set<String>?, entries: List<TreeEntry>): TreePlan {
    val current = entries.distinctBy { it.id }
    return TreePlan(current.mapTo(mutableSetOf()) { it.fingerprint },
        if (previous == null) emptyList() else current.filter { it.fingerprint !in previous })
}

internal class TreeWatch(
    private val app: Context,
    private val value: String,
    private val importDocument: suspend (Uri) -> Unit,
    private val status: (String) -> Unit
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val resolver = app.contentResolver
    private val tree = Uri.parse(value)
    private var attachedCursor: Cursor? = null
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { rescan() }
    }

    private val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE, Document.COLUMN_FLAGS)

    fun start() {
        scope.launch {
            try {
                require(DocumentsContract.isTreeUri(tree) && tree.scheme == "content")
                val id = DocumentsContract.getTreeDocumentId(tree)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                // Providers vary. Some notify the tree, others the child cursor's own notification URI.
                synchronized(this@TreeWatch) {
                    scope.ensureActive()
                    for (uri in listOf(tree, children)) {
                        try { resolver.registerContentObserver(uri, true, observer) }
                        catch (_: SecurityException) { /* Some providers expose only the cursor's observer. */ }
                        catch (_: UnsupportedOperationException) { /* Explicit sync can still refresh the list. */ }
                    }
                }
                status("正在读取目录清单")
                rescan()
                var first = true
                for (event in changed) {
                    if (!first) {
                        delay(600) // Coalesce bursts from a single write, never schedule an idle tick.
                        changed.tryReceive()
                    }
                    first = false
                    try {
                        scan(children)
                    } catch (e: CancellationException) { throw e }
                    catch (_: SecurityException) { if (scope.isActive) status("目录权限已失效，请重新授权") }
                    catch (e: Exception) { if (scope.isActive) status("目录读取失败 · ${e.javaClass.simpleName}，可手动检查") }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (scope.isActive) status("无法监听该目录，请重新授权本机文件夹") }
        }
    }

    fun rescan() { changed.trySend(Unit) }

    private suspend fun scan(children: Uri) {
        val cursor = checkNotNull(resolver.query(children, projection, null, null, null))
        var retained = false
        val files = mutableListOf<TreeEntry>()
        try {
            try { cursor.registerContentObserver(observer) }
            catch (_: UnsupportedOperationException) { /* Resolver notifications remain active. */ }
            val loading = cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
            val docId = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val displayName = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val type = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val modified = cursor.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            val length = cursor.getColumnIndex(Document.COLUMN_SIZE)
            val flags = cursor.getColumnIndex(Document.COLUMN_FLAGS)
            fun metadata(index: Int) = if (index < 0 || cursor.isNull(index)) -1L else cursor.getLong(index)
            while (!loading && cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = cursor.getString(docId) ?: continue
                val name = cursor.getString(displayName) ?: continue
                if (cursor.getString(type) == Document.MIME_TYPE_DIR || !isSafeFileName(name)) continue
                if (flags >= 0 && cursor.getInt(flags) and Document.FLAG_PARTIAL != 0) continue
                if (name.substringAfterLast('.').lowercase() in setOf("tmp", "part", "partial", "crdownload")) continue
                val size = metadata(length)
                if (size == 0L || size > MAX_FILE) continue
                files += TreeEntry(id, name, metadata(modified), size)
            }
            synchronized(this) {
                scope.ensureActive()
                attachedCursor?.close()
                attachedCursor = cursor
                retained = true
            }
            if (loading) { status("等待文件提供者发布完整清单"); return }
        } finally { if (!retained) cursor.close() }

        val prefs = app.getSharedPreferences(INDEX, Context.MODE_PRIVATE)
        val previous = prefs.getStringSet(digest(value), null)
        val plan = planTree(previous, files)
        val committed = plan.snapshot.toMutableSet()
        var failed = 0
        var imported = 0
        for (entry in plan.changed) {
            currentCoroutineContext().ensureActive()
            try {
                importDocument(DocumentsContract.buildDocumentUriUsingTree(tree, entry.id))
                imported++
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                committed.remove(entry.fingerprint) // Allow retry on next notification or explicit sync.
                failed++
            }
        }
        synchronized(this) {
            scope.ensureActive()
            prefs.edit().putStringSet(digest(value), committed).apply()
            status(when {
                failed > 0 -> "已导入 $imported 个，$failed 个失败，可手动检查重试"
                previous == null -> "目录已监听 · 已跳过 ${plan.snapshot.size} 个原有文件"
                imported > 0 -> "目录已监听 · 本次导入 $imported 个文件"
                else -> "目录已监听 · 清单已更新"
            })
        }
    }

    @Synchronized override fun close() {
        scope.cancel()
        changed.close()
        runCatching { resolver.unregisterContentObserver(observer) }
        attachedCursor?.close()
        attachedCursor = null
    }

    companion object {
        private const val INDEX = "steward-folder-index"
        fun forget(app: Context, value: String) {
            app.getSharedPreferences(INDEX, Context.MODE_PRIVATE).edit().remove(digest(value)).apply()
        }
    }
}
