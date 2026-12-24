package io.github.tabssh.ui.utils

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContainerFocusHighlightTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun scrollContainersAreContainers() {
        assertTrue(ContainerFocusHighlight.isContainer(ScrollView(context)))
    }

    @Test
    fun buttonsAndClickableRowsAreNot() {
        assertFalse(ContainerFocusHighlight.isContainer(Button(context)))
        assertFalse(ContainerFocusHighlight.isContainer(LinearLayout(context).apply { isClickable = true }))
    }
}
