package io.github.tabssh.ssh.connection

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** A connection lost during authentication is not a rejected credential. */
class AuthDropDetectorTest {

    private object Silent : com.jcraft.jsch.Logger {
        override fun isEnabled(level: Int) = false
        override fun log(level: Int, message: String?) = Unit
    }

    private val warn = com.jcraft.jsch.Logger.WARN

    @Test
    fun `an io error during authentication counts as a dropped connection`() {
        val detector = AuthDropDetector(Silent)

        assertTrue(detector.isEnabled(warn))
        detector.log(warn, "an exception during authentication\nx", java.io.IOException("End of IO Stream Read"))

        assertTrue(detector.dropped)
    }

    @Test
    fun `a rejected credential or an unrelated warning does not`() {
        val detector = AuthDropDetector(Silent)

        detector.log(warn, "an exception during authentication\nx", com.jcraft.jsch.JSchException("bad signature"))
        detector.log(warn, "channel closed", java.io.IOException("Pipe closed"))

        assertFalse(detector.dropped)
    }

    @Test
    fun `the dropped connection message is not read as an authentication error`() {
        val error = AuthDroppedException(com.jcraft.jsch.JSchException("Auth fail"))

        assertFalse(isAuthRejection(error.message))
        assertTrue(isAuthRejection("Auth fail for methods 'publickey'"))
    }
}
