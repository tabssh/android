package io.github.tabssh.ssh.auth

import com.jcraft.jsch.Session

/** Set a JSch password through its byte-array API and clear the temporary bytes. */
internal fun Session.setPasswordUtf8(password: String) {
    val passwordBytes = password.toByteArray(Charsets.UTF_8)
    try {
        setPassword(passwordBytes)
    } finally {
        passwordBytes.fill(0)
    }
}
