package io.github.tabssh.ssh.connection

/**
 * Notices a connection that died while authenticating. JSch logs the I/O error and then reports "Auth fail", the same
 * as a rejected password or key, so the log call is the only place the two can be told apart. One per connect attempt,
 * installed with `Session.setLogger`; everything is passed on to [delegate].
 */
internal class AuthDropDetector(private val delegate: com.jcraft.jsch.Logger = JschLogBridge) : com.jcraft.jsch.Logger {

    @Volatile
    var dropped = false
        private set

    // Warnings are always taken, so detection does not depend on debug logging being on
    override fun isEnabled(level: Int): Boolean = level >= com.jcraft.jsch.Logger.WARN || delegate.isEnabled(level)

    override fun log(level: Int, message: String?) {
        if (delegate.isEnabled(level)) delegate.log(level, message)
    }

    override fun log(level: Int, message: String?, cause: Throwable?) {
        if (cause is java.io.IOException && message?.startsWith(AUTH_EXCEPTION_PREFIX) == true) dropped = true
        if (delegate.isEnabled(level)) delegate.log(level, message, cause)
    }

    private companion object {
        const val AUTH_EXCEPTION_PREFIX = "an exception during authentication"
    }
}

/** The server or network closed the connection before authentication finished; nothing was rejected. */
internal class AuthDroppedException(cause: Throwable) : java.io.IOException("The connection was closed before sign-in finished") {
    init {
        addSuppressed(cause)
    }
}

/** Auth-fail markers JSch emits; matching "password" or "publickey" alone caught unrelated key exchange failures. */
internal fun isAuthRejection(message: String?): Boolean = message != null &&
    listOf("Auth fail", "Auth cancel", "Permission denied", "Too many authentication failures")
        .any { message.contains(it, ignoreCase = true) }
