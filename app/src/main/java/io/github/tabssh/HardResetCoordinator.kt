package io.github.tabssh

import android.app.job.JobScheduler
import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.tabssh.storage.preferences.PreferenceManager
import java.io.File
import java.security.KeyStore

/** Applies the build-gated one-time data reset before the app opens its data stores. */
internal object HardResetCoordinator {
    private const val TAG = "HardResetCoordinator"
    private const val NOTICE_FILE = "hard-reset-notice-pending"
    private const val IN_PROGRESS_FILE = "hard-reset-in-progress"
    private val preservedDirectoryNames = setOf("ssl", "tor", "i2p")

    /** Runs before WorkManager, Room, or another preference consumer is initialized. */
    fun run(context: Context) {
        val appContext = context.applicationContext ?: context
        val preferences = PreferenceManager(appContext)
        val hasRecord = preferences.hasSpecVersionRecord()
        val record = preferences.specVersionRecord()
        val nowUtc = java.text.SimpleDateFormat("yyyyMMddHHmm", java.util.Locale.ROOT).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date())
        val cutoff = if (BuildConfig.APP_RESET_CUTOFF <= nowUtc) {
            BuildConfig.APP_RESET_CUTOFF
        } else {
            BuildConfig.AI_RESET_CUTOFF
        }
        val currentVersion = maxOf(BuildConfig.TABSSH_SPEC_VERSION, cutoff)
        val stale = record == null || !record.matches(Regex("\\d{12}")) || record < cutoff
        val noBackup = appContext.noBackupFilesDir ?: File(appContext.applicationInfo.dataDir, "no_backup")
        val marker = File(noBackup, IN_PROGRESS_FILE)
        val resetPending = isRegularFileWithoutFollowingLinks(marker)
        val deviceProtectedContext = appContext.createDeviceProtectedStorageContext()
        val hasStoredData = listOf(appContext, deviceProtectedContext).any(::hasStoredData)

        if (!hasRecord && !hasStoredData && !resetPending) {
            check(preferences.recordSpecVersion(currentVersion)) { "Could not record current specification version" }
            return
        }

        if (!BuildConfig.APP_RESET) {
            if (stale) {
                Log.w(TAG, "Install specification ${record ?: "missing"} is older than required $cutoff; app_reset is off")
            }
            return
        }

        if (!stale) {
            if (resetPending) check(marker.delete()) { "Could not remove completed reset marker" }
            return
        }
        ensureDirectoryWithoutFollowingLinks(noBackup)
        if (isSymbolicLink(marker)) check(marker.delete()) { "Could not remove reset marker symlink" }
        if (!isRegularFileWithoutFollowingLinks(marker)) {
            check(marker.createNewFile()) { "Could not create reset progress marker" }
        }
        appContext.getSystemService(JobScheduler::class.java)?.cancelAll()
        deleteAppKeystoreAliases()

        val storageContexts = listOf(appContext, appContext.createDeviceProtectedStorageContext())
        storageContexts.forEach(::clearStorage)
        ensureDirectoryWithoutFollowingLinks(noBackup)
        File(noBackup, NOTICE_FILE).writeText(NOTICE_FILE)
        check(preferences.replacePreferencesWithSpecVersion(currentVersion)) {
            "Could not commit reset specification version"
        }
        if (marker.exists()) check(marker.delete()) { "Could not remove reset progress marker" }
        Log.w(TAG, "Reset app data from specification ${record ?: "missing"} to required $cutoff")
    }

    fun hasPendingNotice(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        return File(noBackupDirectory(appContext), NOTICE_FILE).isFile
    }

    fun acknowledgeNotice(context: Context) {
        val notice = File(noBackupDirectory(context.applicationContext ?: context), NOTICE_FILE)
        if (notice.exists()) check(notice.delete()) { "Could not acknowledge reset notice" }
    }

    private fun noBackupDirectory(context: Context): File = context.noBackupFilesDir
        ?: File(context.applicationInfo.dataDir, "no_backup")

    private fun hasStoredData(context: Context): Boolean = context.databaseList().isNotEmpty() ||
        directoryContainsStoredData(File(context.applicationInfo.dataDir))

    private fun directoryContainsStoredData(directory: File): Boolean {
        if (isSymbolicLink(directory)) return true
        if (!directory.exists()) return false
        if (!directory.isDirectory) return true
        val children = directory.listFiles() ?: error("Could not list app data at ${directory.absolutePath}")
        return children.any(::directoryContainsStoredData)
    }

    private fun deleteAppKeystoreAliases() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val aliases = keyStore.aliases()
        while (aliases.hasMoreElements()) keyStore.deleteEntry(aliases.nextElement())
    }

    private fun ensureDirectoryWithoutFollowingLinks(directory: File) {
        if (isSymbolicLink(directory)) {
            check(directory.delete()) { "Could not remove app-data symlink ${directory.absolutePath}" }
        }
        if (directory.exists() && !directory.isDirectory) {
            check(directory.delete()) { "Could not remove app-data file ${directory.absolutePath}" }
        }
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create app-data directory ${directory.absolutePath}"
        }
    }

    private fun isSymbolicLink(file: File): Boolean = try {
        val mode = Os.lstat(file.absolutePath).st_mode
        (mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) {
            false
        } else {
            throw IllegalStateException(
                "Could not inspect app data at ${file.absolutePath}",
                error
            )
        }
    }

    private fun isRegularFileWithoutFollowingLinks(file: File): Boolean = try {
        val mode = Os.lstat(file.absolutePath).st_mode
        (mode and OsConstants.S_IFMT) == OsConstants.S_IFREG
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) {
            false
        } else {
            throw IllegalStateException(
                "Could not inspect app data at ${file.absolutePath}",
                error
            )
        }
    }

    // The deprecated API is kept to remove legacy app-specific Android/media data during reset.
    @Suppress("DEPRECATION")
    private fun clearStorage(context: Context) {
        context.databaseList().forEach { name ->
            check(context.deleteDatabase(name)) { "Could not delete app database $name" }
        }
        val defaultPreferencesFile = "${context.packageName}_preferences.xml"
        val inProgress = File(noBackupDirectory(context), IN_PROGRESS_FILE).absolutePath
        val roots = listOfNotNull(
            File(context.applicationInfo.dataDir, "shared_prefs"),
            context.filesDir,
            context.noBackupFilesDir,
            context.cacheDir,
            context.codeCacheDir
        ) + context.getExternalFilesDirs(null).filterNotNull() +
            context.externalCacheDirs.filterNotNull() +
            context.externalMediaDirs.filterNotNull() +
            context.obbDirs.filterNotNull()

        roots.distinctBy { it.absolutePath }.forEach { root ->
            clearDirectory(
                root = root,
                keepDefaultPreferences = root.name == "shared_prefs" && !context.isDeviceProtectedStorage,
                defaultPreferencesFile = defaultPreferencesFile,
                inProgressPath = inProgress
            )
        }
    }

    private fun clearDirectory(
        root: File,
        keepDefaultPreferences: Boolean,
        defaultPreferencesFile: String,
        inProgressPath: String
    ) {
        if (isSymbolicLink(root)) {
            check(root.delete()) { "Could not remove app-data symlink ${root.absolutePath}" }
            return
        }
        if (!root.exists()) return
        check(root.isDirectory) { "Expected app data directory at ${root.absolutePath}" }
        val children = root.listFiles() ?: error("Could not list app data at ${root.absolutePath}")
        children.forEach { child ->
            if (isSymbolicLink(child)) {
                check(child.delete()) { "Could not remove app-data symlink ${child.absolutePath}" }
            } else {
                if (keepDefaultPreferences && child.name == defaultPreferencesFile) return@forEach
                if (child.absolutePath == inProgressPath) return@forEach
                if (child.name in preservedDirectoryNames && child.isDirectory) return@forEach
                if (child.isDirectory) clearDirectory(child, false, defaultPreferencesFile, inProgressPath)
                check(child.delete()) { "Could not delete app data at ${child.absolutePath}" }
            }
        }
    }
}
