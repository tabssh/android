package io.github.tabssh.hypervisor.console

import org.junit.Assert.assertEquals
import org.junit.Test

/** A pasted character split by the read buffer must not reach Proxmox's text frames in halves. */
class ConsoleUtf8BoundaryTest {
    private fun whole(vararg bytes: Int): Int {
        val data = ByteArray(bytes.size) { bytes[it].toByte() }
        return ConsoleWebSocketClient.completeUtf8Length(data, data.size)
    }

    @Test
    fun completeCharactersPassWhole() {
        assertEquals(2, whole(0x61, 0x62))
        assertEquals(3, whole(0x61, 0xC3, 0xA9))
        assertEquals(4, whole(0xF0, 0x9F, 0x98, 0x80))
    }

    @Test
    fun cutCharacterIsHeldBack() {
        assertEquals(1, whole(0x61, 0xC3))
        assertEquals(1, whole(0x61, 0xE2, 0x82))
        assertEquals(0, whole(0xF0, 0x9F, 0x98))
    }

    @Test
    fun bytesThatAreNotUtf8AreNotHeld() {
        assertEquals(2, whole(0x61, 0x80))
        assertEquals(4, whole(0x80, 0x80, 0x80, 0x80))
    }
}
