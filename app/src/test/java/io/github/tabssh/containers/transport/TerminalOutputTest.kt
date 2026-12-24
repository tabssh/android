package io.github.tabssh.containers.transport

import io.github.tabssh.utils.Utf8ChunkDecoder
import kotlin.test.assertEquals
import org.junit.Test

/** A command run in a terminal comes back with terminal line endings. */
class TerminalOutputTest {

    @Test
    fun `a line redrawn with carriage returns keeps its final state`() {
        assertEquals("a\nc\nd\n", SshExecRunner.plainLines("a\r\nb\rc\nd\r\n"))
    }

    @Test
    fun `a progress bar collapses to its last redraw`() {
        val printed = "repo [ === ] ETA\rrepo [  ===] ETA\rrepo 3.0 kB 00:00\r\nnext 10%\r"

        assertEquals("repo 3.0 kB 00:00\nnext 10%", SshExecRunner.plainLines(printed))
    }

    @Test
    fun `escape sequences are dropped`() {
        assertEquals("ok\n", SshExecRunner.plainLines("\u001B[1;32mok\u001B[0m\r\n"))
    }

    @Test
    fun `a character split between two reads stays whole`() {
        val bytes = "é".toByteArray()
        val decoder = Utf8ChunkDecoder()

        val text = decoder.decode(bytes.copyOfRange(0, 1), 1) + decoder.decode(bytes.copyOfRange(1, 2), 1)

        assertEquals("é", text)
    }
}
