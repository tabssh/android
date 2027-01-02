package io.github.tabssh.terminal

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PastePayloadTest {

    @Test
    fun `several lines without bracketed paste need the user's choice`() {
        assertTrue(PastePayload.runsLines("one\ntwo", bracketed = false))
        assertFalse(PastePayload.runsLines("one\ntwo", bracketed = true))
        assertFalse(PastePayload.runsLines("one\n", bracketed = false))
    }

    @Test
    fun `a confirmed paste keeps the lines as they were copied`() {
        assertEquals("one\r\rtwo\rthree\r", PastePayload.build("one\r\n\r\ntwo\nthree\n", bracketed = false))
    }

    @Test
    fun `a single line copied with its break does not press Enter`() {
        assertEquals("ls -l", PastePayload.build("ls -l\n", bracketed = false))
    }

    @Test
    fun `joining turns runs of line breaks into one space`() {
        assertEquals("one two three", PastePayload.joinLines("one\r\n\r\ntwo\rthree\r\n"))
    }

    @Test
    fun `large paste classification and joining preserve the full body`() {
        val body = "x".repeat(1_000_000) + "\r\n\r\ny"
        assertTrue(PastePayload.runsLines(body, bracketed = false))
        assertEquals("x".repeat(1_000_000) + " y", PastePayload.joinLines(body))
    }

    @Test
    fun `bracketed paste wraps the text and keeps lines as carriage returns`() {
        assertEquals("\u001b[200~a\rb\u001b[201~", PastePayload.build("a\nb", bracketed = true))
    }

    @Test
    fun `a pasted end marker cannot close the bracket early`() {
        val out = PastePayload.build("ls\u001b[201~\nrm -rf x", bracketed = true)
        assertEquals("\u001b[200~ls\rrm -rf x\u001b[201~", out)
    }

    @Test
    fun `an end marker hidden around another one is dropped too`() {
        val out = PastePayload.build("ls\u001b[2\u001b[201~01~\nrm -rf x", bracketed = true)
        assertEquals("\u001b[200~ls\rrm -rf x\u001b[201~", out)
    }

    @Test
    fun `single line text is unchanged`() {
        assertEquals("echo hi", PastePayload.build("echo hi", bracketed = false))
    }
}
