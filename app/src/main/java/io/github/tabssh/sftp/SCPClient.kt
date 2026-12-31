package io.github.tabssh.sftp

import com.jcraft.jsch.ChannelExec
import io.github.tabssh.R
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Wave 1.9 — SCP (rcp-style) device → server upload.
 *
 * SCP is a tiny wire protocol layered on `ssh remote 'scp -t /target'`. We
 * speak it directly via JSch's ChannelExec so we don't need an scp binary
 * on the device. Note: OpenSSH 9.x deprecated server-side scp by default,
 * so this only works on servers where `scp` is still present (it usually
 * still is — distros ship it).
 *
 * SFTP is the recommended path; SCP is exposed for compatibility with
 * minimal embedded systems / network gear that don't ship an SFTP
 * subsystem.
 *
 * This implementation supports UPLOAD only (device → server). Download via
 * SCP is intentionally omitted — SFTP is strictly better for that direction.
 */
class SCPClient(
    private val sshConnection: SSHConnection,
    private val uiTextResolver: UiTextResolver
) {

    companion object {
        private const val TAG = "SCPClient"

        // Per-chunk buffer when streaming.
        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_DIRECTORY_DEPTH = 128

        /**
         * Parent directory of a remote POSIX path, for use as the `scp -t`
         * target when uploading a directory.
         *
         * Trailing slashes are ignored so `/home/user/photos/` and
         * `/home/user/photos` agree. A path with no parent resolves to `/`
         * for absolute paths and `.` for relative ones, which are the
         * destinations a real scp client would use.
         */
        internal fun scpParentPath(remotePath: String): String {
            val trimmed = remotePath.trimEnd('/')
            if (trimmed.isEmpty()) return "/"
            val idx = trimmed.lastIndexOf('/')
            return when {
                idx < 0 -> "."
                idx == 0 -> "/"
                else -> trimmed.substring(0, idx)
            }
        }

        /**
         * Final path segment of a remote POSIX path — the name the directory
         * should be created under on the server. Trailing slashes ignored.
         */
        internal fun scpBaseName(remotePath: String): String {
            val trimmed = remotePath.trimEnd('/')
            if (trimmed.isEmpty()) return "/"
            val idx = trimmed.lastIndexOf('/')
            return if (idx < 0) trimmed else trimmed.substring(idx + 1)
        }
    }

    /**
     * Upload a single local file to a remote path. The remote path is the
     * full destination (including filename). Returns true on success.
     *
     * Progress is reported via the listener with the same TransferTask
     * conventions as SFTPManager.
     */
    suspend fun uploadFile(
        localFile: File,
        remotePath: String,
        listener: TransferListener? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!localFile.exists() || !localFile.isFile) {
            Logger.e(TAG, "Local file missing or not a regular file: $localFile")
            return@withContext false
        }

        // Reuse SSHConnection's underlying JSch session — it's the same object
        // SFTPManager opens its channel on.
        val session = sshConnection.jschSession()
        if (session == null || !session.isConnected) {
            Logger.e(TAG, "Underlying SSH session not connected")
            return@withContext false
        }

        val task = TransferTask(
            id = "scp-${System.currentTimeMillis()}",
            type = TransferType.UPLOAD,
            localPath = localFile.absolutePath,
            remotePath = remotePath,
            totalBytes = localFile.length(),
            listener = listener
        )
        task.updateState(TransferState.ACTIVE)

        var channel: ChannelExec? = null
        var out: OutputStream? = null
        var inStream: InputStream? = null
        try {
            // SCP server-side process invoked with -t (target).
            val cmd = "scp -t " + shellEscape(remotePath)
            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand(cmd)

            // Pipes for the SCP handshake.
            out = channel.outputStream
            inStream = channel.inputStream
            channel.connect()

            if (!checkAck(inStream)) {
                Logger.e(TAG, "SCP server didn't ack initial handshake")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_handshake)))
                return@withContext false
            }

            // Send file header: C<mode> <length> <filename>\n
            // The filename is the last field and runs to the newline, so any
            // newline or control byte in it would inject a second SCP protocol
            // message (e.g. a forged D-directory or C-file record). Reject such
            // names outright rather than silently truncating.
            val mode = "0644"
            val name = File(remotePath).name
            if (!isSafeScpName(name)) {
                Logger.e(TAG, "SCP refused unsafe remote filename")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_filename)))
                return@withContext false
            }
            val header = "C$mode ${localFile.length()} $name\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            out.flush()
            if (!checkAck(inStream)) {
                Logger.e(TAG, "SCP server rejected header")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_transfer)))
                return@withContext false
            }

            // Stream file contents.
            localFile.inputStream().use { fin ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    if (task.isCancelled()) break
                    val read = fin.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    task.addBytesTransferred(read.toLong())
                    task.notifyProgress()
                }
                out.flush()
            }

            // A cancelled transfer never sends the terminator: closing the
            // channel mid-payload lets the server discard the partial file.
            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i(TAG, "SCP upload cancelled: ${localFile.name}")
                return@withContext false
            }

            // SCP transfer terminator (single null byte).
            out.write(byteArrayOf(0))
            out.flush()
            if (!checkAck(inStream)) {
                Logger.e(TAG, "SCP server rejected transfer terminator")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_transfer)))
                return@withContext false
            }

            task.complete(TransferResult.Success)
            Logger.i(TAG, "SCP upload complete: ${localFile.name} → $remotePath")
            true
        } catch (e: CancellationException) {
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "SCP upload failed", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.scp_error_generic)))
            false
        } finally {
            try {
                out?.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            try {
                inStream?.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            try {
                channel?.disconnect()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
        }
    }

    /**
     * Recursively upload a local directory to the remote server, mirroring
     * [SFTPManager.uploadDirectory]. SCP's directory mode is `scp -t -r`:
     * the server expects a `D<mode> 0 <name>\n` record before descending
     * into a directory and an `E\n` record after finishing it, interleaved
     * with the same `C<mode> <len> <name>\n` file records [uploadFile]
     * already sends.
     *
     * A single [TransferTask] spans the whole subtree so the transfer list
     * shows one row per folder upload rather than one per file inside it.
     */
    suspend fun uploadDirectory(
        localDir: File,
        remoteDir: String,
        listener: TransferListener? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!localDir.isDirectory) {
            Logger.e(TAG, "Local directory missing or not a directory: $localDir")
            return@withContext false
        }

        val session = sshConnection.jschSession()
        if (session == null || !session.isConnected) {
            Logger.e(TAG, "Underlying SSH session not connected")
            return@withContext false
        }

        val totalBytes = localDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val task = TransferTask(
            id = "scp-dir-${System.currentTimeMillis()}",
            type = TransferType.UPLOAD,
            localPath = localDir.absolutePath,
            remotePath = remoteDir,
            totalBytes = totalBytes,
            listener = listener
        )
        task.updateState(TransferState.ACTIVE)

        var channel: ChannelExec? = null
        var out: OutputStream? = null
        var inStream: InputStream? = null
        try {
            // -r enables directory mode on the server-side scp process.
            //
            // The sink must target the PARENT and receive a D/E record for the
            // uploaded directory itself, exactly as a real scp client does.
            // Targeting remoteDir and streaming only its children made every
            // top-level C record write to remoteDir itself whenever that path
            // did not already exist: uploading photos/{a.jpg,b.jpg} produced a
            // single FILE named photos holding b.jpg's bytes.
            val remoteParent = scpParentPath(remoteDir)
            val remoteName = scpBaseName(remoteDir)
            if (!isSafeScpName(remoteName)) {
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_filename)))
                return@withContext false
            }
            val cmd = "scp -t -r " + shellEscape(remoteParent)
            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand(cmd)

            out = channel.outputStream
            inStream = channel.inputStream
            channel.connect()

            if (!checkAck(inStream)) {
                Logger.e(TAG, "SCP server didn't ack initial handshake")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_handshake)))
                return@withContext false
            }

            // Push the uploaded directory itself, then its contents, then pop.
            out.write("D0755 0 $remoteName\n".toByteArray(Charsets.UTF_8))
            out.flush()
            if (!checkAck(inStream)) {
                Logger.e(TAG, "SCP server rejected top-level directory header for $remoteName")
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.scp_error_rejected, remoteName)))
                return@withContext false
            }

            val localRoot = localDir.canonicalFile
            val uploaded = uploadDirectoryContents(
                localDir,
                out,
                inStream,
                task,
                localRoot,
                mutableSetOf(localRoot.path),
                depth = 0
            )

            if (!uploaded || task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i(TAG, "SCP directory upload cancelled: ${localDir.name}")
                return@withContext false
            }

            if (!task.isCancelled()) {
                out.write("E\n".toByteArray(Charsets.UTF_8))
                out.flush()
                if (!checkAck(inStream)) {
                    throw java.io.IOException(uiTextResolver.uiText(R.string.scp_error_rejected, remoteName))
                }
            }

            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i(TAG, "SCP directory upload cancelled: ${localDir.name}")
                return@withContext false
            }

            task.complete(TransferResult.Success)
            Logger.i(TAG, "SCP directory upload complete: ${localDir.name} → $remoteDir")
            true
        } catch (e: CancellationException) {
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "SCP directory upload failed", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.scp_error_generic)))
            false
        } finally {
            try {
                out?.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            try {
                inStream?.close()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            try {
                channel?.disconnect()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("SCPClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
        }
    }

    /**
     * Streams [localDir]'s contents as SCP directory-mode records: a
     * `D<mode> 0 <name>` push before descending into a child directory,
     * matching `C<mode> <len> <name>` + data for each file, and an `E`
     * pop once a directory's entries are exhausted. Each record and each
     * file's payload is ack-checked exactly like the single-file path in
     * [uploadFile].
     */
    private fun uploadDirectoryContents(
        localDir: File,
        out: OutputStream,
        inStream: InputStream,
        task: TransferTask,
        localRoot: File,
        visitedDirectories: MutableSet<String>,
        depth: Int
    ): Boolean {
        if (depth >= MAX_DIRECTORY_DEPTH) {
            throw IOException(uiTextResolver.uiText(R.string.transfer_error_depth))
        }
        val children = localDir.listFiles()?.sortedBy { it.name } ?: emptyList()
        for (child in children) {
            if (task.isCancelled()) return false

            if (!isSafeScpName(child.name)) {
                Logger.w(TAG, "SCP skipped unsafe local filename: ${child.name}")
                continue
            }
            val canonicalChild = child.canonicalFile
            if (!isStrictDescendant(localRoot, canonicalChild)) {
                throw IOException(uiTextResolver.uiText(R.string.transfer_error_escape))
            }

            if (child.isDirectory) {
                // Canonical paths stop symlink cycles and duplicate traversal.
                if (!visitedDirectories.add(canonicalChild.path)) continue
                val header = "D0755 0 ${child.name}\n"
                out.write(header.toByteArray(Charsets.UTF_8))
                out.flush()
                if (!checkAck(inStream)) {
                    throw java.io.IOException(uiTextResolver.uiText(R.string.scp_error_rejected, child.name))
                }

                if (!uploadDirectoryContents(
                        child,
                        out,
                        inStream,
                        task,
                        localRoot,
                        visitedDirectories,
                        depth + 1
                    )
                ) {
                    return false
                }

                out.write("E\n".toByteArray(Charsets.UTF_8))
                out.flush()
                if (!checkAck(inStream)) {
                    throw java.io.IOException(uiTextResolver.uiText(R.string.scp_error_rejected, child.name))
                }
                continue
            }

            val header = "C0644 ${child.length()} ${child.name}\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            out.flush()
            if (!checkAck(inStream)) {
                throw java.io.IOException(uiTextResolver.uiText(R.string.scp_error_rejected, child.name))
            }

            child.inputStream().use { fin ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    if (task.isCancelled()) return false
                    val read = fin.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    task.addBytesTransferred(read.toLong())
                    task.notifyProgress()
                }
                out.flush()
            }

            out.write(byteArrayOf(0))
            out.flush()
            if (!checkAck(inStream)) {
                throw java.io.IOException(uiTextResolver.uiText(R.string.scp_error_rejected, child.name))
            }
        }
        return true
    }

    private fun isSafeScpName(name: String): Boolean = name.isNotEmpty() &&
        name != "." &&
        name != ".." &&
        !name.contains('/') &&
        !name.contains('\\') &&
        name.none { it.code < 0x20 }

    /** True only for a strict descendant, including when root is `/`. */
    private fun isStrictDescendant(root: File, candidate: File): Boolean {
        val rootPath = root.path
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        return candidate.path.startsWith(prefix)
    }

    /**
     * SCP "ack" byte protocol: server writes 0=ok, 1=warn (followed by
     * message+\n), 2=error (followed by message+\n). Returns true on 0.
     */
    private fun checkAck(input: InputStream): Boolean {
        val b = input.read()
        if (b == 0) return true
        if (b == -1) return false
        if (b == 1 || b == 2) {
            val sb = StringBuilder()
            var c: Int
            do {
                c = input.read()
                if (c < 0 || c.toChar() == '\n') break
                sb.append(c.toChar())
            } while (true)
            Logger.w(TAG, "SCP server ${if (b == 1) "warning" else "error"}: $sb")
            // warning is recoverable; error is fatal
            return b == 1
        }
        return false
    }

    /**
     * Conservative shell-escape of a remote path for use in the scp -t
     * command. Wraps in single quotes and escapes embedded single quotes.
     */
    private fun shellEscape(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
