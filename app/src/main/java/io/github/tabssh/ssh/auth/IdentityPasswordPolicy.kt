package io.github.tabssh.ssh.auth

/** Resolves an identity password only from the Keystore-backed store. */
internal object IdentityPasswordPolicy {

    fun fromSecureStore(identityPresent: Boolean, secureStorePassword: String?): String? = secureStorePassword.takeIf { identityPresent }

    fun requireStoreSuccess(stored: Boolean) {
        check(stored) { "Identity password was not saved to secure storage" }
    }
}
