package io.github.tabssh.sync.merge

/**
 * The merge base that is safe to record before anything has been uploaded: a base may only advance to a state both
 * sides hold. A base taken from the local state alone makes the next sync read an unsent local change as "unchanged
 * here, changed on the peer" and revert it.
 */
object SyncBaseAgreement {

    /**
     * [previous] advanced by every row and secret on which [local] and [remote] agree. Where they differ the previous
     * entry stays, so the change is still seen as a change on the side that made it.
     */
    fun agreed(previous: SyncBaseSnapshot?, local: SyncBaseSnapshot, remote: SyncBaseSnapshot): SyncBaseSnapshot = SyncBaseSnapshot(
        connections = rows(previous?.connections, local.connections, remote.connections, { it.id }) {
            MergeEngine.syncedView(it)
        },
        keys = rows(previous?.keys, local.keys, remote.keys, { it.keyId }) { MergeEngine.syncedView(it) },
        themes = rows(previous?.themes, local.themes, remote.themes, { it.themeId }) { MergeEngine.syncedView(it) },
        hostKeys = rows(previous?.hostKeys, local.hostKeys, remote.hostKeys, { it.id }) {
            MergeEngine.syncedView(it)
        },
        secretHashes = secrets(previous?.secretHashes.orEmpty(), local.secretHashes, remote.secretHashes)
    )

    private fun <T> rows(
        previous: List<T>?,
        local: List<T>,
        remote: List<T>,
        keyOf: (T) -> String,
        viewOf: (T) -> T
    ): List<T> {
        val before = previous.orEmpty().associateBy(keyOf)
        val here = local.associateBy(keyOf)
        val there = remote.associateBy(keyOf)
        return (before.keys + here.keys + there.keys).mapNotNull { key ->
            val mine = here[key]
            val theirs = there[key]
            when {
                mine != null && theirs != null && viewOf(mine) == viewOf(theirs) -> mine
                mine == null && theirs == null -> null
                else -> before[key]
            }
        }
    }

    private fun secrets(
        previous: Map<String, String>,
        local: Map<String, String>,
        remote: Map<String, String>
    ): Map<String, String> = (previous.keys + local.keys).mapNotNull { alias ->
        val mine = local[alias]
        val hash = if (mine != null && mine == remote[alias]) mine else previous[alias]
        hash?.let { alias to it }
    }.toMap()
}
