package io.github.tabssh.containers.transport

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Shared SSH exec helper for the Docker transports (modeled on
 * LibvirtApiClient.runCommand, extended with stderr capture and exit status).
 *
 * Both [EngineApiTransport] (compose + remote-file ops) and
 * [CliExecTransport] (everything) run their remote commands through this
 * class, so channel handling, cancellation, and timeouts live in one place.
 *
 * [sessionProvider] returns the live JSch [Session] of the linked
 * ConnectionProfile (SSHConnection.jschSession()) or null when disconnected.
 */
class SshExecRunner(
    private val sessionProvider: () -> Session?
) {

    companion object {
        private const val TAG = "SshExecRunner"
        private const val CHANNEL_CONNECT_TIMEOUT_MS = 15_000
        private const val DEFAULT_EXEC_TIMEOUT_MS = 30_000L
        private const val POLL_INTERVAL_MS = 50L
        private const val EXIT_MARKER = "__tabssh_exit__:"
        private const val WATCHDOG_POLL_MS = 500L
        private const val HARD_CEILING_MS = 2 * 60 * 60 * 1000L

        /**
         * Cap on captured stdout (and, separately, stderr) for one exec.
         * Remote output is untrusted in size — `docker inspect` on a huge
         * container set or a stray `cat` of a large file would otherwise be
         * buffered whole. 8 MiB matches the bound used for Engine API bodies.
         */
        const val MAX_EXEC_OUTPUT_BYTES = 8 * 1024 * 1024

        /** Longest unterminated line buffered by [stream] before it is emitted. */
        const val MAX_STREAM_LINE_CHARS = 64 * 1024

        /** Terminal size offered to commands that need a terminal. */
        private const val TERMINAL_COLUMNS = 80
        private const val TERMINAL_ROWS = 40

        /**
         * POSIX single-quote-escape [value] for safe interpolation into a
         * remote shell command. Same injection barrier as
         * LibvirtApiClient.shQuote — no metacharacter in [value] can break
         * out of the argument.
         */
        fun shQuote(value: String): String =
            "'" + value.replace("'", "'\\''") + "'"

        /**
         * Directories every remote command must be able to resolve binaries from. A non-interactive
         * SSH exec gets the daemon's minimal PATH, which often lacks /usr/local/bin and the user's own
         * bin directories, so `docker`, `composemgr` and the helpers they call are not found.
         */
        private const val REMOTE_PATH_DIRS = "/usr/local/bin:/usr/local/sbin:/usr/bin:/usr/sbin:/bin:/sbin:" +
            "/opt/bin:/opt/local/bin:/snap/bin:\$HOME/.local/bin:\$HOME/bin:\$HOME/go/bin"

        /** [command] preceded by an export that appends [REMOTE_PATH_DIRS] to the remote PATH. */
        fun withRemotePath(command: String): String =
            "PATH=\"\${PATH:+\$PATH:}$REMOTE_PATH_DIRS\"; export PATH; $command"

        /** Terminal output with its CR LF endings and carriage-return redraws turned into plain lines. */
        internal fun plainLines(output: String): String = output.replace("\r\n", "\n").replace('\r', '\n')
    }

    /** The live session, or a [TransportUnavailableException] when gone. */
    fun requireSession(): Session =
        sessionProvider()?.takeIf { it.isConnected }
            ?: throw TransportUnavailableException(ContainerTransportMessages.SSH_SESSION_UNAVAILABLE)

    /**
     * Run [command] on the remote host, capturing stdout, stderr, and the
     * exit status. Honors coroutine cancellation between read polls; the
     * channel is always disconnected on exit.
     */
    suspend fun run(
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS
    ): ExecResult = execute(command, timeoutMs, terminal = false)

    /**
     * [run] with a terminal attached, for helpers such as composemgr that open `/dev/tty` and report an
     * error when there is none. stderr arrives merged into stdout, and color is turned off.
     */
    suspend fun runInTerminal(
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS
    ): ExecResult = execute(command, timeoutMs, terminal = true)

    private suspend fun execute(
        command: String,
        timeoutMs: Long,
        terminal: Boolean
    ): ExecResult = withContext(Dispatchers.IO) {
        val sess = requireSession()
        var ch: ChannelExec? = null
        try {
            val channel = sess.openChannel("exec") as ChannelExec
            ch = channel
            prepare(channel, command, terminal)
            channel.setInputStream(null)
            // Streams must be obtained BEFORE connect() (JSch requirement).
            val stdout = channel.inputStream
            val stderr = channel.errStream
            channel.connect(CHANNEL_CONNECT_TIMEOUT_MS)

            val outBuf = ByteArrayOutputStream()
            val errBuf = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            // timeoutMs is a SILENCE limit: output resets it, so a command that is still printing is
            // never cut off while it works; the hard ceiling only stops a stream that never ends.
            val started = System.currentTimeMillis()
            var deadline = started + timeoutMs
            while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                val moved = drainAvailable(stdout, outBuf, buf) + drainAvailable(stderr, errBuf, buf)
                if (moved == 0) {
                    // delay() honors coroutine cancellation; Thread.sleep() does not.
                    delay(POLL_INTERVAL_MS)
                } else {
                    deadline = minOf(System.currentTimeMillis() + timeoutMs, started + HARD_CEILING_MS)
                }
            }
            if (channel.isClosed) {
                // Drain any bytes that arrived between the last poll and close.
                drainFully(stdout, outBuf, buf)
                drainFully(stderr, errBuf, buf)
            } else {
                // Timeout with the channel still open: never block-read it — on a
                // dead (black-holed) connection the read would hang forever, and on
                // a slow command it would defeat the timeout. Take what's buffered.
                Logger.w(TAG, "run: no output for ${timeoutMs}ms cmdLen=${command.length}")
                drainAvailable(stdout, outBuf, buf)
                drainAvailable(stderr, errBuf, buf)
            }
            val exit = if (channel.isClosed) channel.exitStatus else -1
            Logger.d(TAG, "run: exit=$exit cmdLen=${command.length}")
            ExecResult(
                stdout = outBuf.toString("UTF-8").let { if (terminal) plainLines(it) else it },
                stderr = errBuf.toString("UTF-8"),
                exitStatus = exit
            )
        } finally {
            ch?.disconnect()
        }
    }

    /**
     * Run [command] and emit stdout as complete text lines until the remote
     * process exits or the collector cancels. Used for `docker logs --follow`
     * and CLI pull output. Runs on Dispatchers.IO; cancellation is honored at
     * every poll via delay().
     */
    fun stream(command: String): Flow<String> = stream(command, terminal = false)

    private fun stream(command: String, terminal: Boolean): Flow<String> = flow {
        val sess = requireSession()
        val channel = sess.openChannel("exec") as ChannelExec
        try {
            prepare(channel, command, terminal)
            channel.setInputStream(null)
            val stdout = channel.inputStream
            channel.connect(CHANNEL_CONNECT_TIMEOUT_MS)

            val buf = ByteArray(8192)
            val pending = StringBuilder()
            // Chunk boundaries fall anywhere, including inside a multibyte
            // UTF-8 sequence — a persistent decoder carries the partial
            // sequence into the next chunk instead of emitting U+FFFD.
            val decoder = Utf8ChunkDecoder()
            while (true) {
                val available = stdout.available()
                if (available > 0) {
                    val n = stdout.read(buf, 0, minOf(available, buf.size))
                    if (n > 0) {
                        pending.append(decoder.decode(buf, n))
                        emitCompleteLines(pending) { emit(it) }
                    }
                } else if (channel.isClosed) {
                    break
                } else {
                    delay(POLL_INTERVAL_MS)
                }
            }
            // Final drain plus trailing partial line.
            var n = stdout.read(buf)
            while (n > 0) {
                pending.append(decoder.decode(buf, n))
                emitCompleteLines(pending) { emit(it) }
                n = stdout.read(buf)
            }
            pending.append(decoder.finish())
            emitCompleteLines(pending) { emit(it) }
            if (pending.isNotEmpty()) emit(pending.toString())
        } finally {
            channel.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Run [command] with its stdout and stderr merged, handing each line to [onLine] as it arrives,
     * and return the whole output once the command exits. The exit status travels in a marker line
     * after the command because a streamed channel does not report one. A timeout returns what was
     * received with exit status -1.
     */
    suspend fun runLive(
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
        onLine: (String) -> Unit
    ): ExecResult = executeLive(command, timeoutMs, terminal = false, onLine)

    /** [runLive] with a terminal attached; see [runInTerminal]. */
    suspend fun runLiveInTerminal(
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
        onLine: (String) -> Unit
    ): ExecResult = executeLive(command, timeoutMs, terminal = true, onLine)

    private suspend fun executeLive(
        command: String,
        timeoutMs: Long,
        terminal: Boolean,
        onLine: (String) -> Unit
    ): ExecResult {
        val out = StringBuilder()
        var exit = -1
        var timedOut = false
        kotlinx.coroutines.coroutineScope {
            var lastLine = System.currentTimeMillis()
            val started = lastLine
            val collector = launch {
                stream("{ $command ; } 2>&1; echo \"$EXIT_MARKER\$?\"", terminal).collect { line ->
                    lastLine = System.currentTimeMillis()
                    if (line.startsWith(EXIT_MARKER)) {
                        exit = line.removePrefix(EXIT_MARKER).trim().toIntOrNull() ?: -1
                    } else {
                        out.append(line).append('\n')
                        onLine(line)
                    }
                }
            }
            // timeoutMs is a silence limit: every line resets it.
            while (collector.isActive) {
                delay(WATCHDOG_POLL_MS)
                val now = System.currentTimeMillis()
                if (now - lastLine >= timeoutMs || now - started >= HARD_CEILING_MS) {
                    timedOut = true
                    collector.cancel()
                }
            }
        }
        if (timedOut) Logger.w(TAG, "runLive: no output for ${timeoutMs}ms cmdLen=${command.length}")
        return ExecResult(stdout = out.toString().trimEnd('\n'), stderr = "", exitStatus = exit)
    }

    /** Set the command, and the terminal when asked for, before the channel connects. */
    private fun prepare(channel: ChannelExec, command: String, terminal: Boolean) {
        if (terminal) {
            channel.setPty(true)
            channel.setPtyType("dumb")
            channel.setPtySize(TERMINAL_COLUMNS, TERMINAL_ROWS, 0, 0)
            channel.setCommand(withRemotePath("NO_COLOR=1; export NO_COLOR; $command"))
        } else {
            channel.setCommand(withRemotePath(command))
        }
    }

    /**
     * Append [count] bytes of [buf] to [sink], but never past
     * [MAX_EXEC_OUTPUT_BYTES].
     *
     * Bytes over the cap are read and dropped rather than left unread: the
     * remote process must keep draining so the channel closes and the command
     * finishes, but a `docker logs` or `cat` against a multi-gigabyte file
     * must not be buffered whole into the app's heap.
     */
    private fun appendCapped(sink: ByteArrayOutputStream, buf: ByteArray, count: Int) {
        val room = MAX_EXEC_OUTPUT_BYTES - sink.size()
        if (room <= 0) return
        sink.write(buf, 0, minOf(count, room))
    }

    /** Move every currently-available byte from [input] into [sink]. */
    private fun drainAvailable(
        input: InputStream,
        sink: ByteArrayOutputStream,
        buf: ByteArray
    ): Int {
        var moved = 0
        var available = input.available()
        while (available > 0) {
            val n = input.read(buf, 0, minOf(available, buf.size))
            if (n <= 0) break
            appendCapped(sink, buf, n)
            moved += n
            available = input.available()
        }
        return moved
    }

    /** Blocking drain of [input] to EOF (safe once the channel is closed). */
    private fun drainFully(
        input: InputStream,
        sink: ByteArrayOutputStream,
        buf: ByteArray
    ) {
        var n = input.read(buf)
        while (n > 0) {
            appendCapped(sink, buf, n)
            n = input.read(buf)
        }
    }

    /**
     * Incremental UTF-8 decoder for a byte stream read in arbitrary chunks.
     * Bytes forming an incomplete trailing sequence are carried into the next
     * [decode] call; genuinely malformed bytes become U+FFFD.
     */
    private class Utf8ChunkDecoder {
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
        private var carry = ByteArray(0)

        /** Decode [count] bytes of [buf] plus any carried-over partial sequence. */
        fun decode(buf: ByteArray, count: Int): String {
            val input = java.nio.ByteBuffer.allocate(carry.size + count)
            input.put(carry)
            input.put(buf, 0, count)
            input.flip()
            val chars = java.nio.CharBuffer.allocate(input.remaining())
            decoder.decode(input, chars, false)
            carry = ByteArray(input.remaining()).also { input.get(it) }
            chars.flip()
            return chars.toString()
        }

        /** Flush a dangling partial sequence at end of stream as replacement output. */
        fun finish(): String {
            if (carry.isEmpty()) return ""
            val input = java.nio.ByteBuffer.wrap(carry)
            val chars = java.nio.CharBuffer.allocate(carry.size)
            decoder.decode(input, chars, true)
            decoder.flush(chars)
            carry = ByteArray(0)
            chars.flip()
            return chars.toString()
        }
    }

    /** Emit every complete \n-terminated line in [pending], keeping the rest. */
    private suspend fun emitCompleteLines(
        pending: StringBuilder,
        emit: suspend (String) -> Unit
    ) {
        var idx = pending.indexOf("\n")
        while (idx >= 0) {
            val line = pending.substring(0, idx).removeSuffix("\r")
            pending.delete(0, idx + 1)
            emit(line)
            idx = pending.indexOf("\n")
        }
        // A remote process that never emits a newline would otherwise grow
        // this buffer without limit; flush it in fixed slices instead.
        while (pending.length >= MAX_STREAM_LINE_CHARS) {
            val slice = pending.substring(0, MAX_STREAM_LINE_CHARS)
            pending.delete(0, MAX_STREAM_LINE_CHARS)
            emit(slice)
        }
    }
}
