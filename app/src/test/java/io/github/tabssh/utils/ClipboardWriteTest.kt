package io.github.tabssh.utils

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

/** AI.md PART 6: every copy goes through ClipboardHelper, which owns the sensitive flag and the timed clear. */
class ClipboardWriteTest {

    @Test
    fun `only the clipboard helper writes the clipboard`() {
        val writers = File("src/main/java").walkTopDown()
            .filter { it.extension == "kt" && "setPrimaryClip" in it.readText() }
            .map { it.name }
            .toList()

        assertEquals(listOf("ClipboardHelper.kt"), writers)
    }
}
