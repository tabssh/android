package io.github.tabssh.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertTrue
import org.junit.Test

/**
 * AI.md PART 7, "Forms, fields and filters": the input type, IME action and autofill hint follow the kind of field.
 * Every text field in the layouts is classified by its id and checked against the table in the spec.
 */
class FormFieldsTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val fieldTags = setOf("EditText", "TextInputEditText", "AppCompatEditText")

    private data class Field(val file: String, val id: String, val inputType: String, val hints: String, val ime: String)

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("$path not found")

    private val fields: List<Field> by lazy {
        projectFile("app/src/main/res").listFiles { f -> f.isDirectory && f.name.startsWith("layout") }!!.flatMap { dir ->
            dir.listFiles { f -> f.extension == "xml" }!!.sortedBy { it.name }.flatMap { file ->
                val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
                val all = doc.getElementsByTagName("*")
                (0 until all.length).map { all.item(it) as org.w3c.dom.Element }
                    .filter { it.tagName.substringAfterLast('.') in fieldTags }
                    .map {
                        Field(
                            file.name,
                            it.getAttributeNS(androidNs, "id").substringAfterLast('/'),
                            it.getAttributeNS(androidNs, "inputType"),
                            it.getAttributeNS(androidNs, "autofillHints"),
                            it.getAttributeNS(androidNs, "imeOptions")
                        )
                    }
            }
        }
    }

    private fun words(id: String) = id.lowercase().split('_')

    @Test
    fun `a password field is a password input with a password autofill hint`() {
        val bad = fields.filter { "textPassword" in it.inputType }
            .filter { it.hints != "password" && it.hints != "newPassword" }
        assertTrue(bad.isEmpty(), "password fields without a password autofill hint: ${bad.map { "${it.file}:${it.id}" }}")
    }

    @Test
    fun `a username field has the username hint and no suggestions`() {
        val bad = fields.filter { f -> f.inputType.isNotEmpty() && f.inputType != "none" && ("username" in words(f.id) || "user" in words(f.id)) }
            .filter { it.hints != "username" || "textNoSuggestions" !in it.inputType }
        assertTrue(bad.isEmpty(), "username fields without the hint or textNoSuggestions: ${bad.map { "${it.file}:${it.id}" }}")
    }

    @Test
    fun `a search or filter field has the search action`() {
        val bad = fields.filter { f -> words(f.id).any { it == "search" || it == "filter" } && f.inputType.startsWith("text") }
            .filter { "actionSearch" !in it.ime }
        assertTrue(bad.isEmpty(), "search fields without actionSearch: ${bad.map { "${it.file}:${it.id}" }}")
    }

    @Test
    fun `a port field is numeric`() {
        val bad = fields.filter { f -> words(f.id).lastOrNull() == "port" && f.inputType != "none" && f.inputType.isNotEmpty() }
            .filter { !it.inputType.startsWith("number") }
        assertTrue(bad.isEmpty(), "port fields that are not numeric: ${bad.map { "${it.file}:${it.id}" }}")
    }
}
