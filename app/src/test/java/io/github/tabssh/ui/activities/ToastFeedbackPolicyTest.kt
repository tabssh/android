package io.github.tabssh.ui.activities

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeps application feedback on the screen instead of transient system toasts. */
class ToastFeedbackPolicyTest {

    @Test
    fun productionUiDoesNotUseToastForActionFeedback() {
        val sourceRoot = projectFile("app/src/main/java")
        val violations = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java") }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if ("Toast.makeText" in line) "${file.relativeTo(sourceRoot)}:${index + 1}" else null
                }
            }
            .toList()

        assertTrue("Toast feedback remains in production sources:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isDirectory }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
