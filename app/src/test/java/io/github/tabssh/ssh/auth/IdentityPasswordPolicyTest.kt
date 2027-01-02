package io.github.tabssh.ssh.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class IdentityPasswordPolicyTest {

    @Test
    fun `linked identity with no secure-store password has no password`() {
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
