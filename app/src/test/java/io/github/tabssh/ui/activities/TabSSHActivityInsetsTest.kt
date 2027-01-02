package io.github.tabssh.ui.activities

import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TabSSHActivityInsetsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun appliesSystemBarAndCutoutInsetsToBaselinePadding() {
        val view = FrameLayout(context).apply {
            setPadding(2, 4, 6, 8)
        }
        installWindowInsets(view)

        dispatchInsets(view, Insets.of(10, 24, 12, 16))

        assertEquals(12, view.paddingLeft)
        assertEquals(28, view.paddingTop)
        assertEquals(18, view.paddingRight)
        assertEquals(24, view.paddingBottom)
    }

    @Test
    fun reinsetsReplacePreviousInsetsAndRestoreBaselineWhenBarsHide() {
        val view = FrameLayout(context).apply {
            setPadding(2, 4, 6, 8)
        }
        installWindowInsets(view)

        dispatchInsets(view, Insets.of(0, 24, 0, 16))
        dispatchInsets(view, Insets.of(0, 12, 0, 8))
        assertEquals(16, view.paddingTop)
        assertEquals(16, view.paddingBottom)

        dispatchInsets(view, Insets.NONE)
        assertEquals(4, view.paddingTop)
        assertEquals(8, view.paddingBottom)
    }

    @Test
    fun imeInsetsMoveSharedContentAboveKeyboardAndRestoreWhenHidden() {
        val view = FrameLayout(context).apply {
            setPadding(2, 4, 6, 8)
        }
        installWindowInsets(view)

        dispatchInsets(view, Insets.of(0, 24, 0, 16), Insets.of(0, 0, 0, 300))

        assertEquals(308, view.paddingBottom)

        dispatchInsets(view, Insets.of(0, 24, 0, 16))

        assertEquals(24, view.paddingBottom)
    }

    private fun dispatchInsets(
        view: FrameLayout,
        systemInsets: Insets,
        imeInsets: Insets = Insets.NONE
    ) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                systemInsets
            )
            .setInsets(WindowInsetsCompat.Type.ime(), imeInsets)
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, insets)
    }
}
