package io.github.tabssh.storage.preferences

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.BuildConfig
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI.md PART 5, "Preferences": every key, its type and its default is listed once in the IDEA.md `### Preferences`
 * table, and a key outside the table is a defect. The default is defined once, in [PreferenceRegistry]; the preference
 * screens carry none. This test reads that table and checks it against the registry, against the wrapper's getters on
 * a fresh install, and against the preference XML (no default, no key outside the table).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PreferenceDefaultsTest {

    private data class Row(val key: String, val type: String, val default: String, val getter: String?)

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("$path not found from ${File(".").absoluteFile}")

    private val table: List<Row> by lazy {
        val lines = projectFile("IDEA.md").readLines()
        val start = lines.indexOfFirst { it.trim() == "### Preferences" }
        assertTrue(start >= 0, "IDEA.md has no ### Preferences section")
        lines.drop(start + 1).takeWhile { !it.startsWith("### ") }
            .filter { it.startsWith("| `") }
            .map { line ->
                val cells = line.trim().trim('|').split(Regex("(?<!\\\\)\\|")).map { it.trim() }
                fun code(cell: String) = cell.removePrefix("`").removeSuffix("`").replace("\\|", "|")
                Row(code(cells[0]), cells[1], code(cells[2]), cells[3].takeIf { it != "-" }?.let(::code))
            }
    }

    private fun expected(row: Row) = when (row.default) {
        "BuildConfig.DEBUG_LOG" -> BuildConfig.DEBUG_LOG.toString()
        "BuildConfig.TABSSH_SPEC_VERSION" -> BuildConfig.TABSSH_SPEC_VERSION
        else -> row.default
    }

    @Test
    fun `every key is listed once`() {
        val keys = table.map { it.key }
        assertEquals(keys.distinct(), keys, "duplicate keys: ${keys.groupBy { it }.filterValues { it.size > 1 }.keys}")
        assertTrue(keys.size > 90, "table has only ${keys.size} rows")
    }

    @Test
    fun `a fresh install gets the listed default from every wrapper getter`() {
        val prefs = PreferenceManager(ApplicationProvider.getApplicationContext<Application>())
        for (row in table.filter { it.getter != null }) {
            val value = PreferenceManager::class.java.getMethod(row.getter!!).invoke(prefs)
            assertEquals(expected(row), value?.toString() ?: "null", "default of ${row.key} (${row.getter})")
        }
    }

    private data class ScreenKey(val file: String, val key: String)

    private val screenKeys: List<ScreenKey> by lazy {
        val valueTags = setOf(
            "SwitchPreferenceCompat",
            "CheckBoxPreference",
            "SwitchPreference",
            "ListPreference",
            "EditTextPreference",
            "SeekBarPreference",
            "MultiSelectListPreference",
            "DropDownPreference"
        )
        projectFile("app/src/main/res/xml").listFiles { f -> f.extension == "xml" && f.name.startsWith("preferences_") }!!.sortedBy { it.name }.flatMap { file ->
            val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
            val all = doc.getElementsByTagName("*")
            (0 until all.length).map { all.item(it) as org.w3c.dom.Element }
                .filter { it.tagName.substringAfterLast('.') in valueTags && it.hasAttributeNS(androidNs, "key") }
                .map { ScreenKey(file.name, it.getAttributeNS(androidNs, "key")) }
        }
    }

    @Test
    fun `no preference screen has a key that is missing from the table`() {
        val listed = table.map { it.key }.toSet()
        val missing = screenKeys.filter { it.key !in listed }
        assertTrue(missing.isEmpty(), "keys outside the table: ${missing.map { "${it.file}:${it.key}" }}")
    }

    @Test
    fun `no preference screen writes a default`() {
        val offenders = projectFile("app/src/main/res/xml").listFiles { f -> f.name.startsWith("preferences_") && f.extension == "xml" }!!
            .filter { Regex("""\b(android|app):defaultValue\s*=""").containsMatchIn(it.readText()) }
            .map { it.name }
        assertTrue(offenders.isEmpty(), "preference XML must not carry android:defaultValue (the wrapper owns it): $offenders")
    }

    @Test
    fun `the registry holds exactly the keys of the table`() {
        val listed = table.map { it.key }.toSet()
        val registered = PreferenceRegistry.defaults.keys
        assertEquals(emptySet(), listed - registered, "keys in the table but not in the registry")
        assertEquals(emptySet(), registered - listed, "keys in the registry but not in the table")
    }

    @Test
    fun `the registry has the type and default listed in the table`() {
        for (row in table) {
            val value = PreferenceRegistry.defaults[row.key]
            if (row.default == "null") {
                assertEquals(null, value, "default of ${row.key}")
                continue
            }
            val type = when (row.type) {
                "Boolean" -> Boolean::class
                "Int" -> Int::class
                "Long" -> Long::class
                "String" -> String::class
                "StringSet" -> Set::class
                else -> error("unknown type ${row.type} of ${row.key}")
            }
            assertTrue(type.javaObjectType.isInstance(value), "type of ${row.key}: table ${row.type}, registry ${value?.javaClass?.simpleName}")
            // The screenshot level lists its default with an explanation of the switch-era rule.
            if (row.key == "security.screenshots") {
                assertTrue(row.default.startsWith(value.toString()), "default of ${row.key}")
            } else {
                assertEquals(expected(row), value.toString(), "default of ${row.key}")
            }
        }
    }
}
