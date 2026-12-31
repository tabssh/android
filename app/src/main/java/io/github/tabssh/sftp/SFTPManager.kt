package io.github.tabssh.sftp
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import io.github.tabssh.R
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.Vector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Manages SFTP operations for file transfer and browsing
 * Provides high-level interface for file operations with progress tracking
 */
class SFTPManager(
    private val sshConnection: SSHConnection,
    private val uiTextResolver: UiTextResolver
) {

    private var sftpChannel: ChannelSftp? = null
    private val transferScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Channel teardown must outlive transferScope: cleanup() calls disconnect()
    // and then cancels transferScope, so a teardown launched into transferScope
    // was cancelled before it ran and leaked the channel until the SSH session
    // itself died — exhausting the server's MaxSessions after enough tab closes.
    // Its own scope is never cancelled; every job it runs is a short, bounded
    // close.
    private val teardownScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Serializes access to the shared [sftpChannel] used by metadata operations
    // (list/stat/mkdir/rm/rename/chmod/cd/pwd/exists). JSch's ChannelSftp is not
    // thread-safe, so two concurrent metadata calls on the same channel corrupt
    // each other. Long-running transfers do NOT use this channel — each opens its
    // own dedicated channel via SSHConnection.openDedicatedSftpChannel().
    private val channelMutex = Mutex()

    // Active transfers. ConcurrentHashMap because entries are added on the caller
    // thread and removed from transfer coroutines running on Dispatchers.IO.
    private val activeTransfers = ConcurrentHashMap<String, TransferTask>()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    // Transfer settings. Fixed for now — there is no UI or preference that
    // varies them, so they are not mutable state.
    // 32KB
    private val bufferSize = 32768
    private val preservePermissions = true
    private val preserveTimestamps = true
    private val resumeSupport = true

    // Caps how many transfers run at once. Each transfer opens its own
    // dedicated SFTP channel (see channelMutex above), so queueing a folder of
    // files previously launched one channel per file with nothing holding them
    // back — enough of them and the server's MaxSessions is exhausted and the
    // remaining transfers fail. Permits are taken inside the coroutine, so
    // callers still return immediately with a queued TransferTask.
    private val transferSlots = Semaphore(MAX_CONCURRENT_TRANSFERS)

    // Registered from the main thread but notified from transfer coroutines on
    // Dispatchers.IO — a plain MutableList throws ConcurrentModificationException
    // when a transfer finishes while an activity is (un)registering.
    private val listeners = CopyOnWriteArrayList<SFTPListener>()

    companion object {
        /** How often a paused transfer re-checks for resume or cancellation. */
        private const val PAUSE_POLL_INTERVAL_MS = 200L

        /** Transfers allowed to hold a dedicated SFTP channel simultaneously. */
        private const val MAX_CONCURRENT_TRANSFERS = 3

        /** Prevent a hostile server directory tree from exhausting the call stack. */
        private const val MAX_DIRECTORY_DEPTH = 128

        /**
         * Decide how many bytes of [sourceSize] already exist at the destination
         * and may therefore be skipped.
         *
         * Returns 0 — a full overwrite — unless resume is enabled globally AND
         * opted into by this specific transfer. Inferring resume from
         * "destination is smaller than source" alone corrupted every overwrite
         * that grew a file: the new content's tail was appended after the old
         * content's prefix and reported as success.
         *
         * A non-zero offset is only ever returned when the destination is a
         * strict prefix-length of the source; an equal or larger destination
         * means there is nothing to resume and the transfer starts over.
         */
        internal fun resumeOffset(
            resumeSupport: Boolean,
            allowResume: Boolean,
            destinationExists: Boolean,
            destinationSize: Long,
            sourceSize: Long
        ): Long {
            if (!resumeSupport || !allowResume || !destinationExists) return 0L
            if (destinationSize <= 0L) return 0L
            if (destinationSize >= sourceSize) return 0L
            return destinationSize
        }
    }

    /** True only for a strict descendant, including when root is `/`. */
    private fun isStrictDescendant(root: File, candidate: File): Boolean {
        val rootPath = root.path
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        return candidate.path.startsWith(prefix)
    }

    init {
        Logger.d("SFTPManager", "Created SFTP manager for connection ${sshConnection.id}")
    }

    /**
     * Connect SFTP channel
     */
    suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        if (_isConnected.value) {
            Logger.d("SFTPManager", "SFTP already connected")
            return@withContext true
        }

        return@withContext try {
            val channel = sshConnection.openSftpChannel()
            if (channel != null) {
                sftpChannel = channel
                _isConnected.value = true

                Logger.i("SFTPManager", "SFTP connected")
                notifyListeners { onSFTPConnected() }
                true
            } else {
                Logger.e("SFTPManager", "Failed to open SFTP channel")
                false
            }
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Failed to connect SFTP", e)
            false
        }
    }

    /**
     * Advance [stream] by exactly [count] bytes, or throw.
     *
     * `InputStream.skip` is best-effort — on JSch's network-backed `get()` stream
     * it routinely returns short. A short skip on a resumed transfer appends from
     * the wrong offset, producing a byte-gap the caller then reports as Success.
     */
    private fun skipFully(stream: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            // skip() returned 0: fall back to reading, and treat EOF as fatal
            // rather than silently resuming from the wrong position.
            if (stream.read() < 0) {
                throw IOException(uiTextResolver.uiText(R.string.sftp_error_resume, remaining, count))
            }
            remaining--
        }
    }

    /**
     * Disconnect SFTP channel
     */
    fun disconnect() {
        Logger.d("SFTPManager", "Disconnecting SFTP")

        // Cancel all active transfers
        activeTransfers.values.forEach { it.cancel() }
        activeTransfers.clear()

        // Clear the field first so any withChannel() that has not yet taken the
        // mutex falls straight through to its default, then tear the channel down
        // behind channelMutex. disconnect() is not suspend, so it previously
        // destroyed the channel unguarded — potentially in the middle of an
        // in-flight ls()/stat() holding the very lock that exists because
        // JSch's ChannelSftp is not thread-safe.
        val closing = sftpChannel
        sftpChannel = null
        _isConnected.value = false
        if (closing != null) {
            teardownScope.launch {
                channelMutex.withLock {
                    try {
                        closing.disconnect()
                    } catch (e: Exception) {
                        Logger.w("SFTPManager", "Failed to disconnect SFTP channel: ${e.message}")
                    }
                }
            }
        }

        notifyListeners { onSFTPDisconnected() }
    }

    /**
     * List files and directories in remote path
     */
    suspend fun listRemoteFiles(path: String): List<RemoteFileInfo> = withContext(Dispatchers.IO) {
        withChannel(emptyList()) { channel ->
            try {
                @Suppress("UNCHECKED_CAST")
                val entries = channel.ls(path) as Vector<ChannelSftp.LsEntry>

                entries.mapNotNull { entry ->
                    // Skip "." / ".." and drop any server-supplied name that is
                    // not a plain path component. A hostile server returning a
                    // filename with "/" or ".." could otherwise steer a later
                    // download outside the chosen local directory.
                    if (!isSafeRemoteName(entry.filename)) {
                        if (entry.filename != "." && entry.filename != "..") {
                            Logger.w("SFTPManager", "Skipping remote entry with unsafe name in $path")
                        }
                        null
                    } else {
                        RemoteFileInfo(
                            name = entry.filename,
                            path = if (path.endsWith("/")) "$path${entry.filename}" else "$path/${entry.filename}",
                            size = entry.attrs.size,
                            permissions = entry.attrs.permissionsString,
                            isDirectory = entry.attrs.isDir,
                            isSymlink = entry.attrs.isLink,
                            modifiedTime = entry.attrs.mTime * 1000L,
                            owner = entry.attrs.uId,
                            group = entry.attrs.gId
                        )
                    }
                }.sortedWith(compareBy<RemoteFileInfo> { !it.isDirectory }.thenBy { it.name.lowercase() })
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to list remote files in $path", e)
                // Re-thrown (not swallowed as an empty list) so the caller can
                // tell "genuinely empty directory" apart from "listing failed"
                // and surface the real reason (permission denied, bad path,
                // connection drop) to the user instead of rendering a blank
                // panel with no explanation.
                throw e
            }
        }
    }

    /**
     * Get remote file attributes
     */
    suspend fun getRemoteFileAttributes(path: String): RemoteFileInfo? = withContext(Dispatchers.IO) {
        withChannel(null) { channel ->
            try {
                val attrs = channel.stat(path)
                val name = File(path).name

                RemoteFileInfo(
                    name = name,
                    path = path,
                    size = attrs.size,
                    permissions = attrs.permissionsString,
                    isDirectory = attrs.isDir,
                    isSymlink = attrs.isLink,
                    modifiedTime = attrs.mTime * 1000L,
                    owner = attrs.uId,
                    group = attrs.gId
                )
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to get attributes for $path", e)
                null
            }
        }
    }

    /**
     * Upload file to remote server
     */
    suspend fun uploadFile(
        localFile: File,
        remotePath: String,
        listener: TransferListener? = null,
        allowResume: Boolean = false
    ): TransferTask {
        val transferId = generateTransferId()
        val task = TransferTask(
            id = transferId,
            type = TransferType.UPLOAD,
            localPath = localFile.absolutePath,
            remotePath = remotePath,
            totalBytes = localFile.length(),
            listener = listener,
            allowResume = allowResume
        )

        activeTransfers[transferId] = task

        transferScope.launch {
            transferSlots.withPermit {
                performUpload(task)
            }
        }

        Logger.d("SFTPManager", "Started upload: ${localFile.name} -> $remotePath")
        return task
    }

    /**
     * Recursively upload a local directory to the remote server.
     *
     * A single [TransferTask] spans the whole subtree — progress reflects
     * total bytes across every contained file, so the transfer list shows
     * one row per folder upload rather than one per file inside it.
     */
    suspend fun uploadDirectory(
        localDir: File,
        remoteDir: String,
        listener: TransferListener? = null
    ): TransferTask {
        val transferId = generateTransferId()
        val totalBytes = localDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        val task = TransferTask(
            id = transferId,
            type = TransferType.UPLOAD,
            localPath = localDir.absolutePath,
            remotePath = remoteDir,
            totalBytes = totalBytes,
            listener = listener
        )

        activeTransfers[transferId] = task

        transferScope.launch {
            transferSlots.withPermit {
                performDirectoryUpload(task, localDir, remoteDir)
            }
        }

        Logger.d("SFTPManager", "Started directory upload: ${localDir.name} -> $remoteDir")
        return task
    }

    private suspend fun performDirectoryUpload(
        task: TransferTask,
        localDir: File,
        remoteDir: String
    ) = withContext(Dispatchers.IO) {
        // Same dedicated-channel rationale as performUpload — a long-running
        // transfer must not block or corrupt the shared metadata channel.
        val channel = sshConnection.openDedicatedSftpChannel()
        if (channel == null) {
            task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_not_connected)))
            return@withContext
        }

        try {
            task.updateState(TransferState.ACTIVE)

            if (!localDir.isDirectory) {
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_no_local_dir)))
                return@withContext
            }

            val localRoot = localDir.canonicalFile
            uploadDirectoryContents(
                channel,
                localDir,
                remoteDir,
                task,
                localRoot,
                mutableSetOf(localRoot.path),
                depth = 0
            )

            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i("SFTPManager", "Directory upload cancelled: ${task.localPath}")
                return@withContext
            }

            task.complete(TransferResult.Success)
            Logger.i("SFTPManager", "Directory upload completed: ${task.localPath}")

            // Audit logging — best-effort, never break the SFTP success path.
            try {
                val app = sshConnection.context.applicationContext as? io.github.tabssh.TabSSHApplication
                app?.auditLogManager?.logSftpUpload(
                    sshConnection.profile,
                    sshConnection.id,
                    remoteDir,
                    task.totalBytes
                )
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Audit log (sftpUpload) failed: ${e.message}")
            }
        } catch (e: CancellationException) {
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Directory upload failed: ${task.localPath}", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.transfer_error_dir_upload)))
        } finally {
            // The dedicated channel is owned by this transfer — always release it.
            try {
                channel.disconnect()
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Failed to disconnect transfer channel", e)
            }
            activeTransfers.remove(task.id)
        }
    }

    /**
     * Recursively mirrors [localDir]'s contents under [remoteDir]: creates
     * each remote directory (tolerating "already exists") before descending
     * into it or uploading its files. Reuses [transferWithProgress] so a
     * directory upload accounts bytes through the same path as a single-file
     * one, keeping the one [TransferTask]'s progress accurate across the
     * whole subtree.
     */
    private suspend fun uploadDirectoryContents(
        channel: ChannelSftp,
        localDir: File,
        remoteDir: String,
        task: TransferTask,
        localRoot: File,
        visitedDirectories: MutableSet<String>,
        depth: Int
    ) {
        if (depth >= MAX_DIRECTORY_DEPTH) {
            throw IOException(uiTextResolver.uiText(R.string.transfer_error_depth))
        }
        try {
            channel.mkdir(remoteDir)
        } catch (e: SftpException) {
            val alreadyExists = try {
                channel.stat(remoteDir).isDir
            } catch (statError: SftpException) {
                Logger.w("SFTPManager", "uploadDirectoryContents failed: ${statError.javaClass.simpleName}: ${statError.message}")
                false
            }
            if (!alreadyExists) throw e
        }

        val children = localDir.listFiles()?.sortedBy { it.name } ?: emptyList()
        for (child in children) {
            if (task.isCancelled()) return

            val canonicalChild = child.canonicalFile
            if (!isStrictDescendant(localRoot, canonicalChild)) {
                throw IOException(uiTextResolver.uiText(R.string.transfer_error_escape))
            }

            val remoteChildPath = if (remoteDir.endsWith("/")) {
                "$remoteDir${child.name}"
            } else {
                "$remoteDir/${child.name}"
            }

            if (child.isDirectory) {
                // A symlink can point to an ancestor or an already visited
                // directory. Skip repeated canonical targets to avoid cycles
                // and duplicate uploads.
                if (visitedDirectories.add(canonicalChild.path)) {
                    uploadDirectoryContents(
                        channel,
                        child,
                        remoteChildPath,
                        task,
                        localRoot,
                        visitedDirectories,
                        depth + 1
                    )
                }
                continue
            }

            channel.put(remoteChildPath).use { out ->
                child.inputStream().use { input ->
                    transferWithProgress(input, out, task)
                }
            }

            if (preservePermissions) {
                try {
                    channel.chmod(getLocalFilePermissions(child), remoteChildPath)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve permissions for $remoteChildPath", e)
                }
            }

            if (preserveTimestamps) {
                try {
                    channel.setMtime(remoteChildPath, (child.lastModified() / 1000).toInt())
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve timestamp for $remoteChildPath", e)
                }
            }
        }
    }

    /**
     * Download file from remote server
     */
    suspend fun downloadFile(
        remotePath: String,
        localFile: File,
        listener: TransferListener? = null,
        allowResume: Boolean = false
    ): TransferTask {
        val transferId = generateTransferId()

        // Get remote file size
        val remoteFileInfo = getRemoteFileAttributes(remotePath)
        val totalBytes = remoteFileInfo?.size ?: 0L

        val task = TransferTask(
            id = transferId,
            type = TransferType.DOWNLOAD,
            localPath = localFile.absolutePath,
            remotePath = remotePath,
            totalBytes = totalBytes,
            listener = listener,
            allowResume = allowResume
        )

        activeTransfers[transferId] = task

        transferScope.launch {
            transferSlots.withPermit {
                performDownload(task)
            }
        }

        Logger.d("SFTPManager", "Started download: $remotePath -> ${localFile.name}")
        return task
    }

    /**
     * Recursively download a remote directory to a local directory.
     *
     * Mirrors [uploadDirectory]: a single [TransferTask] spans the whole
     * subtree, with total bytes computed up front by walking the remote
     * tree via `ls`, so the transfer list shows one row per folder download
     * rather than one per file inside it.
     */
    suspend fun downloadDirectory(
        remotePath: String,
        localDir: File,
        listener: TransferListener? = null
    ): TransferTask {
        val transferId = generateTransferId()
        val totalBytes = withContext(Dispatchers.IO) {
            withChannel(0L) { channel -> remoteDirectorySize(channel, remotePath) }
        }

        val task = TransferTask(
            id = transferId,
            type = TransferType.DOWNLOAD,
            localPath = localDir.absolutePath,
            remotePath = remotePath,
            totalBytes = totalBytes,
            listener = listener
        )

        activeTransfers[transferId] = task

        transferScope.launch {
            transferSlots.withPermit {
                performDirectoryDownload(task, remotePath, localDir)
            }
        }

        Logger.d("SFTPManager", "Started directory download: $remotePath -> ${localDir.name}")
        return task
    }

    /**
     * Sums file sizes under [remoteDir] recursively via `ls`, skipping any
     * entry with an unsafe name (same rule as [listRemoteFiles]). Assumes
     * the caller already holds [channelMutex] (via [withChannel]).
     */
    private fun remoteDirectorySize(channel: ChannelSftp, remoteDir: String, depth: Int = 0): Long {
        if (depth >= MAX_DIRECTORY_DEPTH) {
            Logger.w("SFTPManager", "Directory size walk reached the maximum depth")
            return 0L
        }
        val entries = try {
            @Suppress("UNCHECKED_CAST")
            channel.ls(remoteDir) as Vector<ChannelSftp.LsEntry>
        } catch (e: SftpException) {
            Logger.w("SFTPManager", "Failed to size remote directory $remoteDir", e)
            return 0L
        }

        var total = 0L
        for (entry in entries) {
            if (!isSafeRemoteName(entry.filename) || entry.attrs.isLink) continue
            val childPath = if (remoteDir.endsWith("/")) "$remoteDir${entry.filename}" else "$remoteDir/${entry.filename}"
            total += if (entry.attrs.isDir) {
                remoteDirectorySize(channel, childPath, depth + 1)
            } else {
                entry.attrs.size
            }
        }
        return total
    }

    private suspend fun performDirectoryDownload(
        task: TransferTask,
        remoteDir: String,
        localDir: File
    ) = withContext(Dispatchers.IO) {
        // Same dedicated-channel rationale as performDownload — a long-running
        // transfer must not block or corrupt the shared metadata channel.
        val channel = sshConnection.openDedicatedSftpChannel()
        if (channel == null) {
            task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_not_connected)))
            return@withContext
        }

        try {
            task.updateState(TransferState.ACTIVE)

            downloadDirectoryContents(
                channel,
                remoteDir,
                localDir,
                localDir.canonicalFile,
                task,
                depth = 0
            )

            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i("SFTPManager", "Directory download cancelled: ${task.remotePath}")
                return@withContext
            }

            task.complete(TransferResult.Success)
            Logger.i("SFTPManager", "Directory download completed: ${task.remotePath}")

            // Audit logging — best-effort, never break the SFTP success path.
            try {
                val app = sshConnection.context.applicationContext as? io.github.tabssh.TabSSHApplication
                app?.auditLogManager?.logSftpDownload(
                    sshConnection.profile,
                    sshConnection.id,
                    remoteDir,
                    task.totalBytes
                )
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Audit log (sftpDownload) failed: ${e.message}")
            }
        } catch (e: CancellationException) {
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Directory download failed: ${task.remotePath}", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.transfer_error_dir_download)))
        } finally {
            // The dedicated channel is owned by this transfer — always release it.
            try {
                channel.disconnect()
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Failed to disconnect transfer channel", e)
            }
            activeTransfers.remove(task.id)
        }
    }

    /**
     * Recursively mirrors [remoteDir]'s contents into [localDir]: creates
     * each local directory before descending into it or downloading its
     * files. Reuses [transferWithProgress] so a directory download accounts
     * bytes through the same path as a single-file one.
     */
    private suspend fun downloadDirectoryContents(
        channel: ChannelSftp,
        remoteDir: String,
        localDir: File,
        localRoot: File,
        task: TransferTask,
        depth: Int
    ) {
        if (depth >= MAX_DIRECTORY_DEPTH) {
            throw IOException(uiTextResolver.uiText(R.string.transfer_error_depth))
        }
        if (localDir.canonicalFile != localRoot && !isStrictDescendant(localRoot, localDir.canonicalFile)) {
            throw IOException(uiTextResolver.uiText(R.string.transfer_error_escape))
        }
        if (!localDir.exists() && !localDir.mkdirs()) {
            throw IOException(uiTextResolver.uiText(R.string.sftp_error_create_dir, localDir.absolutePath))
        }

        @Suppress("UNCHECKED_CAST")
        val entries = channel.ls(remoteDir) as Vector<ChannelSftp.LsEntry>
        val children = entries
            .filter { isSafeRemoteName(it.filename) && !it.attrs.isLink }
            .sortedWith(compareBy<ChannelSftp.LsEntry> { !it.attrs.isDir }.thenBy { it.filename.lowercase() })

        for (entry in children) {
            if (task.isCancelled()) return

            val childRemotePath = if (remoteDir.endsWith("/")) "$remoteDir${entry.filename}" else "$remoteDir/${entry.filename}"
            val childLocalFile = File(localDir, entry.filename)

            if (entry.attrs.isDir) {
                downloadDirectoryContents(
                    channel,
                    childRemotePath,
                    childLocalFile,
                    localRoot,
                    task,
                    depth + 1
                )
                continue
            }

            if (!isStrictDescendant(localRoot, childLocalFile.canonicalFile)) {
                throw IOException(uiTextResolver.uiText(R.string.transfer_error_escape))
            }

            channel.get(childRemotePath).use { inputStream ->
                FileOutputStream(childLocalFile, false).use { output ->
                    transferWithProgress(inputStream, output, task)
                }
            }

            if (preservePermissions) {
                try {
                    setLocalFilePermissions(childLocalFile, entry.attrs.permissionsString)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve permissions for $childRemotePath", e)
                }
            }

            if (preserveTimestamps) {
                try {
                    childLocalFile.setLastModified(entry.attrs.mTime * 1000L)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve timestamp for $childRemotePath", e)
                }
            }
        }
    }

    private suspend fun performUpload(task: TransferTask) = withContext(Dispatchers.IO) {
        // Each transfer runs on its own dedicated ChannelSftp. JSch channels are
        // not thread-safe, and a long-running transfer must not block or corrupt
        // the shared cached metadata channel used by listRemoteFiles/stat/etc.
        val channel = sshConnection.openDedicatedSftpChannel()
        if (channel == null) {
            task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_not_connected)))
            return@withContext
        }

        try {
            task.updateState(TransferState.ACTIVE)
            val localFile = File(task.localPath)

            if (!localFile.exists()) {
                task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_no_local_file)))
                return@withContext
            }

            // Check if we should resume
            val remoteExists = try {
                channel.stat(task.remotePath)
                true
            } catch (e: SftpException) {
                Logger.w("SFTPManager", "performUpload failed: ${e.javaClass.simpleName}: ${e.message}")
                false
            }

            val remoteSize = if (remoteExists) {
                try {
                    channel.stat(task.remotePath).size
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "performUpload failed: ${e.javaClass.simpleName}: ${e.message}")
                    0L
                }
            } else {
                0L
            }

            val startOffset = resumeOffset(
                resumeSupport = resumeSupport,
                allowResume = task.allowResume,
                destinationExists = remoteExists,
                destinationSize = remoteSize,
                sourceSize = localFile.length()
            )
            if (startOffset > 0) {
                Logger.d("SFTPManager", "Resuming upload from byte $startOffset")
            }

            task.setBytesTransferred(startOffset)

            // Perform upload with progress monitoring
            // Both streams wrapped in .use{} so that an exception in transferWithProgress
            // (or in inputStream creation) does not leak the SFTP put stream.
            val outputStream = if (startOffset > 0) {
                channel.put(task.remotePath, ChannelSftp.RESUME)
            } else {
                channel.put(task.remotePath)
            }
            outputStream.use { out ->
                localFile.inputStream().use { inputStream ->
                    if (startOffset > 0) {
                        skipFully(inputStream, startOffset)
                    }
                    transferWithProgress(inputStream, out, task)
                }
            }

            // Set file permissions if requested
            if (preservePermissions) {
                try {
                    val localPerms = getLocalFilePermissions(localFile)
                    channel.chmod(localPerms, task.remotePath)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve permissions", e)
                }
            }

            // Set timestamps if requested
            if (preserveTimestamps) {
                try {
                    val mtime = (localFile.lastModified() / 1000).toInt()
                    channel.setMtime(task.remotePath, mtime)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve timestamps", e)
                }
            }

            // transferWithProgress exits its copy loop on cancellation, so a
            // cancelled transfer would otherwise fall through and report Success
            // over a partial file. Surface the cancellation as Cancelled instead.
            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i("SFTPManager", "Upload cancelled: ${task.localPath}")
                return@withContext
            }

            task.complete(TransferResult.Success)
            Logger.i("SFTPManager", "Upload completed: ${task.localPath}")

            // Audit logging — best-effort, never break the SFTP success path.
            try {
                val app = sshConnection.context.applicationContext as? io.github.tabssh.TabSSHApplication
                app?.auditLogManager?.logSftpUpload(
                    sshConnection.profile,
                    sshConnection.id,
                    task.remotePath,
                    localFile.length()
                )
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Audit log (sftpUpload) failed: ${e.message}")
            }
        } catch (e: CancellationException) {
            // Scope cancellation is not a transfer error — reporting it as one
            // hid a cancelled transfer behind a bogus TransferResult.Error.
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Upload failed: ${task.localPath}", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.transfer_error_upload)))
        } finally {
            // The dedicated channel is owned by this transfer — always release it.
            try {
                channel.disconnect()
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Failed to disconnect transfer channel", e)
            }
            activeTransfers.remove(task.id)
        }
    }

    private suspend fun performDownload(task: TransferTask) = withContext(Dispatchers.IO) {
        // Dedicated per-transfer channel — see performUpload for the rationale.
        val channel = sshConnection.openDedicatedSftpChannel()
        if (channel == null) {
            task.complete(TransferResult.Error(uiTextResolver.uiText(R.string.sftp_error_not_connected)))
            return@withContext
        }

        try {
            task.updateState(TransferState.ACTIVE)
            val localFile = File(task.localPath)

            // Check if we should resume
            val startOffset = resumeOffset(
                resumeSupport = resumeSupport,
                allowResume = task.allowResume,
                destinationExists = localFile.exists(),
                destinationSize = if (localFile.exists()) localFile.length() else 0L,
                sourceSize = task.totalBytes
            )
            if (startOffset > 0) {
                Logger.d("SFTPManager", "Resuming download from byte $startOffset")
            }

            task.setBytesTransferred(startOffset)

            // Perform download with progress monitoring
            // inputStream wrapped in .use{} so it is closed if outputStream
            // construction or transferWithProgress throws.
            channel.get(task.remotePath).use { inputStream ->
                // Skip bytes if resuming
                if (startOffset > 0) {
                    skipFully(inputStream, startOffset)
                }

                // Resume-download fix: previously this branch called
                // `localFile.outputStream().close()` (which truncates the
                // partial file to zero bytes) and then `appendOutputStream()`
                // which was a stub that *also* truncated, so resuming a
                // download discarded the bytes-on-disk and silently produced
                // a tail-only file. Use FileOutputStream(file, append=true)
                // so the post-skip bytes are appended after the already-
                // downloaded prefix.
                val outputStream = if (startOffset > 0) {
                    FileOutputStream(localFile, true)
                } else {
                    FileOutputStream(localFile, false)
                }

                outputStream.use { output ->
                    transferWithProgress(inputStream, output, task)
                }
            }

            // Set file permissions if requested
            if (preservePermissions) {
                try {
                    val remoteAttrs = channel.stat(task.remotePath)
                    setLocalFilePermissions(localFile, remoteAttrs.permissionsString)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve permissions", e)
                }
            }

            // Set timestamps if requested
            if (preserveTimestamps) {
                try {
                    val remoteAttrs = channel.stat(task.remotePath)
                    localFile.setLastModified(remoteAttrs.mTime * 1000L)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Failed to preserve timestamps", e)
                }
            }

            // A cancelled download leaves a partial file on disk — report
            // Cancelled rather than falling through to a false Success.
            if (task.isCancelled()) {
                task.complete(TransferResult.Cancelled)
                Logger.i("SFTPManager", "Download cancelled: ${task.remotePath}")
                return@withContext
            }

            task.complete(TransferResult.Success)
            Logger.i("SFTPManager", "Download completed: ${task.remotePath}")

            // Audit logging — best-effort, never break the SFTP success path.
            try {
                val app = sshConnection.context.applicationContext as? io.github.tabssh.TabSSHApplication
                app?.auditLogManager?.logSftpDownload(
                    sshConnection.profile,
                    sshConnection.id,
                    task.remotePath,
                    localFile.length()
                )
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Audit log (sftpDownload) failed: ${e.message}")
            }
        } catch (e: CancellationException) {
            // Same as the upload path: cancellation must propagate, not be
            // reported to the UI as a failed transfer.
            task.complete(TransferResult.Cancelled)
            throw e
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Download failed: ${task.remotePath}", e)
            task.complete(TransferResult.Error(e.message ?: uiTextResolver.uiText(R.string.transfer_error_download)))
        } finally {
            // The dedicated channel is owned by this transfer — always release it.
            try {
                channel.disconnect()
            } catch (e: Exception) {
                Logger.w("SFTPManager", "Failed to disconnect transfer channel", e)
            }
            activeTransfers.remove(task.id)
        }
    }

    private suspend fun transferWithProgress(
        input: InputStream,
        output: OutputStream,
        task: TransferTask
    ) {
        val buffer = ByteArray(bufferSize)
        var lastProgressUpdate = System.currentTimeMillis()

        try {
            while (!task.isCancelled()) {
                // Honour a pause request. Nothing used to read isPaused(), so
                // the UI showed PAUSED while the copy ran to completion — a
                // user pausing a 1 GB download on metered data still paid for
                // the whole gigabyte.
                while (task.isPaused() && !task.isCancelled()) {
                    delay(PAUSE_POLL_INTERVAL_MS)
                }
                if (task.isCancelled()) break

                val bytesRead = input.read(buffer)
                if (bytesRead <= 0) break

                output.write(buffer, 0, bytesRead)
                task.addBytesTransferred(bytesRead.toLong())

                // Update progress periodically (not on every chunk for performance)
                val now = System.currentTimeMillis()
                // Update every 100ms
                if (now - lastProgressUpdate > 100) {
                    task.notifyProgress()
                    lastProgressUpdate = now
                }

                // Check for cancellation
                if (task.isCancelled()) {
                    break
                }

                // Yield to prevent blocking
                yield()
            }

            output.flush()
        } catch (e: Exception) {
            Logger.e("SFTPManager", "Error during transfer", e)
            throw e
        }
    }

    /**
     * Create remote directory
     */
    suspend fun createRemoteDirectory(path: String): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                channel.mkdir(path)
                Logger.d("SFTPManager", "Created remote directory: $path")
                true
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to create remote directory: $path", e)
                false
            }
        }
    }

    /**
     * Delete remote file or directory
     */
    suspend fun deleteRemoteFile(path: String, isDirectory: Boolean): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                if (isDirectory) {
                    deleteRemoteDirectoryRecursive(channel, path)
                } else {
                    channel.rm(path)
                }
                Logger.d("SFTPManager", "Deleted remote ${if (isDirectory) "directory" else "file"}: $path")
                // Audit logging — best-effort, never break the SFTP success path.
                try {
                    val app = sshConnection.context.applicationContext as? io.github.tabssh.TabSSHApplication
                    app?.auditLogManager?.logSftpDelete(sshConnection.profile, sshConnection.id, path)
                } catch (e: Exception) {
                    Logger.w("SFTPManager", "Audit log (sftpDelete) failed: ${e.message}")
                }
                true
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to delete remote $path", e)
                false
            }
        }
    }

    private fun deleteRemoteDirectoryRecursive(channel: ChannelSftp, path: String) {
        try {
            @Suppress("UNCHECKED_CAST")
            val entries = channel.ls(path) as Vector<ChannelSftp.LsEntry>

            entries.forEach { entry ->
                if (entry.filename != "." && entry.filename != "..") {
                    val entryPath = "$path/${entry.filename}"
                    if (entry.attrs.isDir) {
                        deleteRemoteDirectoryRecursive(channel, entryPath)
                    } else {
                        channel.rm(entryPath)
                    }
                }
            }

            channel.rmdir(path)
        } catch (e: SftpException) {
            Logger.e("SFTPManager", "Error deleting directory contents: $path", e)
            throw e
        }
    }

    /**
     * Rename/move remote file or directory
     */
    suspend fun renameRemoteFile(oldPath: String, newPath: String): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                channel.rename(oldPath, newPath)
                Logger.d("SFTPManager", "Renamed remote: $oldPath -> $newPath")
                true
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to rename remote: $oldPath -> $newPath", e)
                false
            }
        }
    }

    /**
     * Change remote file permissions
     */
    suspend fun changeRemotePermissions(path: String, permissions: Int): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                channel.chmod(permissions, path)
                Logger.d("SFTPManager", "Changed permissions for $path to ${Integer.toOctalString(permissions)}")
                true
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to change permissions for $path", e)
                false
            }
        }
    }

    /**
     * Get current remote working directory
     */
    suspend fun getRemoteWorkingDirectory(): String? = withContext(Dispatchers.IO) {
        withChannel(null) { channel ->
            try {
                val pwd = channel.pwd()
                Logger.d("SFTPManager", "Remote working directory: $pwd")
                pwd
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to get remote working directory", e)
                null
            }
        }
    }

    /**
     * Change remote working directory
     */
    suspend fun changeRemoteDirectory(path: String): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                channel.cd(path)
                Logger.d("SFTPManager", "Changed remote directory to: $path")
                true
            } catch (e: SftpException) {
                Logger.e("SFTPManager", "Failed to change remote directory to: $path", e)
                false
            }
        }
    }

    /**
     * Check if remote path exists
     */
    suspend fun remoteFileExists(path: String): Boolean = withContext(Dispatchers.IO) {
        withChannel(false) { channel ->
            try {
                channel.stat(path)
                true
            } catch (e: SftpException) {
                Logger.w("SFTPManager", "remoteFileExists failed: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
        }
    }

    /**
     * Get all active transfers
     */
    fun getActiveTransfers(): List<TransferTask> = activeTransfers.values.toList()

    /**
     * Cancel a transfer
     */
    fun cancelTransfer(transferId: String) {
        activeTransfers[transferId]?.cancel()
        activeTransfers.remove(transferId)
    }

    /**
     * Cancel all transfers
     */
    fun cancelAllTransfers() {
        Logger.d("SFTPManager", "Cancelling all transfers (${activeTransfers.size} active)")

        activeTransfers.values.forEach { it.cancel() }
        activeTransfers.clear()
    }

    // Helper methods

    private fun generateTransferId(): String = UUID.randomUUID().toString()

    /**
     * Run [block] against the shared SFTP channel under [channelMutex], so
     * metadata operations never touch JSch's non-thread-safe channel
     * concurrently. Returns [default] when the channel is not open.
     */
    private suspend fun <T> withChannel(default: T, block: suspend (ChannelSftp) -> T): T = channelMutex.withLock {
        val channel = sftpChannel ?: return@withLock default
        block(channel)
    }

    /**
     * True if [name] is a single, safe path component. A malicious or compromised
     * server can return directory entries whose filename contains a path
     * separator or "..", which would let a later download escape the chosen local
     * directory (path traversal). Reject anything that is not a plain component.
     */
    private fun isSafeRemoteName(name: String): Boolean = name.isNotEmpty() &&
        name != "." &&
        name != ".." &&
        !name.contains('/') &&
        !name.contains('\\') &&
        name.none { it.code < 0x20 }

    private fun getLocalFilePermissions(file: File): Int {
        // Convert Java file permissions to Unix octal format
        var permissions = 0
        // 0400 in octal
        if (file.canRead()) permissions = permissions or 0x100
        // 0200 in octal
        if (file.canWrite()) permissions = permissions or 0x80
        // 0100 in octal
        if (file.canExecute()) permissions = permissions or 0x40

        // Default to 644 for files, 755 for directories if no specific permissions
        return if (permissions == 0) {
            // 0755 and 0644 in hexadecimal
            if (file.isDirectory) 0x1ed else 0x1a4
        } else {
            // Add group/other read permissions (044 in octal)
            permissions or 0x24
        }
    }

    private fun setLocalFilePermissions(file: File, permissionsString: String) {
        // Parse Unix permissions string and apply to local file
        // This is limited on Android but we can set basic read/write/execute
        try {
            val readable = permissionsString[1] == 'r'
            val writable = permissionsString[2] == 'w'
            val executable = permissionsString[3] == 'x'

            file.setReadable(readable)
            file.setWritable(writable)
            file.setExecutable(executable)
        } catch (e: Exception) {
            Logger.w("SFTPManager", "Failed to set local file permissions", e)
        }
    }

    // Listener management

    fun addListener(listener: SFTPListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: SFTPListener) {
        listeners.remove(listener)
    }

    private inline fun notifyListeners(action: SFTPListener.() -> Unit) {
        listeners.forEach { it.action() }
    }

    /**
     * Cleanup resources
     */
    fun cleanup() {
        Logger.d("SFTPManager", "Cleaning up SFTP manager")

        cancelAllTransfers()
        disconnect()
        transferScope.cancel()
        listeners.clear()
    }
}

/**
 * Remote file information
 */
data class RemoteFileInfo(
    val name: String,
    val path: String,
    val size: Long,
    val permissions: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val modifiedTime: Long,
    val owner: Int,
    val group: Int
)

/**
 * SFTP event listener interface
 */
interface SFTPListener {
    fun onSFTPConnected() {}
    fun onSFTPDisconnected() {}
    fun onTransferStarted(transfer: TransferTask) {}
    fun onTransferProgress(transfer: TransferTask) {}
    fun onTransferCompleted(transfer: TransferTask, result: TransferResult) {}
    fun onDirectoryChanged(newPath: String) {}
}
