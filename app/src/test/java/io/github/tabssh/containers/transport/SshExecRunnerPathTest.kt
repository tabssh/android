package io.github.tabssh.containers.transport

import kotlin.test.Test
import kotlin.test.assertTrue

class SshExecRunnerPathTest {

    private val wrapped = SshExecRunner.withRemotePath("docker ps")

    @Test
    fun `remote commands run after PATH is exported`() {
        assertTrue(wrapped.endsWith("export PATH; docker ps"))
    }

    @Test
    fun `remote PATH includes the standard and user bin directories`() {
        listOf(
            "/usr/local/bin",
            "/usr/local/sbin",
            "/usr/bin",
            "/usr/sbin",
            "/bin",
            "/sbin",
            "\$HOME/.local/bin",
            "\$HOME/bin"
        ).forEach { assertTrue(wrapped.contains(it), "missing $it") }
    }

    @Test
    fun `the existing PATH is kept ahead of the added directories`() {
        assertTrue(wrapped.startsWith("PATH=\"\${PATH:+\$PATH:}/usr/local/bin"))
    }
}
