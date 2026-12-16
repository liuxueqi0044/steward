package dev.steward

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.json.JSONObject

/**
 * Private event references only. Never read a notification attachment unless its task is being
 * handed off and Android still grants read access to a provider belonging to that notification.
 * All disk and provider calls are made by the runtime's IO workers.
 */
internal class NotificationFiles(private val context: Context) {
    private fun reference(id: Long) = AtomicFile(File(context.filesDir, "notification-media/$id.json"))

    private fun extension(mime: String): String {
        val type = mime.substringBefore(';').trim().lowercase()
        val suffix = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.lowercase()
        return suffix?.takeIf { it in safeExtensions } ?: "bin"
    }

    fun remember(id: Long, uri: Uri, mime: String) {
        val file = reference(id)
        val json = JSONObject().put("uri", uri.toString()).put("ext", extension(mime))
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray())
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun has(id: Long): Boolean = reference(id).baseFile.isFile

    fun forget(id: Long) { reference(id).delete() }

    @Suppress("DEPRECATION")
    private fun verify(uri: Uri, pkg: String) {
        val authority = uri.authority.orEmpty()
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !authoritySyntax.matches(authority) ||
            uri.encodedAuthority != authority || pkg == context.packageName || !Options.selectable(pkg)) {
            throw SecurityException("仅允许来自通知应用的内容附件")
        }
        val provider = context.packageManager.resolveContentProvider(authority, 0)
            ?: throw SecurityException("无法核验附件提供者")
        if (provider.packageName != pkg || provider.applicationInfo?.uid == Process.myUid() ||
            provider.authority.orEmpty().split(';').none { it == authority }) {
            throw SecurityException("附件提供者与消息来源不一致")
        }
        val result = context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (result != PackageManager.PERMISSION_GRANTED) throw SecurityException("附件读取授权已失效")
    }

    fun stage(id: Long, pkg: String, taskId: String): String? {
        val raw = try { reference(id).readFully() } catch (_: FileNotFoundException) { return null }
        require(taskSyntax.matches(taskId)) { "工单编号无效" }
        val record = JSONObject(raw.decodeToString())
        val uri = Uri.parse(record.getString("uri"))
        verify(uri, pkg)
        val ext = record.optString("ext").takeIf { it in safeExtensions } ?: "bin"
        val name = "$taskId.media.$id.$ext"
        val pending = File(context.filesDir, "pending").apply { mkdirs() }
        val target = File(pending, name)
        if (target.isFile && target.length() in 1L..MAX_FILE) return name
        val temp = File.createTempFile("media-", ".tmp", pending)
        try {
            val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("附件无法打开")
            stream.use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(65_536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (n == 0 || total > MAX_FILE) throw IOException("附件流无效或超过 32 MiB")
                        out.write(buffer, 0, n)
                    }
                    if (total == 0L) throw IOException("附件为空")
                    out.fd.sync()
                }
            }
            if (!temp.renameTo(target)) throw IOException("附件快照无法保存")
            return name
        } finally { temp.delete() }
    }

    private companion object {
        val authoritySyntax = Regex("[a-zA-Z0-9._-]{1,255}")
        val taskSyntax = Regex("[a-zA-Z0-9_-]{1,96}")
        val safeExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif",
            "mp3", "wav", "ogg", "opus", "aac", "m4a", "amr", "mp4", "mov", "webm", "3gp",
            "pdf", "txt", "csv", "xlsx", "docx", "pptx", "zip", "bin")
    }
}
