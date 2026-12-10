package io.github.tabssh.ui.utils

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PowerActionLabelsTest {

    @Test
    fun `every power action the hypervisor screens send has a label`() {
        for (action in listOf("start", "stop", "shutdown", "reboot", "reset", "SOFTSTOP", "SOFTRESET", "restart")) {
            assertNotNull(PowerActionLabels.labelRes(action), "no label for $action")
        }
    }

    @Test
    fun `a label is the localized text and an unknown action is shown as it is`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("Start", PowerActionLabels.label(context, "start"))
        assertEquals("Soft stop", PowerActionLabels.label(context, "SOFTSTOP"))
        assertEquals("pause", PowerActionLabels.label(context, "pause"))
        assertNull(PowerActionLabels.labelRes("pause"))
    }
}
