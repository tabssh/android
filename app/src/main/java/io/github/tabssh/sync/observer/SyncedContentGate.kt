package io.github.tabssh.sync.observer

import io.github.tabssh.utils.logging.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Drops change notifications that altered nothing sync carries. Every connect stamps a key's last use and a host key's
 * last verification, which invalidates their tables and would start a sync with nothing to send.
 *
 * [signatures] maps a table that holds such stamps to a hash of its synced content. Any other table always counts.
 */
internal class SyncedContentGate(private val signatures: Map<String, suspend () -> Int>) {

    private val last = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Record the current content, so only later differences count. */
    suspend fun prime() {
        signatures.forEach { (table, signature) -> read(signature)?.let { last[table] = it } }
    }

    /** The members of [tables] whose synced content may have changed. */
    suspend fun changed(tables: Set<String>): Set<String> = tables.filterTo(mutableSetOf()) { table ->
        val signature = signatures[table] ?: return@filterTo true
        // Content that cannot be read counts as changed
        val now = read(signature) ?: return@filterTo true
        last.put(table, now) != now
    }

    private suspend fun read(signature: suspend () -> Int): Int? = try {
        signature()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("SyncedContentGate", "Could not read synced content: ${e.message}")
        null
    }
}
