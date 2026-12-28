package io.github.tabssh.terminal.emulator

import android.os.Looper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class TerminalEmulatorImmediateEofTest {
    @Test
    fun immediateEndOfStreamClearsCurrentConnectionState() = runBlocking {
        val emulator = TerminalEmulator(TerminalBuffer(24, 80))
        val events = mutableListOf<String>()
        val disconnected = CompletableDeferred<Unit>()
        emulator.addListener(object : TerminalListener {
            override fun onDataReceived(data: ByteArray) = Unit
            override fun onDataSent(data: ByteArray) = Unit
            override fun onTitleChanged(title: String) = Unit
            override fun onTerminalError(error: Exception) = Unit
            override fun onTerminalConnected() {
                events += "connected"
            }
            override fun onTerminalDisconnected() {
                events += "disconnected"
                disconnected.complete(Unit)
            }
        })
        try {
            emulator.connect(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream())
            withTimeout(5_000) {
                while (!disconnected.isCompleted) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(emulator.isActive.value)
            assertEquals(listOf("connected", "disconnected"), events)
        } finally {
            emulator.cleanup()
        }
    }
}
