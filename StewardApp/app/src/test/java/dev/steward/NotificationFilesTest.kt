package dev.steward

import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Process
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationFilesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val pkg = "com.example.im"
    private val authority = "$pkg.attachment"
    private val uri = Uri.parse("content://$authority/media/untrusted-name.exe")
    private val event = 815L
    private val task = "t_media"
    private val pending get() = File(app.filesDir, "pending")
    private var granted = true
    private var opens = 0
    private val bytes = "通知附件原始字节".toByteArray()
    private val context by lazy {
        object : ContextWrapper(app) {
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                if (granted && uri == this@NotificationFilesTest.uri && modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION &&
                    uid == Process.myUid() && pid == Process.myPid()) PackageManager.PERMISSION_GRANTED
                else PackageManager.PERMISSION_DENIED
        }
    }
    private val files by lazy { NotificationFiles(context) }

    @Before fun registerAttachment() {
        val owner = ApplicationInfo().apply {
            packageName = pkg
            uid = Process.myUid() + 2345
            enabled = true
        }
        val provider = ProviderInfo().apply {
            packageName = pkg
            applicationInfo = owner
            name = "$pkg.AttachmentProvider"
            authority = this@NotificationFilesTest.authority
            grantUriPermissions = true
            enabled = true
            exported = true
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = owner
            providers = arrayOf(provider)
        })
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { opens++; bytes.inputStream() }
    }

    @After fun cleanup() {
        files.forget(event)
        pending.listFiles().orEmpty().filter { it.name.startsWith("$task.media.$event.") }.forEach { it.delete() }
    }

    @Test fun remembersOnlyAReferenceAndStagesOriginalBytesOnceWithAGeneratedName() {
        assertFalse(files.has(event))
        assertNull(files.stage(event, pkg, task))
        files.remember(event, uri, "application/invalid/../../exe")
        assertTrue(files.has(event))
        assertEquals(0, opens)
        val restored = NotificationFiles(context)
        val name = restored.stage(event, pkg, task)
        assertEquals("$task.media.$event.bin", name)
        assertArrayEquals(bytes, File(pending, name!!).readBytes())
        assertEquals(name, restored.stage(event, pkg, task))
        assertEquals(1, opens)
        restored.forget(event)
        assertFalse(files.has(event))
        assertNull(files.stage(event, pkg, task))
    }

    @Test fun rejectsLocalAndNetworkUrisOrProvidersNotOwnedByTheSender() {
        for (unsafe in listOf("file:///data/private/token", "http://$authority/x", "https://$authority/x",
            "content://0@$authority/media", "content://unknown.provider/x")) {
            files.remember(event, Uri.parse(unsafe), "image/png")
            assertThrows(SecurityException::class.java) { files.stage(event, pkg, task) }
        }
        files.remember(event, uri, "image/png")
        assertThrows(SecurityException::class.java) { files.stage(event, "com.example.other", task) }
        assertThrows(SecurityException::class.java) { files.stage(event, app.packageName, task) }
        assertEquals(0, opens)
    }

    @Test fun requiresLiveReadGrantAndRefusesTaskPathTraversal() {
        files.remember(event, uri, "image/png")
        granted = false
        assertThrows(SecurityException::class.java) { files.stage(event, pkg, task) }
        granted = true
        assertThrows(IllegalArgumentException::class.java) { files.stage(event, pkg, "../out") }
        assertEquals(0, opens)
    }

    @Test fun streamingLimitClosesOversizedInputAndRemovesPartialCopy() {
        var closed = false
        val before = pending.list().orEmpty().toSet()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            object : InputStream() {
                var remaining = MAX_FILE + 1
                override fun read(): Int = error("Expected buffered reads")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (remaining <= 0) return -1
                    val n = minOf(remaining, length.toLong()).toInt()
                    remaining -= n
                    return n
                }
                override fun close() { closed = true }
            }
        }
        files.remember(event, uri, "application/pdf")
        assertThrows(IOException::class.java) { files.stage(event, pkg, task) }
        assertTrue(closed)
        assertEquals(before, pending.list().orEmpty().toSet())
    }
}
