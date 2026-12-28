package io.github.tabssh.terminal

import android.os.Looper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class TermuxBridgeCleanupCallbackTest {

    @Test
    fun `immediate EOF reports connected before disconnected and clears state`() = runBlocking {
        val events = mutableListOf<String>()
        val bridge = TermuxBridge()
        bridge.addListener(object : TermuxBridgeListener {
            override fun onConnected() {
                events += "connected"
            }
            override fun onDisconnected() {
                events += "disconnected"
            }
            override fun onScreenChanged() = Unit
            override fun onTitleChanged(title: String) = Unit
            override fun onBell() = Unit
            override fun onColorsChanged() = Unit
            override fun onCursorStateChanged(visible: Boolean) = Unit
            override fun onCopyToClipboard(text: String) = Unit
            override fun onPasteFromClipboard() = Unit
            override fun onError(e: Exception) = Unit
        })

        try {
            bridge.connect(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream())
            withTimeout(5_000) { bridge.isConnected.first { !it } }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("connected", "disconnected"), events)
        } finally {
            bridge.cleanup()
        }
    }

    @Test
    fun `cleanup from IO delivers disconnect before clearing listeners on main`() {
        val events = mutableListOf<String>()
        val bridge = TermuxBridge()
        val input = PipedInputStream()
        val inputWriter = PipedOutputStream(input)
        bridge.addListener(object : TermuxBridgeListener {
            override fun onConnected() {
                events += "connected"
            }

            override fun onDisconnected() {
                events += "disconnected"
            }

            override fun onScreenChanged() = Unit
            override fun onTitleChanged(title: String) = Unit
            override fun onBell() = Unit
            override fun onColorsChanged() = Unit
            override fun onCursorStateChanged(visible: Boolean) = Unit
            override fun onCopyToClipboard(text: String) = Unit
            override fun onPasteFromClipboard() = Unit
            override fun onError(e: Exception) = Unit
        })

        bridge.connect(input, ByteArrayOutputStream())
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val cleanupExecutor = Executors.newSingleThreadExecutor()
        try {
            cleanupExecutor.submit { bridge.cleanup() }.get(5, TimeUnit.SECONDS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("connected", "disconnected"), events)
        } finally {
            cleanupExecutor.shutdownNow()
            inputWriter.close()
        }
    }
}
