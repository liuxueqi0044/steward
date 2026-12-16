package dev.steward

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue

class TestTreeProvider : ContentProvider() {
    @Volatile var revision = 0
    override fun onCreate() = true
    override fun getType(uri: Uri) = Document.MIME_TYPE_DIR
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       args: Array<out String>?, sortOrder: String?) = MatrixCursor(projection!!).apply {
        addRow(arrayOf("old", "已有.txt", "text/plain", 1L, 15L, 0))
        addRow(arrayOf("folder", "sub", Document.MIME_TYPE_DIR, 1L, 15L, 0))
        if (revision > 0) {
            addRow(arrayOf("new", "新发票.txt", "text/plain", revision.toLong(), 15L, 0))
            addRow(arrayOf("partial", "partial.txt", "text/plain", revision.toLong(), 15L, Document.FLAG_PARTIAL))
            addRow(arrayOf("large", "large.txt", "text/plain", revision.toLong(), MAX_FILE + 1, 0))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TreeWatchTest {
    @Test fun pickerFolderSkipsInitialFilesAndPersistsTheLatestVersionAcrossRestarts() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val authority = "dev.steward.test.docs"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "selected")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "selected")
        val provider = Robolectric.setupContentProvider(TestTreeProvider::class.java, authority)
        val imported = ConcurrentLinkedQueue<String>()
        val status = Channel<String>(Channel.UNLIMITED)
        suspend fun completion() = withTimeout(5_000) {
            var message = status.receive()
            while (message == "正在读取目录清单") message = status.receive()
            assertTrue(message, message.startsWith("目录已监听"))
        }
        fun watch() = TreeWatch(app, tree.toString(), {
            imported.add(DocumentsContract.getDocumentId(it))
        }) { status.trySend(it) }.also { it.start() }
        var watcher = watch()
        try {
            completion()
            assertTrue(imported.isEmpty())
            provider.revision = 1
            app.contentResolver.notifyChange(children, null, 0)
            completion()
            assertEquals(listOf("new"), imported.toList())
            watcher.rescan()
            completion()
            assertEquals(listOf("new"), imported.toList())
            watcher.close()
            provider.revision = 2
            watcher = watch()
            completion()
            assertEquals(listOf("new", "new"), imported.toList())
        } finally {
            watcher.close()
            TreeWatch.forget(app, tree.toString())
        }
    }
}
