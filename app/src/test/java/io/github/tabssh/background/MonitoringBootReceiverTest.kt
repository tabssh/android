package io.github.tabssh.background

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

class MonitoringBootReceiverTest {

    @Test
    fun `boot and package update restore all periodic worker schedules`() {
        val source = listOf(
            File("app/src/main/java/io/github/tabssh/background/MonitoringBootReceiver.kt"),
            File("../app/src/main/java/io/github/tabssh/background/MonitoringBootReceiver.kt")
        ).firstOrNull { it.isFile }?.readText()
            ?: error("MonitoringBootReceiver.kt not found from ${File(".").absoluteFile}")
        val actions = source.substringAfter("when (intent.action)").substringBefore("\n            }\n        }")

        assertTrue(actions.contains("Intent.ACTION_BOOT_COMPLETED"))
        assertTrue(actions.contains("Intent.ACTION_MY_PACKAGE_REPLACED"))
        assertTrue(actions.contains("HostAvailabilityWorker.schedule(context)"))
        assertTrue(actions.contains("RenewalReminderWorker.schedule(context)"))
        assertTrue(actions.contains("ContainerUpdateCheckWorker.schedule(context)"))
        assertTrue(actions.contains("AppUpdateWorker.schedule(context)"))
        assertTrue(actions.contains("SyncWorkScheduler(context).schedulePeriodicSync()"))
    }
}
