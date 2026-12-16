package dev.steward

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.service.notification.StatusBarNotification
import dev.steward.core.Signal
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteInputTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** An explicit in-process fixture only. Nothing in these tests dispatches this PendingIntent. */
    private fun action(auth: Boolean = false): Notification.Action {
        val target = PendingIntent.getBroadcast(app, 72, Intent("dev.steward.TEST").setPackage(app.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, "回复", target)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .setAuthenticationRequired(auth)
            .addRemoteInput(RemoteInput.Builder("body").build())
            .addRemoteInput(RemoteInput.Builder("photo").setAllowFreeFormInput(false)
                .setAllowDataType("image/*", true).build())
            .build()
    }

    @Test fun textAndSupportedAttachmentSurviveAndroidIntentRoundTrip() {
        val action = action()
        val uri = Uri.parse("content://dev.steward.files/sample.jpg")
        val text = "明早十点见 👋"
        val reply = action.composeReply(action.remoteInputs!!.single(), text, uri to "image/jpeg")
        assertEquals(text, RemoteInput.getResultsFromIntent(reply)!!.getCharSequence("body"))
        assertEquals(uri, RemoteInput.getDataResultsFromIntent(reply, "photo")!!["image/jpeg"])
        val blocked = assertThrows(Park::class.java) {
            action.composeReply(action.remoteInputs!!.single(), text, uri to "application/pdf")
        }
        assertEquals("NEEDS_PC_FILE", blocked.reason)
    }

    @Test fun onlyOneMatchingReplyActionWithoutAuthenticationIsAccepted() {
        val plain = action()
        val note = Notification().apply { actions = arrayOf(action(auth = true), plain) }
        assertSame(plain, note.replyAction(app.packageName))
        assertNull(note.replyAction("com.example.different"))
        note.actions = arrayOf(plain, action())
        assertNull(note.replyAction(app.packageName))
        note.actions = arrayOf(action(auth = true))
        assertNull(note.replyAction(app.packageName))
    }

    @Suppress("DEPRECATION")
    @Test fun identicalTitlesWithDistinctNotificationKeysParkBeforeAnyDispatch() {
        val action = action()
        val title = "客户 A"
        val handles = Handles(app)
        fun post(id: Int) = StatusBarNotification(
            app.packageName, app.packageName, id, "thread", Process.myUid(), Process.myPid(), 0,
            Notification().apply { actions = arrayOf(action) }, Process.myUserHandle(), 1L
        ).also { handles.save(it, title, action) }
        val first = post(1)
        val second = post(2)
        assertNotEquals(first.key, second.key)
        val signal = Signal(1L, app.packageName, title, "你好", 1L, first.key, "NOTIFICATION")
        assertEquals("PARKED_VERIFY", assertThrows(Park::class.java) { handles.send(signal, "收到", null) }.reason)
        handles.remove(first.key)
        assertEquals("PARKED_VERIFY", assertThrows(Park::class.java) { handles.send(signal, "收到", null) }.reason)
    }
}
