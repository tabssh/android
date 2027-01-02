package io.github.tabssh.ui.views

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class TerminalViewPasteGuardTest {

    @Test
    fun `multiline paste still requires confirmation without a terminal bridge`() {
        assertTrue(pasteRequiresConfirmation("first command\nsecond command", bridge = null))
    }

    @Test
    fun `single line paste does not require confirmation without a terminal bridge`() {
        assertFalse(pasteRequiresConfirmation("echo safe", bridge = null))
    }
}
