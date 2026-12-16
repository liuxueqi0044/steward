package dev.steward.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.inputmethodservice.InputMethodService
import android.os.PersistableBundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import java.util.UUID

internal fun isPassword(type: Int): Boolean {
    val variation = type and InputType.TYPE_MASK_VARIATION
    return when (type and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/**
 * The active keyboard has read access to the clipboard. Keep a readable text
 * clip in memory for just the paste, including its original MIME/HTML metadata.
 * A competing copy (even of identical text) always wins over restoring ours.
 */
internal fun pasteTemporarily(clipboard: ClipboardManager, text: String, perform: () -> Boolean): Boolean {
    val previous = try {
        clipboard.primaryClip.also { old ->
            if (old == null && clipboard.primaryClipDescription != null) return false
            // Do not re-grant URIs or launch intents in order to back up rich content.
            if (old != null && (0 until old.itemCount).any { i ->
                    val part = old.getItemAt(i)
                    part.text == null || part.uri != null || part.intent != null
                }) return false
        }
    } catch (_: SecurityException) {
        return false
    }
    val marker = "Steward-" + UUID.randomUUID()
    val temp = ClipData.newPlainText(marker, text)
    temp.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    fun ours() = clipboard.primaryClipDescription?.label?.toString() == marker
    try {
        clipboard.setPrimaryClip(temp)
        return ours() && perform()
    } finally {
        if (ours()) {
            if (previous != null) clipboard.setPrimaryClip(previous) else clipboard.clearPrimaryClip()
        }
    }
}

/** Selected by the user in Android settings. No broadcast entry point or key logging. */
class StewardIme : InputMethodService() {
    internal companion object {
        var active: StewardIme? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        active = this
    }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onCreateInputView(): View = Button(this).apply {
        setText(dev.steward.R.string.ime_switch)
        minHeight = (resources.displayMetrics.density * 72).toInt()
        setOnClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
    }

    private fun bound(pkg: String, displayId: Int): Boolean {
        val info = currentInputEditorInfo ?: return false
        val targetDisplay = window?.window?.decorView?.display?.displayId ?: return false
        return currentInputStarted && info.packageName == pkg && targetDisplay == displayId &&
            UiControl.allowed(pkg) && !isPassword(info.inputType) && !UiSemantics.requiresUser(info.hintText)
    }

    internal fun commit(pkg: String, displayId: Int, text: String): Boolean =
        bound(pkg, displayId) && currentInputConnection?.commitText(text, 1) == true

    internal fun paste(pkg: String, displayId: Int, text: String, perform: () -> Boolean): Boolean {
        if (!bound(pkg, displayId)) return false
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
        return pasteTemporarily(clipboard, text, perform)
    }
}
