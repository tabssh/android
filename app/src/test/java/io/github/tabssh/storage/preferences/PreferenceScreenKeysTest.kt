package io.github.tabssh.storage.preferences

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Every preference a screen looks up by key must exist in a preferences XML. A renamed store key
 * once broke the Sync row of Settings because the code looked up a key the XML never had, and the
 * row silently did nothing.
 */
class PreferenceScreenKeysTest {

    private fun appDir(): File {
        var dir = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(6) {
            if (File(dir, "src/main/res/xml").isDirectory) return dir
            if (File(dir, "app/src/main/res/xml").isDirectory) return File(dir, "app")
            dir = dir.parentFile ?: return@repeat
        }
        error("app module not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `every preference looked up in code exists in a preferences xml`() {
        val app = appDir()
        val xmlKeys = File(app, "src/main/res/xml").listFiles { f -> f.name.startsWith("preferences_") }!!
            .flatMap { f -> Regex("""android:key="([^"]+)"""").findAll(f.readText()).map { it.groupValues[1] }.toList() }
            .toSet()
        val lookup = Regex("""findPreference(?:<[A-Za-z]+>)?\("([^"]+)"\)""")
        val missing = File(app, "src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> lookup.findAll(f.readText()).map { it.groupValues[1] to f.name } }
            .filter { it.first !in xmlKeys }
            .toList()
        assertTrue(missing.isEmpty(), "preference keys looked up but not in any preferences xml: $missing")
    }
}
