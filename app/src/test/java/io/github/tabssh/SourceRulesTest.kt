package io.github.tabssh

import org.junit.Test
import java.io.File
import kotlin.test.assertTrue

/**
 * AI.md PART 0 "Kotlin Style & Idioms" and "NEVER DO": `!!` is forbidden outside test code, and a comment sits above the
 * code it explains, never after it on the same line.
 */
class SourceRulesTest {

    private fun root(): File =
        listOf(File("app/src"), File("src")).firstOrNull { it.exists() } ?: error("app/src not found")

    private fun kotlinFiles(sub: String): List<File> =
        File(root(), sub).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun isCommentLine(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
    }

    private val trailingComment = Regex("^[^/*\"]*[^\\s/*\"]\\s+//\\s")

    @Test
    fun `main code has no force unwrap`() {
        val bad = kotlinFiles("main").flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                if (!isCommentLine(line) && Regex("!!(?!=)").containsMatchIn(line.substringBefore("//"))) "${f.name}:${i + 1}" else null
            }
        }
        assertTrue(bad.isEmpty(), "force unwraps (!!) in main code: $bad")
    }

    @Test
    fun `no comment trails code on the same line`() {
        val bad = (kotlinFiles("main") + kotlinFiles("test")).flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val directive = line.contains("@Suppress") || line.contains("noinspection") || line.contains("://")
                if (!directive && !isCommentLine(line) && trailingComment.containsMatchIn(line)) "${f.name}:${i + 1}" else null
            }
        }
        assertTrue(bad.isEmpty(), "inline trailing comments: $bad")
    }
}
