package io.github.tabssh.storage.preferences

import org.junit.Test
import java.io.File
import kotlin.test.assertTrue

/**
 * AI.md PART 5, "Preferences": no raw store access outside the wrapper. The platform calls that open a
 * SharedPreferences file may appear only in the `storage.preferences` package; everything else goes through
 * [PreferenceManager] or [NamedPreferences].
 */
class RawStoreAccessTest {

    private fun projectFile(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("$path not found")

    @Test
    fun `only the preferences package opens a SharedPreferences file`() {
        val root = projectFile("app/src/main/java")
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" && !it.path.contains("/storage/preferences/") }
            .filter { file ->
                file.readLines().any { line ->
                    val code = line.trim()
                    !code.startsWith("//") && !code.startsWith("*") &&
                        (code.contains(".getSharedPreferences(") || code.contains("getDefaultSharedPreferences("))
                }
            }
            .map { it.relativeTo(root).path }
            .toList()
        assertTrue(offenders.isEmpty(), "raw SharedPreferences access outside the wrapper: $offenders")
    }
}
