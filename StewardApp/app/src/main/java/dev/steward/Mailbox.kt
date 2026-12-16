package dev.steward

import android.content.Context
import dev.steward.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.util.UUID

const val MAX_FILE = 32L * 1024 * 1024

class Mailbox(private val context: Context, private val options: Options, private val ledger: Ledger,
              private val scope: CoroutineScope) {
    internal val media = NotificationFiles(context)
    private val http = client().newBuilder().proxy(Proxy.NO_PROXY).build()
    private val url = "http://${options.pcIp}:8788"
    private val token = options.token
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val slots = Semaphore(4)
    private val active = mutableSetOf<String>()
    val drop = File(context.getExternalFilesDir(null) ?: context.filesDir, "drop").apply { mkdirs() }
    private val staged = File(context.filesDir, "pending").apply { mkdirs() }

    init {
        if (options.pcIp.isNotEmpty()) scope.launch {
            for (wake in wakeups) {
                ledger.transfers().forEach { row ->
                    if (synchronized(active) { active.add(row.taskId) }) launch {
                        try {
                            slots.withPermit {
                                val rejected = deliver(row)
                                if (rejected == null) ledger.delivered(row.taskId)
                                else ledger.rejectedTool(row.taskId, rejected)
                                row.localFile?.let { File(staged, it).delete() }
                                extraParts(row).forEach { it.delete() }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { ledger.failed(row.taskId, e.javaClass.simpleName + " " + (e.message ?: "").take(80)) }
                        finally { synchronized(active) { active.remove(row.taskId) } }
                    }
                }
            }
        }
    }
    fun wake() { wakeups.trySend(Unit) }
    fun sync() {
        if (options.pcIp.isBlank()) return
        wake()
        scope.launch {
            try { http.jsonPost("$url/sync", token, "{}") }
            catch (_: IOException) { /* The next connectivity, manual sync or start event retries. */ }
        }
    }
    fun close() { http.dispatcher.cancelAll(); wakeups.close() }

    /** The Android picker grants access to just the selected document. Publish by atomic rename. */
    fun importDocument(uri: android.net.Uri): File {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        require(name != null && isSafeFileName(name)) { "请选用普通文件名" }
        val prefix = UUID.randomUUID().toString().take(8)
        val dest = File(drop, "${prefix}_${name.takeLast(145)}")
        require(dest.name.toByteArray().size <= 250) { "文件名过长，请先缩短" }
        val temp = File.createTempFile(".incoming", ".part", drop)
        try {
            checkNotNull(resolver.openInputStream(uri)).use { input ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var bytes = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        bytes += n
                        require(bytes <= MAX_FILE) { "文件上限为 32 MiB" }
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            check(!dest.exists() && temp.renameTo(dest)) { "无法写入文件夹" }
            return dest
        } finally { temp.delete() }
    }

    // Freeze the exact file version before accepting an offline transfer.
    fun stage(name: String, taskId: String): String {
        require(isSafeFileName(name))
        val src = File(drop, name)
        require(src.canonicalFile.parentFile == drop.canonicalFile && src.isFile && src.length() <= MAX_FILE)
        val target = File(staged, taskId)
        if (!target.isFile) {
            val temp = File.createTempFile("draft", ".tmp", staged)
            try {
                src.inputStream().use { input -> temp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var remaining = MAX_FILE
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        remaining -= n
                        require(remaining >= 0)
                        output.write(buf, 0, n)
                    }
                    output.fd.sync()
                } }
                check(temp.renameTo(target))
            } finally { temp.delete() }
        }
        return taskId
    }

    // Keep each SQLite row below the Android CursorWindow limit. Overflow is sent in immutable
    // files; if several are needed, concatenating them in order reconstructs the complete UTF-8 ticket.
    internal fun pack(ticket: Ticket, local: String?, remote: String?): Transfer {
        val raw = wire.encodeToString(ticket)
        val bytes = raw.toByteArray()
        if (bytes.size <= 512 * 1024) return Transfer(ticket.task_id, raw, local, remote)
        val chunk = 30 * 1024 * 1024
        val parts = (bytes.size + chunk - 1) / chunk
        require(parts + ticket.attachments.size <= 16)
        val files = List(parts) { i ->
            val name = ticket.task_id + ".context.json" + if (parts == 1) "" else ".part${i + 1}"
            val tmp = File.createTempFile("context", ".tmp", staged)
            try {
                tmp.outputStream().use {
                    it.write(bytes, i * chunk, minOf(chunk, bytes.size - i * chunk))
                    it.fd.sync()
                }
                check(tmp.renameTo(File(staged, name)))
            } finally { tmp.delete() }
            "inbox/files/$name"
        }
        val short = ticket.copy(history = emptyList(), attachments = ticket.attachments + files,
            merged_messages = ticket.merged_messages.take(8).map { it.take(2000) } +
                "完整上下文见附件（按顺序拼接 UTF-8 JSON）", context = JsonObject(ticket.context + 
                ("context_parts" to JsonArray(files.map { JsonPrimitive(it) }))))
        return Transfer(ticket.task_id, wire.encodeToString(short), local, remote)
    }

    private fun extraParts(row: Transfer): List<File> {
        val context = wire.parseToJsonElement(row.ticket).jsonObject["context"]?.jsonObject
        val refs = context?.get("context_parts")?.jsonArray.orEmpty() +
            context?.get("notification_files")?.jsonArray.orEmpty()
        return refs.map {
            val name = it.jsonPrimitive.content.removePrefix("inbox/files/")
            require(isSafeFileName(name) && (name.startsWith(row.taskId + ".context.json") ||
                name.startsWith(row.taskId + ".media.")))
            File(staged, name)
        }
    }

    private fun deliver(row: Transfer): String? {
        val uploads = extraParts(row).associateBy { it.name }.toMutableMap()
        if (row.localFile != null && row.remoteName != null) uploads[row.remoteName] = File(staged, row.localFile)
        for ((name, file) in uploads) {
            val target = "$url/inbox/files/".toHttpUrl().newBuilder().addPathSegment(name).build()
            val request = Request.Builder().url(target).header("Authorization", "Bearer $token")
                .put(file.asRequestBody()).build()
            http.newCall(request).execute().use { if (!it.isSuccessful) throw IOException("上传 HTTP ${it.code}") }
        }
        http.jsonPost("$url/inbox", token, row.ticket)
        val ticket = wire.decodeFromString<Ticket>(row.ticket)
        // Legacy queued transfers retain their original meaning without a schema reset.
        val path = ticket.context["rpc"]?.jsonPrimitive?.content ?: if (row.parseInvoice) "/tools/parse_invoice" else null
        if (path != null) {
            require(validToolPath(path))
            val args = buildJsonObject {
                put("task_id", row.taskId)
                putJsonArray("attachments") {
                    ticket.context["rpc_files"]?.jsonArray?.forEach { add(it) }
                    row.remoteName?.let { add("inbox/files/$it") }
                }
            }
            try { http.jsonPost(url + path, token, args.toString()) }
            catch (e: PcHttpFailure) {
                // The pair is committed and the PC wrote a diagnostic for this input.
                if (e.status !in setOf(400, 404, 409, 413, 422)) throw e
                return "电脑工具 $path 返回 HTTP ${e.status}，工单已保存，请检查 inbox/results/"
            }
        }
        return null
    }

    /** Sweep temporary downloaded outbox attachments older than maxAgeMs so cacheDir never leaks. */
    fun sweepOutgoing(maxAgeMs: Long = 600_000L) {
        val dir = File(context.cacheDir, "outgoing")
        val cutoff = System.currentTimeMillis() - maxAgeMs
        dir.listFiles()?.forEach { child ->
            if (child.lastModified() < cutoff) child.deleteRecursively()
        }
    }

    fun attachment(reference: String): File {
        sweepOutgoing()
        val name = reference.removePrefix("outbox/files/")
        require(reference.startsWith("outbox/files/") && isSafeFileName(name) && options.pcIp.isNotBlank())
        val target = "$url/outbox/files/".toHttpUrl().newBuilder().addPathSegment(name).build()
        val request = Request.Builder().url(target).header("Authorization", "Bearer $token").build()
        val file = File(context.cacheDir, "outgoing/${UUID.randomUUID()}/$name")
        check(file.parentFile!!.mkdirs())
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载 HTTP ${response.code}")
                val body = response.body ?: throw IOException("空响应")
                require(body.contentLength() <= MAX_FILE)
                file.outputStream().use { out ->
                    val bytes = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = body.byteStream().read(bytes)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_FILE)
                        out.write(bytes, 0, n)
                    }
                }
            }
            return file
        } catch (e: Exception) { file.delete(); throw e }
    }
}
