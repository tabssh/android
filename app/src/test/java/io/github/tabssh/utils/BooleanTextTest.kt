package io.github.tabssh.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BooleanTextTest {
    @Test
    fun truthyAndFalseyWordsAreReadWhateverTheirCaseAndPadding() {
        listOf("1", "yes", " TRUE ", "On", "enabled").forEach {
            assertTrue(it, it.isTruthy())
            assertFalse(it, it.isFalsey())
        }
        listOf("0", "no", " FALSE ", "Off", "disabled").forEach {
            assertTrue(it, it.isFalsey())
            assertFalse(it, it.isTruthy())
        }
    }

    @Test
    fun askEmptyAndUnknownWordsAreNeither() {
        listOf("ask", "", "  ", "maybe", "force", "auto").forEach {
            assertFalse(it, it.isTruthy())
            assertFalse(it, it.isFalsey())
        }
    }
}
