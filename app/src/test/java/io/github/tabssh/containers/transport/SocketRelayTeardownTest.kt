package io.github.tabssh.containers.transport

import com.jcraft.jsch.ChannelExec
import io.github.tabssh.storage.database.entities.ContainerHost
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertNull
import org.junit.Test

/**
 * [SocketRelay.relayConnection] when the client socket is closed under it, as
 * [SocketRelay.close] does while a channel is still opening. No thread may end
 * with an uncaught exception, which would take the whole app down.
 */
class SocketRelayTeardownTest {

    @Test
    fun `socket closed while the channel opens leaves no uncaught exception`() {
        val relay = SocketRelay(ContainerHost(id = 1, name = "test"), SshExecRunner { null })
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val uncaught = CountDownLatch(1)
        var failure: Throwable? = null
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            failure = e
            uncaught.countDown()
        }
        try {
            ServerSocket(0, 1, loopback).use { server ->
                Socket(loopback, server.localPort).use { peer ->
                    peer.getOutputStream().write(relay.token)
                    peer.getOutputStream().flush()
                    val accepted = server.accept()
                    relay.relayConnection(accepted) {
                        accepted.close()
                        SocketRelay.OpenedChannel(
                            ChannelExec(),
                            ByteArrayInputStream(ByteArray(0)),
                            ByteArrayOutputStream()
                        )
                    }
                }
            }
            uncaught.await(2, TimeUnit.SECONDS)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        assertNull(failure)
    }

    @Test
    fun `socket closed before the relay starts is dropped quietly`() {
        val relay = SocketRelay(ContainerHost(id = 1, name = "test"), SshExecRunner { null })
        val client = Socket()
        client.close()
        relay.relayConnection(client) { error("a closed client must never open a channel") }
    }
}
