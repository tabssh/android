package io.github.tabssh.ssh.connection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A remote command runs in a terminal tab, so by default it gets a terminal. */
class ExecPtyTest {

    @Test
    fun aRemoteCommandGetsAPtyByDefault() {
        assertTrue(wantsPty("auto", "tmux new -A -s main"))
        assertTrue(wantsPty("auto", "exec bash -l"))
        assertTrue(wantsPty("auto", "sftp user@inner.example"))
    }

    @Test
    fun binaryProtocolCommandsDoNot() {
        assertFalse(wantsPty("auto", "sftp"))
        assertFalse(wantsPty("auto", "internal-sftp"))
        assertFalse(wantsPty("auto", "internal-sftp -l INFO"))
    }

    @Test
    fun requestTtyOverridesTheDefault() {
        assertFalse(wantsPty("no", "tmux attach"))
        assertTrue(wantsPty("force", "internal-sftp"))
        assertTrue(wantsPty("Yes", "sftp"))
    }
}
