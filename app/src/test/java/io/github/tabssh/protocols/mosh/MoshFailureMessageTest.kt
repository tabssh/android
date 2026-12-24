package io.github.tabssh.protocols.mosh

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** mosh-server reports why it failed on stderr; the fallback notice has to carry it. */
@RunWith(RobolectricTestRunner::class)
class MoshFailureMessageTest {

    @Test
    fun aMissingServerIsNamed() {
        assertEquals(
            "mosh-server is not installed on the remote host",
            MoshHandoff.bootstrapFailureMessage("", "bash: line 1: mosh-server: command not found\n")
        )
    }

    @Test
    fun aMissingLocaleIsNamed() {
        assertEquals(
            "mosh-server needs a UTF-8 locale on the remote host",
            MoshHandoff.bootstrapFailureMessage("", "mosh-server needs a UTF-8 native locale to run.\n")
        )
    }

    @Test
    fun otherErrorsAreQuotedWithoutControlCharacters() {
        assertEquals(
            "mosh-server failed: Permission denied",
            MoshHandoff.bootstrapFailureMessage("", "\n\u001b\u0007Permission denied\nmore\n")
        )
    }

    @Test
    fun silenceStaysSilence() {
        assertEquals("mosh-server produced no output", MoshHandoff.bootstrapFailureMessage("", ""))
    }
}
