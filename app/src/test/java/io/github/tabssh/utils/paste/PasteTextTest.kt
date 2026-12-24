package io.github.tabssh.utils.paste

import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** A paste without a title is named after the app, and empty lines are not uploaded in bulk. */
class PasteTextTest {

    @Test
    fun `the default title carries the version and a readable date`() {
        val title = PasteText.defaultTitle("1.2.3", Date(0), Locale.US, TimeZone.getTimeZone("UTC"))

        assertTrue(title.startsWith("TabSSH 1.2.3 January 1, 1970"), title)
        assertTrue(title.endsWith("UTC"), title)
    }

    @Test
    fun `runs of empty lines become one and the ends are trimmed`() {
        assertEquals("a\n\n  b\nc", PasteText.tidy("\n\r\na\n\n \n\t\n  b\r\nc\n\n\n"))
        assertEquals("", PasteText.tidy("\n \n"))
    }
}
