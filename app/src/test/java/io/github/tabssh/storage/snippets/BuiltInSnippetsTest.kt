package io.github.tabssh.storage.snippets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInSnippetsTest {

    @Test
    fun `every built-in has a unique stable id`() {
        val all = BuiltInSnippets.all()
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue(all.all { BuiltInSnippets.isBuiltIn(it.id) })
        assertFalse(BuiltInSnippets.isBuiltIn("user-snippet"))
    }

    @Test
    fun `no built-in assumes a distro specific log path or a single init system`() {
        val tail = BuiltInSnippets.all().first { it.name == "Tail log" }
        assertFalse(tail.command.contains("/var/log/"))
        val restart = BuiltInSnippets.all().first { it.name == "Restart service" }
        assertTrue(restart.command.contains("service "))
    }

    @Test
    fun `system update script stays brace free so it has no placeholders`() {
        val update = BuiltInSnippets.all().first { it.name == "System update" }
        assertFalse(update.command.contains("{"))
    }

    @Test
    fun `system update script parses as POSIX shell`() {
        val update = BuiltInSnippets.all().first { it.name == "System update" }
        val process = ProcessBuilder("sh", "-n").start()
        process.outputStream.bufferedWriter().use { it.write(update.command) }
        assertEquals(0, process.waitFor())
    }

    @Test
    fun `AI alignment snippet is in AI category and remains literal`() {
        val snippet = BuiltInSnippets.all().single { it.name == "AI Project Alignment" }
        val expected = """
            Follow the gitcommit rules and testing rules and all other rules, also ensure you are on the main branch.
            so this project must be brought into alignment with AI.md and everything is in scope and that also ensure all server pages(also adhere to AI.md rules) and docs are current as part of the alignment.
            AI.md is always source of truth(Refer to PART 0-5), never the code and the code, docs, AUDIT.* and TODO.* are also probably inaccurate if they exists.
            Do not stop until all work is completed and verified. everything is in scope and must be implemented according to AI.md. Also AI.md may be updated as you are working so ensure what you are doing reflects current AI.md says.
            Log any AI.md issues such as contradictions to ~/Projects/github/claudemgr/TODO.TEMPLATES.md, search TODO.TEMPLATES.md and AI.md files before adding, I'll use it later to update my template files then will copy the fixed file to AI.md
            The TODO.TEMPLATES.md file is only for issues with in AI.md, for example line XXX contradicts line YYY in AI.md(AI.md file only, not for use for anything else, for project use TODO rules, I believe PART 0 rules)!
            You are to continue working through the entire AI.md file as if must be fully and correctly implemented, any test, build, lint, CI/CD errors must be fixed adhering to AI.md, you are not done until every word of AI.md is implemented as a successful test/build does not mean app is complete/finished.
            Also ensure there are no temp files/directories in the project dir.
            Also the AI.md file may change as you are working so ensure you always work from current file and not memory/context!
            Never stop if there is uncommitted work or failed CI/CD!
        """.trimIndent()

        assertEquals("AI", snippet.category)
        assertEquals(expected, snippet.command)
        assertFalse(snippet.hasVariables())
        assertTrue(snippet.getVariableSpecs().isEmpty())
        assertEquals(snippet.command, snippet.applyVariables(mapOf("TMPDIR" to "/tmp/changed")))
    }

    @Test
    fun `an old seeded copy shares the dedupe key of its built-in`() {
        val builtIn = BuiltInSnippets.all().first { it.name == "Listening ports" }
        assertEquals(
            BuiltInSnippets.dedupeKey(builtIn.name, builtIn.command),
            BuiltInSnippets.dedupeKey("Listening ports", "ss -tulnp")
        )
        assertEquals(
            BuiltInSnippets.dedupeKey("DNS lookup", BuiltInSnippets.all().first { it.name == "DNS lookup" }.command),
            BuiltInSnippets.dedupeKey(" DNS lookup ", "dig +short {host}")
        )
    }

    @Test
    fun `a user edited snippet with a built-in name keeps its own dedupe key`() {
        val builtIn = BuiltInSnippets.all().first { it.name == "Listening ports" }
        assertTrue(
            BuiltInSnippets.dedupeKey("Listening ports", "netstat -an | grep LISTEN") !=
                BuiltInSnippets.dedupeKey(builtIn.name, builtIn.command)
        )
    }
}
