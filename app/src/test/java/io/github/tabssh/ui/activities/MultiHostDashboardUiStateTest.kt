package io.github.tabssh.ui.activities

import android.view.LayoutInflater
import io.github.tabssh.R
import io.github.tabssh.databinding.ItemDashboardHostCardBinding
import io.github.tabssh.performance.CpuMetrics
import io.github.tabssh.performance.DiskMetrics
import io.github.tabssh.performance.LoadMetrics
import io.github.tabssh.performance.MemoryMetrics
import io.github.tabssh.performance.NetworkMetrics
import io.github.tabssh.performance.PerformanceMetrics
import io.github.tabssh.performance.PlatformInfo
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Visible loading and successful metric states rendered by the dashboard card holder. */
@RunWith(RobolectricTestRunner::class)
class MultiHostDashboardUiStateTest {

    @Test
    fun `dashboard metric loading state shows placeholders`() {
        val activity = Robolectric.buildActivity(MultiHostDashboardActivity::class.java).get()
        val binding = ItemDashboardHostCardBinding.inflate(LayoutInflater.from(activity))
        activity.HostCardHolder(binding).renderMetricState(metrics = null, error = null)

        val placeholder = activity.getString(R.string.dashboard_placeholder_ellipsis)
        assertEquals(placeholder, binding.tvCpu.text)
        assertEquals(placeholder, binding.tvMem.text)
        assertEquals(placeholder, binding.tvDisk.text)
        assertEquals(activity.getString(R.string.dashboard_load_ellipsis), binding.tvLoad.text)
        assertEquals(activity.getString(R.string.dashboard_uptime_ellipsis), binding.tvUptime.text)
        assertEquals(activity.getString(R.string.dashboard_net_ellipsis), binding.tvNet.text)
        assertEquals(activity.getString(R.string.dashboard_procs_ellipsis), binding.tvProcs.text)
        assertTrue(binding.tvOsIcon.text.isEmpty())
    }

    @Test
    fun `dashboard metric success state shows server metrics`() {
        val activity = Robolectric.buildActivity(MultiHostDashboardActivity::class.java).get()
        val binding = ItemDashboardHostCardBinding.inflate(LayoutInflater.from(activity))
        val metrics = PerformanceMetrics(
            cpuUsage = CpuMetrics(10f, 20f, 70f, 0f, 30f, coreCount = 2),
            memoryUsage = MemoryMetrics(1000, 650, 350, 350, 0, 65f),
            diskUsage = DiskMetrics(1000, 420, 580, 42f, "/"),
            networkStats = NetworkMetrics(1024, 2048, 1, 2, 10_000, 20_000),
            loadAverage = LoadMetrics(0.5f, 1f, 1.5f, 3, 100, 3_600),
            platformInfo = PlatformInfo("Linux", "6.1", "Ubuntu", "24.04", "", "x86_64", "host", "6.1.0-test")
        )

        activity.HostCardHolder(binding).renderMetricState(metrics, error = null)

        assertEquals(metrics.platformInfo.getOsIcon(), binding.tvOsIcon.text)
        assertEquals(30, binding.pbCpu.progress)
        assertEquals(activity.getString(R.string.dashboard_percent_fmt, 30), binding.tvCpu.text)
        assertEquals(65, binding.pbMem.progress)
        assertEquals(activity.getString(R.string.dashboard_percent_fmt, 65), binding.tvMem.text)
        assertEquals(42, binding.pbDisk.progress)
        assertEquals(activity.getString(R.string.dashboard_percent_fmt, 42), binding.tvDisk.text)
        assertEquals(activity.getString(R.string.dashboard_load_fmt, 25, 50, 75), binding.tvLoad.text)
        assertEquals(activity.getString(R.string.dashboard_procs_fmt, 3, 100), binding.tvProcs.text)
        assertTrue(binding.tvSubtitle.text.contains("Ubuntu 24.04"))
    }
}
