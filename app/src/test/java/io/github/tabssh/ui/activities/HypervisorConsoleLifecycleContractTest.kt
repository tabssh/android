package io.github.tabssh.ui.activities

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

/** Guards delayed console callbacks from retaining or touching destroyed screens. */
class HypervisorConsoleLifecycleContractTest {
    @Test
    fun hypervisorConsoleManagersWaitForWebSocketOpenRatherThanDelay() {
        val manager = projectFile("app/src/main/java/io/github/tabssh/hypervisor/console/HypervisorConsoleManager.kt").readText()
        val webSocket = projectFile("app/src/main/java/io/github/tabssh/hypervisor/console/ConsoleWebSocketClient.kt").readText()

        assertTrue(manager.contains("if (!wsClient.awaitConnected())"))
        assertTrue(manager.contains("if (!xcpClient.awaitConnected())"))
        assertTrue(manager.contains("if (!xoClient.awaitConnected())"))
        assertTrue(!manager.contains("delay(500)"), "fixed handshake delays must not stand in for connection readiness")
        assertTrue(webSocket.contains("connectionReady.complete(Unit)"))
        assertTrue(webSocket.contains("withTimeout(timeoutMillis) { connectionReady.await() }"))
    }

    @Test
    fun failedOrCancelledConsoleStartupClosesUnownedTransports() {
        val source = projectFile("app/src/main/java/io/github/tabssh/hypervisor/console/HypervisorConsoleManager.kt").readText()
        listOf(
            "connectProxmoxConsole(",
            "connectXCPngConsole(",
            "connectXenOrchestraConsole("
        ).forEach { signature ->
            val method = source.substringAfter("suspend fun $signature")
                .substringBefore("\n    /**\n     * Connect to ")
            assertTrue(
                method.contains("finally") && method.contains("cleanupFailedConnection()"),
                "$signature must release transports on non-handoff exits"
            )
        }
    }

    @Test
    fun consoleOwnersDetachAndGuardQueuedUiCallbacks() {
        listOf("ProxmoxManagerActivity.kt", "XCPngManagerActivity.kt").forEach { name ->
            val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/$name").readText()
            val destroy = source.substringAfter("override fun onDestroy()")
                .substringBefore("super.onDestroy()")
            val listener = source.substringAfter("val listener = object :")
                .substringBefore("\n            try {")
            val disconnectCallback = listener.substringAfter("override fun onDisconnected")
                .substringBefore("override fun onError")
            val graphicalCallback = listener.substringAfter("override fun onSwitchToGraphical")

            assertTrue(destroy.contains("detachListener()"), "$name detaches console listeners")
            assertTrue(disconnectCallback.contains("isFinishing || isDestroyed"), "$name guards disconnect callbacks")
            assertTrue(graphicalCallback.contains("isFinishing || isDestroyed"), "$name guards graphical callbacks")
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
