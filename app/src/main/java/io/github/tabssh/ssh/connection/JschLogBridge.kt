package io.github.tabssh.ssh.connection

import io.github.tabssh.utils.logging.Logger

/** JSch's log output, written to the app log. */
internal object JschLogBridge : com.jcraft.jsch.Logger {

    override fun isEnabled(level: Int): Boolean = Logger.isDebugMode()

    override fun log(level: Int, message: String?) {
        when (level) {
            com.jcraft.jsch.Logger.DEBUG -> Logger.d("JSch", message ?: "")
            com.jcraft.jsch.Logger.INFO -> Logger.i("JSch", message ?: "")
            com.jcraft.jsch.Logger.WARN -> Logger.w("JSch", message ?: "")
            com.jcraft.jsch.Logger.ERROR -> Logger.e("JSch", message ?: "")
            com.jcraft.jsch.Logger.FATAL -> Logger.e("JSch", "FATAL: ${message ?: ""}")
        }
    }
}
