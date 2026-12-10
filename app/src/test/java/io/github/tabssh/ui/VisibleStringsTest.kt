package io.github.tabssh.ui

import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertTrue

/**
 * AI.md PART 7, "No key-shaped text": a visible string never shows a resource name, a translation key (`widgets.clock`),
 * `null`, `undefined`, `NaN` or an unfilled `{name}` placeholder. Every string the app can show comes from a string
 * resource, so the resources are checked for those shapes.
 */
class VisibleStringsTest {

    private val keyShape = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
    private val bracePlaceholder = Regex("\\{[A-Za-z_][A-Za-z0-9_]*}")
    private val bareWords = setOf("null", "undefined", "nan")

    // A file name or a domain looks like a dotted key but is real text (compose.yaml, pastebin.com).
    private val fileOrDomainEnd = setOf("yaml", "yml", "json", "txt", "md", "xml", "sh", "conf", "cfg", "ini", "com", "org", "net", "io", "us", "st", "dev")

    // Strings that explain the placeholder syntax itself and so must show the braces as written.
    private val documentsBraceSyntax = setOf("snippet_edit_variables_tip")

    private fun projectFile(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("$path not found")

    private fun strings(): List<Triple<String, String, String>> =
        projectFile("app/src/main/res").listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!
            .flatMap { dir ->
                val file = File(dir, "strings.xml")
                if (!file.exists()) emptyList() else {
                    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                    val nodes = doc.getElementsByTagName("string")
                    (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
                        .filter { it.getAttribute("translatable") != "false" }
                        .map { Triple(dir.name, it.getAttribute("name"), it.textContent.trim()) }
                }
            }

    @Test
    fun `no string is a translation key or a bare null`() {
        val bad = strings().filter { (_, _, v) ->
            (keyShape.matches(v) && v.substringAfterLast('.') !in fileOrDomainEnd) || v.lowercase() in bareWords
        }
        assertTrue(bad.isEmpty(), "key-shaped or empty-value strings: ${bad.map { "${it.first}/${it.second}=${it.third}" }}")
    }

    @Test
    fun `no string carries an unfilled brace placeholder`() {
        val bad = strings().filter { (_, name, v) -> name !in documentsBraceSyntax && bracePlaceholder.containsMatchIn(v) }
        assertTrue(bad.isEmpty(), "strings with {name} placeholders: ${bad.map { "${it.first}/${it.second}" }}")
    }

    @Test
    fun `no string is blank`() {
        val bad = strings().filter { (_, _, v) -> v.isEmpty() }
        assertTrue(bad.isEmpty(), "blank strings: ${bad.map { "${it.first}/${it.second}" }}")
    }
}
