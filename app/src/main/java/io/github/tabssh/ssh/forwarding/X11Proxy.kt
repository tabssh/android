package io.github.tabssh.ssh.forwarding

import android.net.LocalSocket
import android.net.LocalSocketAddress
import io.github.tabssh.utils.logging.Logger
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local TCP proxy that bridges JSch's X11 channel forwarding to an X display
 * server running on the Android device.
 *
 * ## How it fits into the X11 forwarding pipeline
 *
 * When `session.setX11Host(host) / setX11Port(port)` is configured and a
 * channel has `setXForwarding(true)`, JSch opens a TCP connection to
 * `host:port` every time the remote SSH daemon sends an `x11` channel-open
 * request (i.e. every time the remote side opens a new X client window).
 *
 * [X11Proxy] binds a [ServerSocket] on `localhost:0` (OS-assigned ephemeral
 * port). [port] is read after [start] and passed to JSch via
 * `session.setX11Port(proxy.port)`. Each accepted connection is relayed to
 * whichever X server is reachable:
 *
 * 1. **Termux:X11** — connects to the Unix-domain socket at
 *    `/data/data/com.termux.x11/files/tmp/.X11-unix/X0` (display :0).
 * 2. **XServer XSDL** — falls back to `127.0.0.1:6000` (TCP display :0).
 * 3. **Neither** — the accepted socket is closed immediately and [onNoServer]
 *    is invoked **at most once per proxy instance** so the caller can show a
 *    one-time user message without flooding the UI.
 *
 * ## Thread model
 *
 * All work runs on daemon threads in an unbounded-but-short-lived cached
 * thread pool:
 *  - One "accept" thread spun up in [start].
 *  - Two relay threads per accepted connection (in→out, out→in).
 *
 * All threads are interrupted / torn down when [stop] is called or the
 * [ServerSocket] is closed.
 *
 * ## Lifecycle
 *
 * Call [start] once before configuring JSch. Call [stop] in
 * [SSHConnection.disconnect] to release the server socket and all relay
 * threads. A stopped proxy cannot be restarted — create a new instance.
 */
class X11Proxy(
    private val onNoServer: () -> Unit
) {
    companion object {
        private const val TAG = "X11Proxy"

        // Termux:X11 installs to this fixed socket path; not our app's files dir.
        // Lint SdCardPath false positive: we must connect to Termux:X11's specific socket.
        private const val TERMUX_X11_SOCKET = "/data/data/com.termux.x11/files/tmp/.X11-unix/X0"
        private const val XSDL_HOST = "127.0.0.1"
        private const val XSDL_PORT = 6000
        private const val XSERVER_CONNECT_TIMEOUT_MS = 500
        private const val RELAY_BUFFER_SIZE = 8192

        // After XSDL refuses a connection, suppress further TCP probes for this
        // long. A remote app that opens many X clients in quick succession would
        // otherwise burn N × 500 ms of ECONNREFUSED serially. Termux:X11 (Unix
        // socket) is still checked every time because that's a cheap file stat.
        private const val XSDL_UNREACHABLE_BACKOFF_MS = 30_000L
    }

    /** The localhost port JSch should connect to. 0 until [start] is called. */
    @Volatile
    var port: Int = 0
        private set

    // Written by start()/stop() on the caller's thread, read by the accept
    // thread — must be volatile for the close-to-exit handshake to be visible.
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    private val noServerNotified = AtomicBoolean(false)

    // Monotonic timestamp (milliseconds) before which XSDL is
    // considered unreachable and TCP probes are skipped. 0 = probe is allowed.
    @Volatile
    private var xsdlUnreachableUntil: Long = 0L

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r).apply {
            isDaemon = true
            name = "x11-proxy"
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * Bind the server socket and begin accepting connections.
     * Must be called before reading [port].
     * Throws [java.io.IOException] if the socket cannot be bound.
     */
    @Synchronized
    fun start() {
        if (running) return
        check(!executor.isShutdown) { "A stopped X11 proxy cannot be restarted" }
        val ss = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        serverSocket = ss
        port = ss.localPort
        running = true
        Logger.i(TAG, "X11 proxy listening on localhost:$port")
        executor.submit(::acceptLoop)
    }

    /**
     * Stop accepting connections, close the server socket, and shut down all
     * relay threads. Idempotent — safe to call multiple times.
     */
    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (e: Exception) {
            Logger.w(TAG, "Error closing X11 proxy server socket: ${e.message}")
        } finally {
            serverSocket = null
            port = 0
        }
        executor.shutdownNow()
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        Logger.i(TAG, "X11 proxy stopped")
    }

    // ── Accept loop ───────────────────────────────────────────────────────────

    private fun acceptLoop() {
        val ss = serverSocket ?: return
        while (running) {
            try {
                val client = ss.accept()
                try {
                    executor.submit { handleClient(client) }
                } catch (e: Exception) {
                    client.close()
                    throw e
                }
            } catch (e: Exception) {
                if (running) {
                    Logger.w(TAG, "X11 proxy accept error: ${e.message}")
                }
                // If running == false the socket was closed intentionally; exit loop
                break
            }
        }
    }

    // ── Per-connection relay ──────────────────────────────────────────────────

    private fun handleClient(client: Socket) {
        val xServer = connectToXServer()
        if (xServer == null) {
            Logger.w(TAG, "No X server reachable — dropping X11 channel")
            try {
                client.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            if (noServerNotified.compareAndSet(false, true)) {
                onNoServer()
            }
            return
        }

        Logger.d(TAG, "Relaying X11 channel: ${client.remoteSocketAddress} → X server")
        try {
            // Both directions must finish before the sockets are closed.
            // relay() is asynchronous, so awaiting the returned futures is what
            // keeps the connection open — closing here without the await tore
            // every X11 channel down the instant it was set up.
            val closeBoth = {
                try {
                    client.close()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                try {
                    xServer.close()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
            }
            val clientToServer = relay(client.inputStream, xServer.outputStream, closeBoth)
            val serverToClient = relay(xServer.inputStream, client.outputStream, closeBoth)
            // Either direction reaching EOF ends the channel; close then unblocks
            // the other pump's read and its future completes on the way out.
            clientToServer.get()
            serverToClient.cancel(true)
        } catch (e: Exception) {
            Logger.d(TAG, "X11 relay ended: ${e.message}")
        } finally {
            try {
                client.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            try {
                xServer.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
        }
    }

    // ── X server detection ────────────────────────────────────────────────────

    /**
     * Try Termux:X11 first (Unix socket), then XServer XSDL (TCP :6000).
     * Returns a [Closeable] that exposes [InputStream] and [OutputStream],
     * or null if neither is reachable.
     */
    private fun connectToXServer(): XServerConnection? {
        // 1. Termux:X11 (Unix domain socket).
        // Hoist the allocation above the try so that an exception from connect()
        // can still close the descriptor — otherwise the LocalSocket fd leaks.
        if (File(TERMUX_X11_SOCKET).exists()) {
            val localSocket = LocalSocket()
            try {
                localSocket.connect(
                    LocalSocketAddress(TERMUX_X11_SOCKET, LocalSocketAddress.Namespace.FILESYSTEM)
                )
                Logger.i(TAG, "Connected to Termux:X11 Unix socket")
                return LocalSocketConnection(localSocket)
            } catch (e: Exception) {
                try {
                    localSocket.close()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                Logger.w(TAG, "Termux:X11 socket exists but connect failed: ${e.message}")
            }
        }

        // 2. XServer XSDL (TCP) — same hoist-and-close pattern as above to
        // avoid leaking the TCP Socket fd on a failed connect().
        // Short-circuit if a recent probe already failed: sequential channel
        // opens would otherwise pay 500 ms per attempt.
        val now = (System.nanoTime() / 1_000_000L)
        if (now < xsdlUnreachableUntil) {
            return null
        }
        val tcp = Socket()
        try {
            tcp.connect(java.net.InetSocketAddress(XSDL_HOST, XSDL_PORT), XSERVER_CONNECT_TIMEOUT_MS)
            Logger.i(TAG, "Connected to XServer XSDL on $XSDL_HOST:$XSDL_PORT")
            // Clear the backoff on success so a later disconnect still probes.
            xsdlUnreachableUntil = 0L
            return TcpSocketConnection(tcp)
        } catch (e: Exception) {
            try {
                tcp.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("X11Proxy", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            xsdlUnreachableUntil = (System.nanoTime() / 1_000_000L) + XSDL_UNREACHABLE_BACKOFF_MS
            Logger.d(TAG, "XServer XSDL not reachable: ${e.message} — suppressing probes for ${XSDL_UNREACHABLE_BACKOFF_MS}ms")
        }

        return null
    }

    // ── Stream relay ──────────────────────────────────────────────────────────

    /**
     * Spawn a daemon thread that copies [input] → [output] until EOF or error.
     * The returned future completes when that pump stops.
     */
    private fun relay(input: InputStream, output: OutputStream, onClosed: () -> Unit): Future<*> = executor.submit {
        try {
            val buf = ByteArray(RELAY_BUFFER_SIZE)
            var n = input.read(buf)
            while (n >= 0) {
                output.write(buf, 0, n)
                output.flush()
                n = input.read(buf)
            }
        } catch (_: Exception) {
            // EOF or stream closed — normal relay termination
        } finally {
            // Interrupting a worker does not unblock Socket.read(); closing does.
            onClosed()
        }
    }

    // ── Internal connection wrappers ──────────────────────────────────────────

    private interface XServerConnection : java.io.Closeable {
        val inputStream: InputStream
        val outputStream: OutputStream
    }

    private class TcpSocketConnection(private val socket: Socket) : XServerConnection {
        override val inputStream: InputStream get() = socket.inputStream
        override val outputStream: OutputStream get() = socket.outputStream
        override fun close() = socket.close()
    }

    private class LocalSocketConnection(private val socket: LocalSocket) : XServerConnection {
        override val inputStream: InputStream get() = socket.inputStream
        override val outputStream: OutputStream get() = socket.outputStream
        override fun close() = socket.close()
    }
}

/**
 * Thrown via [SSHConnection]'s error listener when X11 forwarding is enabled
 * but no X display server is found on the device. The message is user-facing.
 */
class X11NoServerException :
    Exception(
        "No X server found on this device. Install Termux:X11 or XServer XSDL, " +
            "start it before connecting, and re-connect with X11 forwarding enabled."
    )
