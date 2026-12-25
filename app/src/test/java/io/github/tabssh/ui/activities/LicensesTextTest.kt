package io.github.tabssh.ui.activities

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** LICENSE.md has the three parts the spec requires and the Licenses screen can show it. */
class LicensesTextTest {

    private val license = File("../LICENSE.md").readText()

    @Test
    fun `the license file has its three parts`() {
        val parts = license.lines().filter { it.startsWith("# ") && it.getOrNull(2)?.isDigit() == true }

        assertEquals(listOf("# 1. Source Code", "# 2. Built Binaries", "# 3. Attributions"), parts)
        assertTrue("GNU GENERAL PUBLIC LICENSE" in license)
    }

    @Test
    fun `paragraphs drop code fences and blank runs`() {
        assertEquals(
            listOf("# Title", "text\nmore"),
            LicensesActivity.paragraphs("# Title\n\n\n```\ntext\nmore\n```\n---\n")
        )
    }
}
