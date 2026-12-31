package io.github.tabssh.ui.fragments

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import io.github.tabssh.R
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import io.github.tabssh.ui.adapters.HypervisorAdapter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Verifies the real hypervisor screen renderer for each state required by AI.md PART 11. */
@RunWith(RobolectricTestRunner::class)
class HypervisorsUiStateTest {
    private data class Screen(
        val renderer: HypervisorsUiRenderer,
        val recycler: RecyclerView,
        val empty: LinearLayout,
        val error: LinearLayout,
        val errorText: TextView,
        val progress: ProgressBar,
        val fab: FloatingActionButton,
        val addFirst: Button,
        val retry: Button,
        val adapter: HypervisorAdapter
    )

    private fun screen(): Pair<Activity, Screen> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_hypervisors, null, false)
        val recycler = root.findViewById<RecyclerView>(R.id.recycler_hypervisors)
        val adapter = HypervisorAdapter()
        recycler.adapter = adapter
        val empty = root.findViewById<LinearLayout>(R.id.empty_state)
        val error = root.findViewById<LinearLayout>(R.id.error_state)
        val errorText = root.findViewById<TextView>(R.id.text_error)
        val progress = root.findViewById<ProgressBar>(R.id.progress_bar)
        val fab = root.findViewById<FloatingActionButton>(R.id.fab_add)
        val addFirst = root.findViewById<Button>(R.id.button_add_first)
        val retry = root.findViewById<Button>(R.id.button_retry)
        return activity to Screen(
            HypervisorsUiRenderer(
                recycler,
                empty,
                error,
                errorText,
                progress,
                fab,
                addFirst,
                retry,
                adapter
            ),
            recycler,
            empty,
            error,
            errorText,
            progress,
            fab,
            addFirst,
            retry,
            adapter
        )
    }

    @Test
    fun `loading shows progress and hides result and actions`() {
        val (_, screen) = screen()

        screen.renderer.render(HypervisorsUiState.Loading())

        assertEquals(View.VISIBLE, screen.progress.visibility)
        assertEquals(View.GONE, screen.recycler.visibility)
        assertEquals(View.GONE, screen.empty.visibility)
        assertEquals(View.GONE, screen.error.visibility)
        assertEquals(View.GONE, screen.fab.visibility)
        assertFalse(screen.addFirst.isEnabled)
        assertFalse(screen.retry.isEnabled)
    }

    @Test
    fun `empty shows explanatory copy and add first hypervisor action`() {
        val (activity, screen) = screen()

        screen.renderer.render(HypervisorsUiState.Empty)

        assertEquals(View.GONE, screen.progress.visibility)
        assertEquals(View.GONE, screen.recycler.visibility)
        assertEquals(View.VISIBLE, screen.empty.visibility)
        assertEquals(View.GONE, screen.error.visibility)
        assertEquals(View.GONE, screen.fab.visibility)
        val emptyTitle = screen.empty.getChildAt(1) as TextView
        val emptyHint = screen.empty.getChildAt(2) as TextView
        assertEquals(activity.getString(R.string.hypervisor_list_empty_title), emptyTitle.text)
        assertEquals(activity.getString(R.string.hypervisor_list_empty_hint), emptyHint.text)
        assertEquals(activity.getString(R.string.hypervisor_edit_title_new), screen.addFirst.text)
        assertTrue(screen.addFirst.isEnabled)
    }

    @Test
    fun `success shows populated list and floating add action`() {
        val (activity, screen) = screen()
        val profile = HypervisorProfile(
            name = "Lab Proxmox",
            type = HypervisorType.PROXMOX,
            host = "pve.example.test",
            port = 8006,
            username = "root@pam"
        )

        screen.renderer.render(HypervisorsUiState.Success(listOf(profile)))

        assertEquals(View.GONE, screen.progress.visibility)
        assertEquals(View.VISIBLE, screen.recycler.visibility)
        assertEquals(View.GONE, screen.empty.visibility)
        assertEquals(View.GONE, screen.error.visibility)
        assertEquals(1, screen.adapter.itemCount)
        assertEquals(View.VISIBLE, screen.fab.visibility)
        assertEquals(activity.getString(R.string.hypervisor_edit_title_new), screen.fab.contentDescription)
        assertFalse(screen.addFirst.isEnabled)
        assertFalse(screen.retry.isEnabled)
    }

    @Test
    fun `error shows specific failure and retry and add actions`() {
        val (activity, screen) = screen()
        val reason = activity.getString(R.string.error_mapper_generic)
        val message = activity.getString(R.string.hypervisor_load_failed_fmt, reason)

        screen.renderer.render(HypervisorsUiState.Error(message))

        assertEquals(View.GONE, screen.progress.visibility)
        assertEquals(View.GONE, screen.recycler.visibility)
        assertEquals(View.GONE, screen.empty.visibility)
        assertEquals(View.VISIBLE, screen.error.visibility)
        assertEquals(message, screen.errorText.text)
        assertEquals(activity.getString(R.string.retry), screen.retry.text)
        assertTrue(screen.retry.isEnabled)
        assertEquals(View.VISIBLE, screen.fab.visibility)
        assertFalse(screen.addFirst.isEnabled)
    }
}
