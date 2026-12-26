package io.github.tabssh.ui.dialogs

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.KeyEvent
import android.widget.EditText
import android.widget.FrameLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.terminal.PastePayload
import io.github.tabssh.ui.utils.ScreenshotPolicy

/**
 * Shown before a paste whose line breaks would each run as a command. The text is editable and is sent
 * as it stands (Send or Ctrl+Enter), joined into one line, or not at all.
 */
object PastePreviewDialog {

    /** Above this the box is read-only and the original text is sent: an editor this large stalls the app. */
    private const val EDITABLE_LIMIT = 50_000
    private const val PREVIEW_LIMIT = 4_000
    private const val MAX_LINES = 10

    fun show(context: Context, text: String, send: (String) -> Unit) {
        val editable = text.length <= EDITABLE_LIMIT
        val input = EditText(context).apply {
            setText(if (editable) text else text.take(PREVIEW_LIMIT) + "\n…")
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = MAX_LINES
            isFocusable = editable
            isFocusableInTouchMode = editable
            contentDescription = context.getString(R.string.paste_preview_title)
        }
        val padding = context.resources.getDimensionPixelSize(R.dimen.space_md)
        val box = FrameLayout(context).apply {
            setPadding(padding, padding, padding, 0)
            addView(input)
        }
        val current = { if (editable) input.text.toString() else text }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.paste_preview_title)
            .setMessage(R.string.paste_preview_message)
            .setView(box)
            .setPositiveButton(R.string.paste_preview_send) { _, _ -> send(current()) }
            .setNeutralButton(R.string.paste_preview_join) { _, _ -> send(PastePayload.joinLines(current())) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        input.setOnKeyListener { _, keyCode, event ->
            val enter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (enter && event.isCtrlPressed && event.action == KeyEvent.ACTION_DOWN) {
                dialog.dismiss()
                send(current())
                true
            } else {
                false
            }
        }
        val app = context.applicationContext as? TabSSHApplication
        if (app != null) {
            ScreenshotPolicy.apply(dialog.window, app.preferencesManager.getScreenshotMode(), ScreenshotPolicy.Screen.NORMAL)
        }
        dialog.show()
    }
}
