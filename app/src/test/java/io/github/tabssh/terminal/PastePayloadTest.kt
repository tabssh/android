package io.github.tabssh.terminal

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PastePayloadTest {

    @Test
    fun `without bracketed paste line breaks never reach the remote`() {
        val out = PastePayload.build("https://a.example/x\nhttps://b.example/y\n", bracketed = false)
        assertEquals("https://a.example/x https://b.example/y", out)
        assertFalse(out.contains('\r') || out.contains('\n'))
    }

    @Test
    fun `without bracketed paste CRLF and blank lines collapse to one space`() {
        assertEquals("one two three", PastePayload.build("one\r\n\r\ntwo\rthree\r\n", bracketed = false))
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
