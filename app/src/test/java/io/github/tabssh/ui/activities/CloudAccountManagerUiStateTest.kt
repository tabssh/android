package io.github.tabssh.ui.activities

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import io.github.tabssh.cloud.CloudInstanceState
import io.github.tabssh.databinding.ActivityCloudManagerBinding
import io.github.tabssh.ui.adapters.CloudInstanceAdapter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CloudAccountManagerUiStateTest {

    private data class Screen(
        val binding: ActivityCloudManagerBinding,
        val renderer: CloudAccountManagerScreenRenderer,
        val retryCount: IntArray,
        val degradedMessages: MutableList<String>
    )

    private fun screen(): Screen {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val context = ContextThemeWrapper(app, R.style.Theme_TabSSH)
        val binding = ActivityCloudManagerBinding.inflate(LayoutInflater.from(context))
        val retryCount = intArrayOf(0)
        val degradedMessages = mutableListOf<String>()
        val adapter = CloudInstanceAdapter({}, {}, {}, {})
        binding.recyclerInstances.layoutManager = LinearLayoutManager(context)
        binding.recyclerInstances.adapter = adapter
        return Screen(
            binding,
            CloudAccountManagerScreenRenderer(binding, adapter, { retryCount[0]++ }, degradedMessages::add),
            retryCount,
            degradedMessages
        )
    }

    private fun instance(name: String) = CloudInstanceState(
        id = "instance-1",
        name = name,
        ip = "192.0.2.10",
        privateIp = null,
        status = "running",
        rawStatus = "RUNNING",
        region = "test-region"
    )

    private fun layout(binding: ActivityCloudManagerBinding) {
        val width = 480
        val height = 800
        binding.root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        binding.root.layout(0, 0, width, height)
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun loading_showsProgressAndHidesResultStates() {
        val screen = screen()

        screen.renderer.showLoading()

        assertEquals(View.VISIBLE, screen.binding.progressLoading.visibility)
        assertEquals(View.GONE, screen.binding.layoutEmptyState.visibility)
        assertEquals(View.GONE, screen.binding.layoutErrorState.visibility)
    }

    @Test
    fun empty_success_showsMeaningfulEmptyMessageWithoutProgress() {
        val screen = screen()

        screen.renderer.showSuccess(emptyList())

        assertEquals(View.GONE, screen.binding.progressLoading.visibility)
        assertEquals(View.VISIBLE, screen.binding.layoutEmptyState.visibility)
        assertEquals(
            screen.binding.root.context.getString(R.string.cloud_manager_empty_hint),
            (screen.binding.layoutEmptyState.getChildAt(2) as TextView).text
        )
    }

    @Test
    fun successful_load_rendersInstanceRowAndHidesFeedbackPanels() {
        val screen = screen()

        screen.renderer.showSuccess(listOf(instance("api-host")))
        layout(screen.binding)

        assertEquals(View.GONE, screen.binding.progressLoading.visibility)
        assertEquals(View.VISIBLE, screen.binding.recyclerInstances.visibility)
        assertEquals(View.GONE, screen.binding.layoutEmptyState.visibility)
        assertEquals(View.GONE, screen.binding.layoutErrorState.visibility)
        assertEquals(
            "api-host",
            screen.binding.recyclerInstances.findViewHolderForAdapterPosition(0)
                ?.itemView?.findViewById<TextView>(R.id.text_instance_name)?.text
        )
    }

    @Test
    fun failure_withoutCache_showsMessageAndWorkingRetryAction() {
        val screen = screen()
        val message = "Could not load instances. Check the connection and retry."

        screen.renderer.showFailure(message, emptyList())
        screen.binding.buttonRetry.performClick()

        assertEquals(View.GONE, screen.binding.progressLoading.visibility)
        assertEquals(View.VISIBLE, screen.binding.layoutErrorState.visibility)
        assertEquals(message, screen.binding.errorMessage.text)
        assertTrue(screen.binding.buttonRetry.isEnabled)
        assertEquals(1, screen.retryCount[0])
    }

    @Test
    fun failed_refresh_withCache_keepsInstancesVisibleAndReportsDegradedState() {
        val screen = screen()
        val cached = listOf(instance("cached-host"))
        val message = "Live refresh failed; showing saved instances."

        screen.renderer.showLoading(cached)
        screen.renderer.showFailure(message, cached)
        layout(screen.binding)

        assertEquals(View.GONE, screen.binding.progressLoading.visibility)
        assertEquals(View.VISIBLE, screen.binding.recyclerInstances.visibility)
        assertEquals(View.GONE, screen.binding.layoutErrorState.visibility)
        assertEquals(
            "cached-host",
            screen.binding.recyclerInstances.findViewHolderForAdapterPosition(0)
                ?.itemView?.findViewById<TextView>(R.id.text_instance_name)?.text
        )
        assertEquals(listOf(message), screen.degradedMessages)
        assertFalse(screen.binding.layoutEmptyState.visibility == View.VISIBLE)
    }
}
