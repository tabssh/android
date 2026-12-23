package io.github.tabssh.containers.transport

import kotlin.test.assertEquals
import org.junit.Test

/** A command run in a terminal comes back with terminal line endings. */
class TerminalOutputTest {

    @Test
    fun `carriage returns become plain line endings`() {
        assertEquals("a\nb\nc\nd\n", SshExecRunner.plainLines("a\r\nb\rc\nd\r\n"))
    }
}
