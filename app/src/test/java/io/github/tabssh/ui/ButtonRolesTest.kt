package io.github.tabssh.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertTrue
import org.junit.Test

/**
 * AI.md PART 7, "Cards, switches, buttons and text": five button roles and nothing else, danger means destructive,
 * and an on/off choice is a switch row.
 */
class ButtonRolesTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val buttonTags = setOf("Button", "MaterialButton")

    private val allowedStyles = setOf(
        "@style/Widget.TabSSH.Button", "@style/Widget.TabSSH.Button.Outlined", "@style/Widget.TabSSH.Button.Tonal",
        "@style/Widget.TabSSH.Button.Danger", "@style/Widget.Material3.Button", "@style/Widget.Material3.Button.TonalButton",
        "@style/Widget.Material3.Button.OutlinedButton", "@style/Widget.Material3.Button.TextButton",
        "@style/Widget.Material3.Button.IconButton", "@style/Widget.Material3.Button.IconButton.Filled.Tonal",
        "?attr/materialButtonOutlinedStyle", "?attr/borderlessButtonStyle"
    )

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("$path not found")

    private data class Btn(val file: String, val id: String, val style: String, val text: String)

    private val buttons: List<Btn> by lazy {
        val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(projectFile("app/src/main/res/values/strings.xml")).getElementsByTagName("string")
            .let { n -> (0 until n.length).map { n.item(it) as org.w3c.dom.Element }.associate { it.getAttribute("name") to it.textContent } }
        projectFile("app/src/main/res/layout").listFiles { f -> f.extension == "xml" }!!.sortedBy { it.name }.flatMap { file ->
            val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
            val all = doc.getElementsByTagName("*")
            (0 until all.length).map { all.item(it) as org.w3c.dom.Element }
                .filter { it.tagName.substringAfterLast('.') in buttonTags }
                .map {
                    val text = it.getAttributeNS(androidNs, "text")
                    Btn(
                        file.name,
                        it.getAttributeNS(androidNs, "id").substringAfterLast('/'),
                        it.getAttribute("style"),
                        if (text.startsWith("@string/")) strings[text.removePrefix("@string/")].orEmpty() else text
                    )
                }
        }
    }

    @Test
    fun `a button uses one of the five roles and no feature colour`() {
        val bad = buttons.filter { it.style.isNotEmpty() && it.style !in allowedStyles }
        assertTrue(bad.isEmpty(), "buttons outside the five roles: ${bad.map { "${it.file}:${it.id}=${it.style}" }}")
    }

    @Test
    fun `a delete or remove button is a danger button`() {
        val destructive = Regex("^(delete|remove|revoke|discard|forget)\\b", RegexOption.IGNORE_CASE)
        val bad = buttons.filter { destructive.containsMatchIn(it.text.trim()) && it.style != "@style/Widget.TabSSH.Button.Danger" }
        assertTrue(bad.isEmpty(), "destructive buttons that are not danger: ${bad.map { "${it.file}:${it.id}(${it.text})" }}")
    }

    @Test
    fun `an on off preference is a switch row`() {
        val bad = projectFile("app/src/main/res/xml").listFiles { f -> f.extension == "xml" }!!.filter {
            Regex("<CheckBoxPreference\\b").containsMatchIn(it.readText())
        }.map { it.name }
        assertTrue(bad.isEmpty(), "preference screens with a check box instead of a switch: $bad")
    }
}
