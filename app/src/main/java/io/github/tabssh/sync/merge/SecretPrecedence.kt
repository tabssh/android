package io.github.tabssh.sync.merge

/** Decides which value wins when a secret differs between this device and the sync file. A secret has no timestamp. */
object SecretPrecedence {

    /**
     * With a [baseHash] the local value stays only when it changed here since the last sync. Without one, it stays when
     * this device wrote the sync file, or when it was saved here after the file was written; otherwise the file wins.
     */
    fun keepsLocal(
        localHash: String,
        baseHash: String?,
        writtenByThisDevice: Boolean,
        localStoredAt: Long?,
        fileWrittenAt: Long
    ): Boolean {
        if (baseHash != null) return localHash != baseHash
        return writtenByThisDevice || (localStoredAt != null && localStoredAt > fileWrittenAt)
    }
}
