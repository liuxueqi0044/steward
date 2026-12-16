package dev.steward.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardTest {
    private val clipboard get() = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
    private fun text() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    @Before fun prepare() = clipboard.clearPrimaryClip()

    @Test fun nonemptyClipboardAllowsChinesePasteAndRestoresPreviousContents() {
        clipboard.setPrimaryClip(ClipData.newPlainText("备忘", "之前复制的中文"))
        assertTrue(pasteTemporarily(clipboard, "明天十点开会 🪴") {
            assertEquals("明天十点开会 🪴", text())
            true
        })
        assertEquals("之前复制的中文", text())
        assertEquals("备忘", clipboard.primaryClipDescription?.label)
    }

    @Test fun cleanupOnFailureOrExceptionPreservesPriorClipboardState() {
        assertFalse(pasteTemporarily(clipboard, "未粘贴") { false })
        assertNull(clipboard.primaryClip)
        clipboard.setPrimaryClip(ClipData.newPlainText("原始", "原内容"))
        assertThrows(IllegalStateException::class.java) {
            pasteTemporarily(clipboard, "新文字") { error("输入法断开") }
        }
        assertEquals("原内容", text())
    }

    @Test fun concurrentCopyIsNeverReplacedAndFileClipsRemainUntouched() {
        clipboard.setPrimaryClip(ClipData.newPlainText("原始", "原内容"))
        assertTrue(pasteTemporarily(clipboard, "临时文字") {
            clipboard.setPrimaryClip(ClipData.newPlainText("用户主动复制", "第二份内容"))
            true
        })
        assertEquals("第二份内容", text())
        val uri = Uri.parse("content://test/document/1")
        clipboard.setPrimaryClip(ClipData.newRawUri("文件", uri))
        assertFalse(pasteTemporarily(clipboard, "不会替换该文件") { error("should use IME instead") })
        assertEquals(uri, clipboard.primaryClip?.getItemAt(0)?.uri)
    }

    @Test fun realPasswordAndSensitiveFieldsBlockButChatTextCanMentionPayment() {
        val chat = AccessibilityNodeInfo().apply { text = "付款后我会发消息" }
        chat.checkInput()
        val fields = listOf(
            AccessibilityNodeInfo().apply { isPassword = true },
            AccessibilityNodeInfo().apply { isEditable = true; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD },
            AccessibilityNodeInfo().apply { isEditable = true; hintText = "短信验证码" },
            AccessibilityNodeInfo().apply { isAccessibilityDataSensitive = true }
        )
        fields.forEach { field -> assertThrows(UiBlocked::class.java) { field.checkInput() } }
    }
}
