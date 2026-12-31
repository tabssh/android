package io.github.tabssh.ui.views

import android.view.LayoutInflater
import androidx.core.content.ContextCompat
import io.github.tabssh.R
import io.github.tabssh.databinding.ItemDashboardEmptyBinding
import io.github.tabssh.ui.activities.MultiHostDashboardActivity
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Production-owned dashboard empty and load-error output required by AI.md PART 11. */
@RunWith(RobolectricTestRunner::class)
class UiSpecStateMatrixTest {

    private data class RenderedState(
        val message: CharSequence,
        val action: CharSequence,
        val messageColor: Int
    )

    private fun renderDashboardState(
        activity: MultiHostDashboardActivity,
        errorMessage: String?
    ): RenderedState {
        val binding = ItemDashboardEmptyBinding.inflate(LayoutInflater.from(activity))
        activity.EmptyStateHolder(binding).bind(errorMessage)
        return RenderedState(
            message = binding.tvEmptyMessage.text,
            action = binding.btnEmptyAction.text,
            messageColor = binding.tvEmptyMessage.currentTextColor
        )
    }

    @Test
    fun `dashboard empty state shows its real empty message and add action`() {
        val activity = Robolectric.buildActivity(MultiHostDashboardActivity::class.java).get()
        val state = renderDashboardState(activity, null)

        assertEquals(activity.getString(R.string.dashboard_empty_state), state.message)
        assertEquals(activity.getString(R.string.dashboard_add_hosts_title), state.action)
        assertEquals(
            ContextCompat.getColor(activity, R.color.on_surface_variant),
            state.messageColor
        )
    }

    @Test
    fun `dashboard load failure shows distinct error copy and retry action`() {
        val activity = Robolectric.buildActivity(MultiHostDashboardActivity::class.java).get()
        val reason = activity.getString(R.string.load_state_error_generic)
        val state = renderDashboardState(activity, reason)

        assertEquals(activity.getString(R.string.dashboard_load_error_fmt, reason), state.message)
        assertEquals(activity.getString(R.string.retry), state.action)
        assertEquals(ContextCompat.getColor(activity, R.color.status_error), state.messageColor)
        assertNotEquals(activity.getString(R.string.dashboard_empty_state), state.message)
    }
}
