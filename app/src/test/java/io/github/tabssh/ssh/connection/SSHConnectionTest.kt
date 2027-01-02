package io.github.tabssh.ssh.connection

import com.jcraft.jsch.JSch
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.storage.database.entities.ConnectionProfile
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for SSH connection value types (profile, state, auth, stats).
 */
class SSHConnectionTest {

    private lateinit var connectionProfile: ConnectionProfile

    @Before
    fun setUp() {
        connectionProfile = ConnectionProfile(
            id = "test-connection",
            name = "Test Server",
            host = "test.example.com",
            port = 22,
            username = "testuser",
            authType = AuthType.PASSWORD.name
        )
    }

    @Test
    fun `preferred cipher list includes the JSch ChaCha20 Poly1305 implementation`() {
        val config = Properties()
        applyPreferredCiphers(config)

        val preferred = config.getProperty("cipher.c2s").split(',')
        assertEquals(preferred, config.getProperty("cipher.s2c").split(','))
        assertEquals("chacha20-poly1305@openssh.com", preferred.first())
        assertTrue("chacha20-poly1305@openssh.com" in preferred)
        assertEquals(
            "com.jcraft.jsch.bc.ChaCha20Poly1305",
            JSch.getConfig("chacha20-poly1305@openssh.com")
        )
    }

    @Test
    fun `test connection profile creation`() {
        assertEquals("test-connection", connectionProfile.id)
        assertEquals("Test Server", connectionProfile.name)
        assertEquals("test.example.com", connectionProfile.host)
        assertEquals(22, connectionProfile.port)
        assertEquals("testuser", connectionProfile.username)
        assertEquals(AuthType.PASSWORD, connectionProfile.getAuthTypeEnum())
    }

    @Test
    fun `test connection profile display name`() {
        assertEquals("Test Server", connectionProfile.getDisplayName())

        val profileWithoutName = connectionProfile.copy(name = "")
        assertEquals("testuser@test.example.com:22", profileWithoutName.getDisplayName())
    }

    @Test
    fun `test auth type enum conversion`() {
        val passwordProfile = connectionProfile.copy(authType = "PASSWORD")
        assertEquals(AuthType.PASSWORD, passwordProfile.getAuthTypeEnum())

        val keyProfile = connectionProfile.copy(authType = "PUBLIC_KEY")
        assertEquals(AuthType.PUBLIC_KEY, keyProfile.getAuthTypeEnum())

        val invalidProfile = connectionProfile.copy(authType = "INVALID")
        // Default fallback
        assertEquals(AuthType.PASSWORD, invalidProfile.getAuthTypeEnum())
    }

    @Test
    fun `test connection state transitions`() {
        assertEquals("Disconnected", ConnectionState.DISCONNECTED.displayName)
        assertEquals("Connecting...", ConnectionState.CONNECTING.displayName)
        assertEquals("Connected", ConnectionState.CONNECTED.displayName)
        assertEquals("Error", ConnectionState.ERROR.displayName)

        assertFalse(ConnectionState.DISCONNECTED.isActive())
        assertTrue(ConnectionState.CONNECTING.isActive())
        assertTrue(ConnectionState.CONNECTED.isActive())
        assertFalse(ConnectionState.ERROR.isActive())

        assertTrue(ConnectionState.CONNECTED.isConnected())
        assertFalse(ConnectionState.CONNECTING.isConnected())

        assertTrue(ConnectionState.DISCONNECTED.canReconnect())
        assertTrue(ConnectionState.ERROR.canReconnect())
        assertFalse(ConnectionState.CONNECTED.canReconnect())
    }

    @Test
    fun `test auth type requirements`() {
        assertTrue(AuthType.requiresKey(AuthType.PUBLIC_KEY))
        assertFalse(AuthType.requiresKey(AuthType.PASSWORD))

        assertTrue(AuthType.requiresPassword(AuthType.PASSWORD))
        assertTrue(AuthType.requiresPassword(AuthType.KEYBOARD_INTERACTIVE))
        assertFalse(AuthType.requiresPassword(AuthType.PUBLIC_KEY))
    }

    @Test
    fun `test auth type from string`() {
        assertEquals(AuthType.PASSWORD, AuthType.fromString("PASSWORD"))
        assertEquals(AuthType.PUBLIC_KEY, AuthType.fromString("PUBLIC_KEY"))
        assertEquals(AuthType.PUBLIC_KEY, AuthType.fromString("KEY"))
        // Default
        assertEquals(AuthType.PASSWORD, AuthType.fromString(null))
        assertEquals(AuthType.PASSWORD, AuthType.fromString("INVALID")) // Default
    }

    @Test
    fun `test connection statistics`() {
        // Test connection stats tracking
        val stats = ConnectionStats(
            serverVersion = "OpenSSH_8.0",
            clientVersion = "JSch-1.55",
            bytesTransferred = 1024,
            isConnected = true
        )

        assertEquals("OpenSSH_8.0", stats.serverVersion)
        assertEquals(1024, stats.bytesTransferred)
        assertTrue(stats.isConnected)
    }
}
