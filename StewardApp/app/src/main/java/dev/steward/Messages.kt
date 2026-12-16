package dev.steward

import android.app.Notification
import android.app.RemoteInput
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.FileProvider
import dev.steward.core.Signal
import java.io.File
import java.lang.ref.WeakReference

private fun Notification.conversation(): String =
    (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TITLE))
        ?.toString()?.trim().orEmpty()

internal fun Notification.replyAction(pkg: String): Notification.Action? {
    val choices = actions.orEmpty().filter { action ->
        action.actionIntent?.creatorPackage == pkg && !action.isAuthenticationRequired &&
            action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
    }
    return choices.singleOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
        ?: choices.singleOrNull()
}

/** Build the complete reply before granting URI access or dispatching the PendingIntent. */
internal fun Notification.Action.composeReply(
    input: RemoteInput, reply: String, attachment: Pair<Uri, String>? = null
): Intent {
    val fill = Intent()
    if (reply.isNotBlank()) RemoteInput.addResultsToIntent(arrayOf(input), fill,
        Bundle().apply { putCharSequence(input.resultKey, reply) })
    if (attachment != null) {
        val (uri, mime) = attachment
        val receiver = (remoteInputs.orEmpty().toList() + dataOnlyRemoteInputs.orEmpty().toList())
            .firstOrNull { item -> item.allowedDataTypes.orEmpty().any { ClipDescription.compareMimeTypes(mime, it) } }
            ?: throw Park("NEEDS_PC_FILE", "通知回复不支持这种附件，未发出文字")
        RemoteInput.addDataResultToIntent(receiver, fill, mapOf(mime to uri))
    }
    return fill
}

class Messages : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        StewardService.runtime?.handles?.clear()
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        StewardService.runtime?.handles?.remove(sbn.key)
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val runtime = StewardService.runtime ?: return
        val pkg = sbn.packageName
        if (!runtime.options.accepts(pkg) || sbn.isOngoing) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val title = n.conversation()
        if (title.isBlank() || title.length > 255) return
        val style = runCatching { androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val latest = style?.messages?.lastOrNull()
        if (latest != null && latest.person == null) return // outgoing update
        val text = (latest?.text ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        val media = latest?.dataUri
        if (text.isBlank() && media == null) return
        val sensitive = Guard.sensitive(text) || Guard.sensitive(title)
        if (sensitive) runtime.handles.remove(sbn.key)
        else runtime.handles.save(sbn, title, n.replyAction(pkg))
        val stamp = latest?.timestamp?.takeIf { it > 0 } ?: n.`when`.takeIf { it > 0 } ?: sbn.postTime
        runtime.accept(Event(dedup = digest("n|${sbn.key}|$stamp|$title|$text" + (media?.let { "|$it" } ?: "")),
            packageName = pkg, conversation = if (sensitive) "敏感通知" else title,
            text = if (sensitive) "[验证码已过滤]" else text.ifBlank { "[通知附件]" }, timestamp = System.currentTimeMillis(),
            key = sbn.key, kind = "NOTIFICATION"), if (sensitive) null else media, latest?.dataMimeType.orEmpty())
    }
    companion object { @Volatile var instance: Messages? = null }
}

/** Keys are tied to the exact active notification, even when contacts have identical titles. */
class Handles(private val context: Context) {
    private data class Handle(val pkg: String, val conversation: String, val key: String,
        val time: Long, val target: WeakReference<Notification.Action>)
    private val entries = linkedMapOf<String, Handle>()

    @Synchronized fun clear() = entries.clear()
    @Synchronized fun remove(key: String) { entries.remove(key) }
    @Synchronized fun save(sbn: StatusBarNotification, title: String, action: Notification.Action?) {
        val now = SystemClock.elapsedRealtime()
        entries.entries.removeAll { now - it.value.time >= 600_000L }
        entries.remove(sbn.key)
        if (action == null) return
        if (entries.size >= 256) entries.remove(entries.keys.first())
        entries[sbn.key] = Handle(sbn.packageName, title, sbn.key, now, WeakReference(action))
    }

    fun send(signal: Signal, reply: String, attachment: File?): Boolean {
        val handle = synchronized(this) {
            val matching = entries.values.filter { it.pkg == signal.packageName && it.conversation == signal.conversation &&
                SystemClock.elapsedRealtime() - it.time < 600_000L }
            if (matching.size > 1) throw Park("PARKED_VERIFY", "存在多个同名会话")
            matching.singleOrNull()
        } ?: return false
        if (signal.kind == "NOTIFICATION" && handle.key != signal.key) throw Park("PARKED_VERIFY", "通知会话已改变")
        val active = Messages.instance?.getActiveNotifications(arrayOf(handle.key))?.singleOrNull() ?: return false
        if (active.packageName != handle.pkg || active.notification.conversation() != handle.conversation) return false
        val fresh = active.notification.replyAction(handle.pkg) ?: return false
        val action = handle.target.get()?.takeIf { it.actionIntent == fresh.actionIntent } ?: fresh
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return false
        val data = attachment?.let {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", it)
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            uri to mime
        }
        val fill = action.composeReply(input, reply, data)
        if (data != null) context.grantUriPermission(handle.pkg, data.first, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        check(StewardService.runtime?.handles === this)
        try {
            action.actionIntent.send(context, 0, fill)
        } catch (_: android.app.PendingIntent.CanceledException) {
            // A revoked notification action never accepted the submission.
            remove(handle.key)
            return false
        }
        remove(handle.key)
        return true
    }
}
