package io.github.tabssh.ssh.connection

import com.jcraft.jsch.JSchException
import java.io.IOException
import java.net.SocketException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A connection dropped by the server or network is tried once more; a refused one is not. */
class TransientConnectErrorTest {

    @Test
    fun aResetWrappedByTheSshLibraryIsRetried() {
        val reset = SocketException("Connection reset")
        val wrapped = JSchException("Session.connect: java.net.SocketException: Connection reset", reset)

        assertTrue(isTransientConnectError(wrapped))
        assertTrue(isTransientConnectError(JSchException("connection is closed by foreign host")))
        assertTrue(isTransientConnectError(IOException("End of IO Stream Read")))
    }

    @Test
    fun otherFailuresAreNot() {
        assertFalse(isTransientConnectError(JSchException("Auth fail")))
        assertFalse(isTransientConnectError(JSchException("java.net.ConnectException: Connection refused")))
        assertFalse(isTransientConnectError(IllegalStateException("Connection reset")))
    }
}
