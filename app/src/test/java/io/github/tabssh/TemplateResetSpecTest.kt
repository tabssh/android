package io.github.tabssh

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

class TemplateResetSpecTest {
    private val projectDir: File
        get() = File(System.getProperty("tabssh.projectDir") ?: ".").absoluteFile

    private fun section(path: String, heading: String): List<String> {
        val lines = File(projectDir, path).readLines()
        var found = false
        var inFence = false
        var inComment = false
        return buildList {
            for (line in lines) {
                if (line.trim().startsWith("```")) {
                    inFence = !inFence
                    continue
                }
                if (inFence) continue
                if (!inComment && line.contains("<!--")) inComment = true
                if (inComment) {
                    if (line.contains("-->")) inComment = false
                    continue
                }
                if (line.trim() == heading) {
                    found = true
                    continue
                }
                if (found && line.startsWith("## ")) break
                if (found) add(line)
            }
        }
    }

    @Test
    fun `build reset constants match current AI and SPEC`() {
        val title = File(projectDir, "AI.md").readLines().firstNotNullOf { line ->
            Regex("^# .* - \\d+\\.\\d+\\.(\\d{12})$").find(line)?.groupValues?.get(1)
        }
        val aiSection = section("AI.md", "## No Migrations")
        val aiCutoff = aiSection.firstNotNullOf { line ->
            Regex("reset cutoff\\*\\* is `(\\d{12})`").find(line)?.groupValues?.get(1)
        }
        val specSection = section("SPEC.md", "## App reset")
        val resetValues = specSection.mapNotNull { Regex("^\\s*app_reset\\s*:\\s*(.*?)\\s*$").find(it)?.groupValues?.get(1)?.trim()?.lowercase() }
        val booleanRow = section("AI.md", "## Boolean Handling").first { it.startsWith("| `1`") }
        val booleanCells = booleanRow.split('|')
        val truthy = Regex("`([^`]*)`").findAll(booleanCells[1]).map { it.groupValues[1] }.toSet()
        val falsey = Regex("`([^`]*)`").findAll(booleanCells[2]).map { it.groupValues[1] }.toSet()
        val enabled = resetValues.isNotEmpty() && resetValues.all { it in truthy } && resetValues.none { it in falsey } && resetValues.distinct().size == 1
        val specCutoffs = specSection.mapNotNull { Regex("^\\s*reset_cutoff\\s*:\\s*(.*?)\\s*$").find(it)?.groupValues?.get(1)?.trim() }
        val expectedCutoff = maxOf(aiCutoff, if (enabled) specCutoffs.singleOrNull() ?: title else title)

        assertEquals(title, BuildConfig.TABSSH_SPEC_VERSION)
        assertEquals(enabled, BuildConfig.APP_RESET)
        assertEquals(expectedCutoff, BuildConfig.APP_RESET_CUTOFF)
    }
}
