package io.github.tabssh.ui.dialogs

import android.app.Activity
import android.widget.FrameLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.tabssh.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DialogFieldsTest {

    @Test
    fun clearableLayoutKeepsTheFieldAndClearsItsTextFromTheEndAction() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_TabSSH)
        val edit = TextInputEditText(activity).apply {
            hint = "Host name"
            setText("server.example")
        }
        val layout = DialogFields.clearableLayout(edit)
        activity.setContentView(FrameLayout(activity).apply { addView(layout) })
        edit.requestFocus()

        assertSame(edit, layout.editText)
        assertEquals("Host name", layout.hint.toString())
        assertNull(edit.hint)
        assertEquals(TextInputLayout.END_ICON_CLEAR_TEXT, layout.endIconMode)

        val clearAction = layout.findViewById<android.view.View>(
            com.google.android.material.R.id.text_input_end_icon
        )
        assertTrue(clearAction.performClick())
        assertEquals("", edit.text.toString())
    }
}
