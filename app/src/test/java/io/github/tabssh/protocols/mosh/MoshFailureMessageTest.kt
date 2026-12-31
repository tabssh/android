package io.github.tabssh.protocols.mosh

import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** mosh-server reports why it failed on stderr; the fallback notice has to carry it. */
@RunWith(RobolectricTestRunner::class)
class MoshFailureMessageTest {

    private val resolver = UiTextResolver { id, args ->
        when (id) {
            R.string.mosh_error_not_installed -> "mosh-server is not installed on the remote host"
            R.string.mosh_error_locale -> "mosh-server needs a UTF-8 locale on the remote host"
            R.string.mosh_error_failed -> "mosh-server failed: ${args.firstOrNull()}"
            R.string.mosh_error_no_output -> "mosh-server produced no output"
            else -> "mosh error $id"
        }
    }

    @Test
    fun aMissingServerIsNamed() {
        assertEquals(
            "mosh-server is not installed on the remote host",
            MoshHandoff.bootstrapFailureMessage("", "bash: line 1: mosh-server: command not found\n", resolver)
        )
    }

    @Test
    fun aMissingLocaleIsNamed() {
        assertEquals(
            "mosh-server needs a UTF-8 locale on the remote host",
            MoshHandoff.bootstrapFailureMessage("", "mosh-server needs a UTF-8 native locale to run.\n", resolver)
        )
    }

    @Test
    fun otherErrorsAreQuotedWithoutControlCharacters() {
        assertEquals(
            "mosh-server failed: Permission denied",
            MoshHandoff.bootstrapFailureMessage("", "\n\u001b\u0007Permission denied\nmore\n", resolver)
        )
    }

    @Test
    fun silenceStaysSilence() {
        assertEquals("mosh-server produced no output", MoshHandoff.bootstrapFailureMessage("", "", resolver))
    }
}
