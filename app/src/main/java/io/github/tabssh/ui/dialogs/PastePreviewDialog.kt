package io.github.tabssh.ui.dialogs

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.terminal.PastePayload
import io.github.tabssh.ui.utils.ScreenshotPolicy
import java.util.concurrent.Executors

/**
 * Shown before a multiline paste. The text is editable and is sent as it stands (Send or Ctrl+Enter),
 * joined into one line, or not at all.
 */
object PastePreviewDialog {

    /** Above this the box is read-only and the original text is sent: an editor this large stalls the app. */
    private const val EDITABLE_LIMIT = 10_000
    private const val PREVIEW_LIMIT = 4_000
    private const val MAX_LINES = 10
    private val transformExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "tabssh-paste-preview").also { it.isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(context: Context, text: String, send: (String) -> Unit) {
        val editable = text.length <= EDITABLE_LIMIT
        val input = TextInputEditText(context).apply {
            setText(if (editable) text else text.take(PREVIEW_LIMIT) + "\n…")
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = MAX_LINES
            isFocusable = editable
            isFocusableInTouchMode = editable
            contentDescription = context.getString(R.string.paste_preview_title)
        }
        val inputLayout = TextInputLayout(context).apply {
            if (editable) endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            addView(input)
        }
        val padding = context.resources.getDimensionPixelSize(R.dimen.space_md)
        val box = FrameLayout(context).apply {
            setPadding(padding, padding, padding, 0)
            addView(inputLayout)
        }
        val current = { if (editable) input.text.toString() else text }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.paste_preview_title)
            .setMessage(R.string.paste_preview_message)
            .setView(box)
            .setPositiveButton(R.string.paste_preview_send) { _, _ -> send(current()) }
            .setNeutralButton(R.string.paste_preview_join, null)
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
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            it.isEnabled = false
            val value = current()
            dialog.dismiss()
            transformExecutor.execute {
                val joined = PastePayload.joinLines(value)
                mainHandler.post { send(joined) }
            }
        }
        dialog.window?.let { configureDialogInsets(it, box) }
    }

    private fun configureDialogInsets(window: Window, content: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val left = content.paddingLeft
        val top = content.paddingTop
        val right = content.paddingRight
        val bottom = content.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(
                left + safe.left,
                top + safe.top,
                right + safe.right,
                bottom + maxOf(safe.bottom, ime.bottom)
            )
            insets
        }
        ViewCompat.requestApplyInsets(content)
    }
}
