package io.github.tabssh.ssh.connection

/**
 * Represents the state of an SSH connection
 */
enum class ConnectionState(val displayName: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting..."),
    AUTHENTICATING("Authenticating..."),
    CONNECTED("Connected"),
    ERROR("Error");

    fun isActive(): Boolean = this == CONNECTING || this == AUTHENTICATING || this == CONNECTED

    fun isConnected(): Boolean = this == CONNECTED

    fun canReconnect(): Boolean = this == DISCONNECTED || this == ERROR
}
