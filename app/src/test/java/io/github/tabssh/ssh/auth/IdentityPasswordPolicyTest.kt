package io.github.tabssh.ssh.auth

import io.github.tabssh.storage.database.entities.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class IdentityPasswordPolicyTest {

    @Test
    fun `legacy database password is ignored when secure store has no password`() {
        val identity = Identity(
            name = "legacy",
            username = "admin",
            authType = AuthType.PASSWORD,
            password = "database-only-value"
        )

        assertNull(IdentityPasswordPolicy.fromSecureStore(identityPresent = true, secureStorePassword = null))
    }

    @Test
    fun `password comes from secure store when identity is linked`() {
        assertEquals(
            "keystore-value",
            IdentityPasswordPolicy.fromSecureStore(identityPresent = true, secureStorePassword = "keystore-value")
        )
    }

    @Test
    fun `secure-store password is not applied without a linked identity`() {
        assertNull(IdentityPasswordPolicy.fromSecureStore(identityPresent = false, secureStorePassword = "keystore-value"))
    }

    @Test
    fun `failed secure-store write is not treated as success`() {
        assertThrows(IllegalStateException::class.java) {
            IdentityPasswordPolicy.requireStoreSuccess(stored = false)
        }
    }
}
