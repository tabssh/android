package io.github.tabssh.sync.data

import android.content.Context
import android.database.sqlite.SQLiteDatabaseLockedException
import androidx.preference.PreferenceManager as AndroidPreferenceManager
import androidx.room.withTransaction
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.crypto.keys.KeyStorage
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ConnectionGroup
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.HostKeyEntry
import io.github.tabssh.storage.database.entities.StoredKey
import io.github.tabssh.storage.database.entities.SyncTombstone
import io.github.tabssh.storage.database.entities.ThemeDefinition
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.sync.merge.SecretHashes
import io.github.tabssh.sync.merge.SecretPrecedence
import io.github.tabssh.sync.metadata.SyncMetadataManager
import io.github.tabssh.sync.models.MergeResult
import io.github.tabssh.sync.models.MergeStrategy
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncMetadata
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.utils.SharedPrefsCodec
import io.github.tabssh.utils.createUiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Applies synced data to local database
 */
class SyncDataApplier {

    companion object {
        private const val TAG = "SyncDataApplier"

        /**
         * Secret alias families whose suffix is a hypervisor-account id.
         */
        private val ACCOUNT_SECRET_PREFIXES = listOf(
            "hypervisor_account_",
            "oci_private_key_account_",
            "oci_passphrase_account_"
        )

        /**
         * Rewrites `*_account_{remoteId}` secret aliases onto the local ids the
         * accounts actually landed on.
         *
         * Hypervisor accounts use a device-local autoincrement primary key, so
         * an incoming account is matched by natural key and may keep a different
         * id here than it had on the sender. Its password alias embeds the
         * sender's id, so without this rewrite the credential would be stored
         * against a nonexistent account and the connection would prompt for a
         * password the user had already synced.
         *
         * Aliases with no remap entry (account filtered out by a toggle, or
         * skipped as stale) pass through unchanged.
         */
        internal fun remapAccountSecretAliases(
            secrets: Map<String, String>,
            idRemap: Map<Long, Long>
        ): Map<String, String> {
            if (idRemap.isEmpty()) return secrets
            return secrets.mapKeys { (alias, _) ->
                val prefix = ACCOUNT_SECRET_PREFIXES.firstOrNull { alias.startsWith(it) }
                    ?: return@mapKeys alias
                val remoteId = alias.removePrefix(prefix).toLongOrNull() ?: return@mapKeys alias
                val localId = idRemap[remoteId] ?: return@mapKeys alias
                if (localId == remoteId) alias else "$prefix$localId"
            }
        }

        /**
         * True when the incoming remote revision is older than what this device
         * already holds, so applying it would revert a local edit.
         *
         * Ordinary incoming rows with an older edit timestamp are rejected as
         * a stale-write guard. The three-way merge passes only selected remote
         * rows with `forceSelectedRemote=true`, so timestamps cannot override
         * the base/local/remote decision or an explicit user choice.
         */
        internal fun remoteIsStale(localModifiedAt: Long?, remoteModifiedAt: Long): Boolean = localModifiedAt != null && localModifiedAt > remoteModifiedAt

        internal fun shouldSkipRemote(
            localModifiedAt: Long?,
            remoteModifiedAt: Long,
            forceSelectedRemote: Boolean
        ): Boolean = !forceSelectedRemote && remoteIsStale(localModifiedAt, remoteModifiedAt)

        internal fun shouldApplyScope(forceSelectedRemote: Boolean, scopeEnabled: Boolean): Boolean = forceSelectedRemote || scopeEnabled

        internal fun <T> needsWrite(existing: T?, incoming: T): Boolean = existing != incoming

        internal data class PreferenceCategoryPayload(
            val values: Map<String, Any>,
            val defaultKeys: Set<String>
        )

        internal fun decodePreferenceCategory(
            category: String,
            value: JsonElement?
        ): PreferenceCategoryPayload? {
            val obj = value as? JsonObject ?: return null
            val fields = if ("_defaultFields" in obj) {
                val defaultFields = obj["_defaultFields"] as? JsonArray ?: return null
                defaultFields.map { item ->
                    (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                }
            } else {
                emptyList()
            }
            val values = obj.filterKeys { it != "_defaultFields" }.mapValues { (_, item) ->
                when (item) {
                    is JsonPrimitive -> item.booleanOrNull ?: item.intOrNull ?: item.doubleOrNull ?: item.content
                    is JsonObject -> item.toString()
                    else -> item.toString()
                }
            }
            val keys = SyncDataCollector.SYNC_PREFERENCE_KEYS[category].orEmpty()
            return PreferenceCategoryPayload(values, fields.mapNotNull(keys::get).toSet())
        }
    }

    private val context: Context
    private val database: TabSSHDatabase
    private val preferenceManager: PreferenceManager
    private val uiTextResolver by lazy { context.createUiTextResolver() }

    /**
     * Avoid Room invalidations when a peer re-sends a row already applied here.
     * The database observer treats invalidations as local edits, so identical
     * writes would otherwise schedule another sync indefinitely.
     */
    private suspend fun <T> writeIfChanged(
        existing: T?,
        incoming: T,
        write: suspend (T) -> Unit
    ): Boolean {
        if (!needsWrite(existing, incoming)) return false
        write(incoming)
        return true
    }

    // Credential managers — resolved from Application singleton so that
    // Keystore-backed secrets in the sync payload are restored on this device.
    private val app: TabSSHApplication?
        get() = context.applicationContext as? TabSSHApplication

    // Simple constructor for SAF sync
    constructor(context: Context) {
        this.context = context
        this.database = TabSSHDatabase.getDatabase(context)
        this.preferenceManager = PreferenceManager(context)
    }

    // Full constructor for advanced use
    constructor(
        context: Context,
        database: TabSSHDatabase,
        preferenceManager: PreferenceManager
    ) {
        this.context = context
        this.database = database
        this.preferenceManager = preferenceManager
    }

    /**
     * Apply the selected data rows from a sync package.
     */
    suspend fun applyAll(
        data: SyncDataPackage,
        secretBase: Map<String, String>? = null,
        forceSelectedRemote: Boolean = false
    ): ApplyResult = withContext(Dispatchers.IO) {
        try {
            var appliedCount = 0
            val remoteIsStale: (Long?, Long) -> Boolean = { local, remote ->
                shouldSkipRemote(local, remote, forceSelectedRemote)
            }

            // Self-healing pass — collapse any pre-existing duplicate rows the
            // user already accumulated before this fix landed. Cheap when there
            // are none; O(n) scan when there are. Runs outside the sync
            // transaction so the cleanup commits even if the payload apply
            // fails downstream.
            val collapsedGroups = collapseExistingDuplicateGroups()
            val collapsedConns = collapseExistingDuplicateConnections()
            if (collapsedGroups > 0 || collapsedConns > 0) {
                Logger.i(TAG, "Pre-apply dedup collapsed $collapsedGroups groups and $collapsedConns connections")
            }

            // Group UUID remap — populated as remote groups are matched to
            // local rows by (name, parent_id). Used when inserting incoming
            // connections so their group_id points at the surviving local
            // group UUID, not the remote one.
            val groupIdRemap = mutableMapOf<String, String>()

            // Remote hypervisor-account id -> surviving local id. Account
            // passwords travel as `hypervisor_account_{id}` aliases keyed on the
            // *sender's* autoincrement id, so whenever an incoming account lands
            // on a different local id the alias has to be rewritten with it or
            // the password would be filed under an account that does not exist.
            val hypervisorAccountIdRemap = mutableMapOf<Long, Long>()

            // H6 reverse half — a local tombstone suppresses re-adding an
            // incoming row that an out-of-date peer still carries (3-device /
            // re-download resurrection). Keyed by (entityType, entityKey) ->
            // deletedAt. An incoming row strictly newer than our delete is a
            // legitimate resurrection: it proceeds and its stale tombstone is
            // cleared so we stop re-suppressing and re-propagating the delete.
            val localTombstones = database.syncTombstoneDao().getAll()
                .associate { (it.entityType to it.entityKey) to it.deletedAt }
                .toMutableMap()
            suspend fun suppressed(type: String, key: String, incomingTs: Long?): Boolean {
                val deletedAt = localTombstones[type to key] ?: return false
                if (incomingTs != null && incomingTs > deletedAt) {
                    database.syncTombstoneDao().clear(type, key)
                    localTombstones.remove(type to key)
                    return false
                }
                return true
            }

            database.withTransaction {
                // Apply groups FIRST — connection.groupId references depend on
                // the remap this loop builds.
                if (forceSelectedRemote || preferenceManager.isSyncGroupsEnabled()) {
                    data.groups.forEach { g ->
                        try {
                            if (suppressed(TombstoneRecorder.GROUP, g.id, g.modifiedAt)) return@forEach
                            val sameId = database.connectionGroupDao().getGroupById(g.id)
                            val existing = database.connectionGroupDao()
                                .findByNaturalKey(g.name, g.parentId, g.id)
                            if (sameId != null && existing == null) {
                                // Same group on both devices: the newer edit wins, including a
                                // rename. Previously the REPLACE below let a stale remote name
                                // overwrite a newer local rename.
                                if (!remoteIsStale(sameId.modifiedAt, g.modifiedAt)) {
                                    val incoming = g.copy(isCollapsed = sameId.isCollapsed)
                                    if (writeIfChanged(sameId, incoming) { database.connectionGroupDao().updateGroup(it) }) {
                                        appliedCount++
                                    }
                                }
                                return@forEach
                            } else if (existing != null) {
                                groupIdRemap[g.id] = existing.id
                                val merged = mergeGroupFields(existing, g)
                                if (merged != existing) {
                                    database.connectionGroupDao().updateGroup(merged)
                                }
                            } else {
                                database.connectionGroupDao().insertGroup(g)
                            }
                            appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply group: ${g.name}", e)
                        }
                    }
                }

                // Apply connections — natural-key match on (host, port, username)
                // collapses records that were created independently on two devices
                // with different UUIDs.
                if (forceSelectedRemote || preferenceManager.isSyncConnectionsEnabled()) {
                    data.connections.forEach { connection ->
                        try {
                            if (suppressed(TombstoneRecorder.CONNECTION, connection.id, connection.modifiedAt)) return@forEach
                            val remappedGroupId = connection.groupId?.let { groupIdRemap[it] ?: it }
                            val incoming = if (remappedGroupId != connection.groupId) {
                                connection.copy(groupId = remappedGroupId)
                            } else {
                                connection
                            }
                            val existing = database.connectionDao()
                                .findDuplicate(incoming.host, incoming.port, incoming.username, incoming.id)
                            if (existing != null) {
                                val merged = mergeConnectionFields(existing, incoming)
                                if (writeIfChanged(existing, merged) {
                                        database.connectionDao().updateConnection(it)
                                    }
                                ) {
                                    appliedCount++
                                }
                            } else {
                                database.connectionDao().insertConnection(incoming)
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply connection: ${connection.name}", e)
                        }
                    }
                }

                // Apply keys
                if (forceSelectedRemote || preferenceManager.isSyncKeysEnabled()) {
                    data.keys.forEach { key ->
                        try {
                            if (suppressed(TombstoneRecorder.KEY, key.keyId, key.modifiedAt)) return@forEach
                            // upsert, not insert: KeyDao.insertKey aborts on an
                            // existing keyId, so a remote *edit* to an already-known
                            // key threw and was swallowed by the catch below.
                            val existing = database.keyDao().getKeyById(key.keyId)
                            if (remoteIsStale(existing?.modifiedAt, key.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, key) { database.keyDao().upsertKey(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply key: ${key.name}", e)
                        }
                    }
                }

                // Apply themes
                if (forceSelectedRemote || preferenceManager.isSyncThemesEnabled()) {
                    data.themes.forEach { theme ->
                        try {
                            if (suppressed(TombstoneRecorder.THEME, theme.themeId, theme.modifiedAt)) return@forEach
                            val existing = database.themeDao().getThemeById(theme.themeId)
                            if (writeIfChanged(existing, theme) { database.themeDao().insertTheme(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply theme: ${theme.name}", e)
                        }
                    }
                }

                // Apply host keys
                if (forceSelectedRemote || preferenceManager.isSyncHostKeysEnabled()) {
                    data.hostKeys.forEach { hostKey ->
                        try {
                            if (suppressed(TombstoneRecorder.HOST_KEY, hostKey.id, hostKey.modifiedAt)) return@forEach
                            val existing = database.hostKeyDao().getHostKeyById(hostKey.id)
                            if (writeIfChanged(existing, hostKey) { database.hostKeyDao().insertHostKey(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply host key: ${hostKey.hostname}", e)
                        }
                    }
                }

                // Wave 5.3 — apply workspaces (last-write-wins via REPLACE).
                if (forceSelectedRemote || preferenceManager.isSyncWorkspacesEnabled()) {
                    data.workspaces.forEach { ws ->
                        try {
                            if (suppressed(TombstoneRecorder.WORKSPACE, ws.id, ws.modifiedAt)) return@forEach
                            val existing = database.workspaceDao().getById(ws.id)
                            if (remoteIsStale(existing?.modifiedAt, ws.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, ws) { database.workspaceDao().upsert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply workspace: ${ws.name}", e)
                        }
                    }
                }

                // Wave 5.4 — snippets / identities / groups, REPLACE on PK conflict.
                if (forceSelectedRemote || preferenceManager.isSyncSnippetsEnabled()) {
                    data.snippets.forEach { s ->
                        try {
                            if (io.github.tabssh.storage.snippets.BuiltInSnippets.isBuiltIn(s.id)) return@forEach
                            if (suppressed(TombstoneRecorder.SNIPPET, s.id, s.modifiedAt)) return@forEach
                            // usageCount is local-only — never synced. Preserve the
                            // existing local value across this whole-row REPLACE.
                            val existing = database.snippetDao().getSnippetById(s.id)
                            if (remoteIsStale(existing?.modifiedAt, s.modifiedAt)) return@forEach
                            val incoming = s.copy(usageCount = existing?.usageCount ?: 0)
                            if (writeIfChanged(existing, incoming) { database.snippetDao().insertSnippet(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply snippet: ${s.name}", e)
                        }
                    }
                }
                if (forceSelectedRemote || preferenceManager.isSyncIdentitiesEnabled()) {
                    data.identities.forEach { id ->
                        try {
                            if (suppressed(TombstoneRecorder.IDENTITY, id.id, id.modifiedAt)) return@forEach
                            val existing = database.identityDao().getIdentityById(id.id)
                            if (remoteIsStale(existing?.modifiedAt, id.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, id) {
                                    database.identityDao().insert(it)
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply identity: ${id.name}", e)
                        }
                    }
                }
                // (Groups already applied at the top of the transaction so the
                // connection loop above could see the natural-key remap.)

                // Wave 7.1 — hypervisors / trusted_certificates, REPLACE on PK conflict.
                if (forceSelectedRemote || preferenceManager.isSyncHypervisorsEnabled()) {
                    data.hypervisors.forEach { h ->
                        try {
                            if (suppressed(TombstoneRecorder.HYPERVISOR, TombstoneRecorder.naturalKey(h), h.modifiedAt)) return@forEach
                            // connectionCount is local-only — never synced. Preserve
                            // the existing local value across this whole-row REPLACE.
                            val existing = database.hypervisorDao().getById(h.id)
                            if (remoteIsStale(existing?.modifiedAt, h.modifiedAt)) return@forEach
                            val incoming = h.copy(connectionCount = existing?.connectionCount ?: 0)
                            if (writeIfChanged(existing, incoming) { database.hypervisorDao().upsertForSync(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply hypervisor: ${h.name}", e)
                        }
                    }
                }
                if (forceSelectedRemote || preferenceManager.isSyncCertificatesEnabled()) {
                    data.certificates.forEach { c ->
                        try {
                            if (suppressed(TombstoneRecorder.CERTIFICATE, c.id, c.modifiedAt)) return@forEach
                            val existing = database.certificateDao().getCertificate(c.id)
                            if (remoteIsStale(existing?.modifiedAt, c.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, c) { database.certificateDao().insertCertificate(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply certificate: ${c.fingerprint}", e)
                        }
                    }
                }

                // Wave 11 — macros / monitor_slots, REPLACE on PK conflict.
                if (forceSelectedRemote || preferenceManager.isSyncMacrosEnabled()) {
                    data.macros.forEach { m ->
                        try {
                            if (suppressed(TombstoneRecorder.MACRO, m.id, m.modifiedAt)) return@forEach
                            // usageCount is local-only — never synced. Preserve the
                            // existing local value across this whole-row REPLACE.
                            val existing = database.macroDao().getMacroById(m.id)
                            if (remoteIsStale(existing?.modifiedAt, m.modifiedAt)) return@forEach
                            val incoming = m.copy(usageCount = existing?.usageCount ?: 0)
                            if (writeIfChanged(existing, incoming) { database.macroDao().insertMacro(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply macro: ${m.id}", e)
                        }
                    }
                }
                if (forceSelectedRemote || preferenceManager.isSyncMonitorSlotsEnabled()) {
                    data.monitorSlots.forEach { slot ->
                        try {
                            if (suppressed(TombstoneRecorder.MONITOR_SLOT, slot.id, slot.modifiedAt)) return@forEach
                            val existing = database.monitorSlotDao().getById(slot.id)
                            if (remoteIsStale(existing?.modifiedAt, slot.modifiedAt)) return@forEach
                            // Up/down state and check times are what THIS device last observed; they are not
                            // taken from sync, or a stale copy would overwrite a fresh "last seen up".
                            val incoming = slot.copy(
                                lastCheckedAt = existing?.lastCheckedAt ?: 0,
                                lastSeenUp = existing?.lastSeenUp ?: 0,
                                lastNotifiedDownAt = existing?.lastNotifiedDownAt ?: 0,
                                lastNotifiedUpAt = existing?.lastNotifiedUpAt ?: 0,
                                isCurrentlyDown = existing?.isCurrentlyDown ?: false,
                                consecutiveFailures = existing?.consecutiveFailures ?: 0
                            )
                            if (writeIfChanged(existing, incoming) { database.monitorSlotDao().insertOrReplace(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply monitor slot: ${slot.id}", e)
                        }
                    }
                }

                // Hypervisor account metadata. Password remains Keystore-bound on
                // each device, not transferred.
                //
                // `id` is a device-local autoincrement value, so matching on it
                // across devices is meaningless: the same account carries different
                // ids on two devices (duplicating the row) while unrelated accounts
                // can share one (overwriting each other). Match on the same natural
                // key the tombstone recorder uses, and carry the surviving local id.
                if (forceSelectedRemote || preferenceManager.isSyncHypervisorAccountsEnabled()) {
                    val localAccountsByKey = database.hypervisorAccountDao().getAllAccountsList()
                        .associateBy { TombstoneRecorder.naturalKey(it) }
                    data.hypervisorAccounts.forEach { a ->
                        try {
                            val key = TombstoneRecorder.naturalKey(a)
                            if (suppressed(TombstoneRecorder.HYPERVISOR_ACCOUNT, key, a.modifiedAt)) return@forEach
                            val existing = localAccountsByKey[key]
                            if (existing == null) {
                                val newId = database.hypervisorAccountDao().insert(a.copy(id = 0L))
                                hypervisorAccountIdRemap[a.id] = newId
                                appliedCount++
                            } else {
                                if (remoteIsStale(existing.modifiedAt, a.modifiedAt)) return@forEach
                                hypervisorAccountIdRemap[a.id] = existing.id
                                val incoming = a.copy(id = existing.id)
                                if (writeIfChanged(existing, incoming) { database.hypervisorAccountDao().update(it) }) {
                                    appliedCount++
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply hypervisor account: ${a.name}", e)
                        }
                    }
                }

                // Wave 13 — VNC hosts (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncVncHostsEnabled()) {
                    data.vncHosts.forEach { h ->
                        try {
                            if (suppressed(TombstoneRecorder.VNC_HOST, h.id, h.modifiedAt)) return@forEach
                            // connectionCount is local-only — never synced. Preserve
                            // the existing local value across this whole-row REPLACE.
                            val existing = database.vncHostDao().getById(h.id)
                            if (remoteIsStale(existing?.modifiedAt, h.modifiedAt)) return@forEach
                            val incoming = h.copy(connectionCount = existing?.connectionCount ?: 0)
                            if (writeIfChanged(existing, incoming) { database.vncHostDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply VNC host: ${h.name}", e)
                        }
                    }
                }
                // Wave 13 — VNC identity metadata (password not in row; Keystore-bound on each device).
                if (forceSelectedRemote || preferenceManager.isSyncVncIdentitiesEnabled()) {
                    data.vncIdentities.forEach { vi ->
                        try {
                            if (suppressed(TombstoneRecorder.VNC_IDENTITY, vi.id, vi.modifiedAt)) return@forEach
                            val existing = database.vncIdentityDao().getById(vi.id)
                            if (remoteIsStale(existing?.modifiedAt, vi.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, vi) { database.vncIdentityDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply VNC identity: ${vi.name}", e)
                        }
                    }
                }

                // Wave 14 — cloud provider account metadata. Token comes through the
                // secrets mechanism (cloud_token_{id}) and is applied outside the tx.
                if (forceSelectedRemote || preferenceManager.isSyncCloudAccountsEnabled()) {
                    data.cloudAccounts.forEach { ca ->
                        try {
                            if (suppressed(TombstoneRecorder.CLOUD_ACCOUNT, ca.id, ca.modifiedAt)) return@forEach
                            // connectionCount/lastConnected are local-only — never
                            // synced. Preserve the existing local values across
                            // this whole-row REPLACE.
                            val localCa = database.cloudAccountDao().getById(ca.id)
                            if (remoteIsStale(localCa?.modifiedAt, ca.modifiedAt)) return@forEach
                            val incoming = ca.copy(
                                connectionCount = localCa?.connectionCount ?: 0,
                                lastConnected = localCa?.lastConnected ?: 0
                            )
                            if (writeIfChanged(localCa, incoming) { database.cloudAccountDao().upsert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply cloud account: ${ca.name}", e)
                        }
                    }
                }

                // Saved SSH port-forward rules (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncPortForwardsEnabled()) {
                    data.portForwards.forEach { pf ->
                        try {
                            if (suppressed(TombstoneRecorder.PORT_FORWARD, pf.id, pf.modifiedAt)) return@forEach
                            val existing = database.portForwardDao().getById(pf.id)
                            if (remoteIsStale(existing?.modifiedAt, pf.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, pf) { database.portForwardDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply port forward: ${pf.name}", e)
                        }
                    }
                }

                // Direct Telnet hosts (last-write-wins REPLACE on UUID PK). Password stays
                // Keystore-bound and is applied separately via applySecrets' telnet_pw_ branch.
                if (forceSelectedRemote || preferenceManager.isSyncTelnetHostsEnabled()) {
                    data.telnetHosts.forEach { th ->
                        try {
                            if (suppressed(TombstoneRecorder.TELNET_HOST, th.id, th.modifiedAt)) return@forEach
                            val existing = database.telnetHostDao().getById(th.id)
                            if (remoteIsStale(existing?.modifiedAt, th.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, th) { database.telnetHostDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply telnet host: ${th.name}", e)
                        }
                    }
                }

                // Tracker: domain registrations (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncDomainsEnabled()) {
                    data.domains.forEach { d ->
                        try {
                            if (suppressed(TombstoneRecorder.DOMAIN, d.id, d.modifiedAt)) return@forEach
                            val existing = database.domainDao().getById(d.id)
                            if (remoteIsStale(existing?.modifiedAt, d.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, d) { database.domainDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply domain: ${d.domainName}", e)
                        }
                    }
                }

                // Tracker: VPS/hosting instances (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncVpsHostsEnabled()) {
                    data.vpsHosts.forEach { v ->
                        try {
                            if (suppressed(TombstoneRecorder.VPS_HOST, v.id, v.modifiedAt)) return@forEach
                            val existing = database.vpsHostDao().getById(v.id)
                            if (remoteIsStale(existing?.modifiedAt, v.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, v) { database.vpsHostDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply VPS host: ${v.hostname}", e)
                        }
                    }
                }

                // Reusable network routes (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncNetworkRoutesEnabled()) {
                    data.networkRoutes.forEach { nr ->
                        try {
                            if (suppressed(TombstoneRecorder.NETWORK_ROUTE, nr.id, nr.modifiedAt)) return@forEach
                            val existing = database.networkRouteDao().getById(nr.id)
                            if (remoteIsStale(existing?.modifiedAt, nr.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, nr) { database.networkRouteDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply network route: ${nr.name}", e)
                        }
                    }
                }

                // Saved pane groups (last-write-wins REPLACE on UUID PK).
                if (forceSelectedRemote || preferenceManager.isSyncPaneGroupsEnabled()) {
                    data.paneGroups.forEach { pg ->
                        try {
                            if (suppressed(TombstoneRecorder.PANE_GROUP, pg.id, pg.modifiedAt)) return@forEach
                            val existing = database.paneGroupDao().getById(pg.id)
                            if (remoteIsStale(existing?.modifiedAt, pg.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, pg) { database.paneGroupDao().insert(it) }) appliedCount++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply pane group: ${pg.name}", e)
                        }
                    }
                }

                // Container subsystem — five Long-PK entities, applied by raw id (see
                // TombstoneRecorder KDoc); tombstone suppression keys on naturalKey().
                if (forceSelectedRemote || preferenceManager.isSyncContainersEnabled()) {
                    data.containerHosts.forEach { h ->
                        try {
                            if (suppressed(TombstoneRecorder.CONTAINER_HOST, TombstoneRecorder.naturalKey(h), h.modifiedAt)) return@forEach
                            // connectionCount is local-only — never synced. Preserve
                            // the existing local value across this whole-row apply.
                            val existing = database.containerHostDao().getById(h.id)
                            if (remoteIsStale(existing?.modifiedAt, h.modifiedAt)) return@forEach
                            // The check clock is this device's own: a synced value would overwrite the time of a
                            // check made here with an older one recorded elsewhere.
                            val incoming = h.copy(
                                connectionCount = existing?.connectionCount ?: 0,
                                lastUpdateCheck = existing?.lastUpdateCheck ?: 0,
                                lastConnected = maxOf(existing?.lastConnected ?: 0, h.lastConnected)
                            )
                            if (writeIfChanged(existing, incoming) {
                                    if (existing == null) {
                                        database.containerHostDao().insert(it)
                                    } else {
                                        database.containerHostDao().update(it)
                                    }
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply container host: ${h.name}", e)
                        }
                    }
                    data.registryCredentials.forEach { c ->
                        try {
                            if (suppressed(TombstoneRecorder.REGISTRY_CREDENTIAL, TombstoneRecorder.naturalKey(c), c.modifiedAt)) return@forEach
                            val existing = database.registryCredentialDao().getById(c.id)
                            if (remoteIsStale(existing?.modifiedAt, c.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, c) {
                                    if (existing == null) {
                                        database.registryCredentialDao().insert(it)
                                    } else {
                                        database.registryCredentialDao().update(it)
                                    }
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply registry credential: ${c.registryHost}", e)
                        }
                    }
                    data.composeStacks.forEach { s ->
                        try {
                            if (suppressed(TombstoneRecorder.COMPOSE_STACK, TombstoneRecorder.naturalKey(s), s.modifiedAt)) return@forEach
                            val existing = database.composeStackDao().getById(s.id)
                            if (remoteIsStale(existing?.modifiedAt, s.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, s) {
                                    if (existing == null) {
                                        database.composeStackDao().insert(it)
                                    } else {
                                        database.composeStackDao().update(it)
                                    }
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply compose stack: ${s.name}", e)
                        }
                    }
                    data.singleContainerConfigs.forEach { c ->
                        try {
                            if (suppressed(TombstoneRecorder.SINGLE_CONTAINER_CONFIG, TombstoneRecorder.naturalKey(c), c.modifiedAt)) return@forEach
                            val existing = database.singleContainerConfigDao().getById(c.id)
                            if (remoteIsStale(existing?.modifiedAt, c.modifiedAt)) return@forEach
                            if (writeIfChanged(existing, c) {
                                    if (existing == null) {
                                        database.singleContainerConfigDao().insert(it)
                                    } else {
                                        database.singleContainerConfigDao().update(it)
                                    }
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply single-container config: ${c.name}", e)
                        }
                    }
                    data.containerAutoUpdatePolicies.forEach { p ->
                        try {
                            if (suppressed(TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY, TombstoneRecorder.naturalKey(p), p.modifiedAt)) return@forEach
                            val existing = database.containerAutoUpdatePolicyDao().getById(p.id)
                            if (remoteIsStale(existing?.modifiedAt, p.modifiedAt)) return@forEach
                            // What a check found on THIS device (pending update, last digest, check time) is
                            // never taken from sync: applying it put back updates that had just been cleared
                            // and replaced the real check time with an older one.
                            val incoming = p.copy(
                                lastCheckedAt = existing?.lastCheckedAt ?: 0,
                                lastDigestSeen = existing?.lastDigestSeen,
                                pendingUpdateDigest = existing?.pendingUpdateDigest,
                                composeProject = existing?.composeProject
                            )
                            if (writeIfChanged(existing, incoming) {
                                    if (existing == null) {
                                        database.containerAutoUpdatePolicyDao().insert(it)
                                    } else {
                                        database.containerAutoUpdatePolicyDao().update(it)
                                    }
                                }
                            ) {
                                appliedCount++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            rethrowIfDatabaseLocked(e)
                            Logger.w(TAG, "Failed to apply container auto-update policy: ${p.containerNameOrStackName}", e)
                        }
                    }
                }
            }

            // Preferences touch SharedPreferences, UI state and ThemeManager;
            // apply them after the database transaction commits so they cannot
            // lengthen the write lock or leave external state ahead of a failed
            // database apply.
            if (shouldApplyScope(forceSelectedRemote, preferenceManager.isSyncSettingsEnabled())) {
                appliedCount += applyPreferences(data.preferences)
            }

            // H6 — apply remote tombstones (delete propagation). A peer that
            // deleted a row ships its tombstone in the payload; without this
            // the upsert-union above resurrects the row on the next sync. Runs
            // after the upsert tx so a same-payload edit is already written and
            // its modifiedAt participates in the last-write-wins comparison.
            appliedCount += applyTombstones(data.tombstones, forceSelectedRemote)

            // Apply credentials outside the Room transaction — Keystore
            // AES-GCM encrypt/decrypt is I/O and must not run inside a DB tx.
            if (data.secrets.isNotEmpty()) {
                applySecrets(
                    remapAccountSecretAliases(data.secrets, hypervisorAccountIdRemap),
                    secretBase,
                    data.metadata
                )
            } else {
                Logger.d(TAG, "No secrets in sync payload (empty device)")
            }

            // Dashboard config lives in SharedPreferences outside the Room DB.
            if (data.dashboardConfig.isNotEmpty() && shouldApplyScope(
                    forceSelectedRemote,
                    preferenceManager.isSyncDashboardEnabled()
                )
            ) {
                appliedCount += applyDashboardConfig(data.dashboardConfig, forceSelectedRemote)
            }

            // Named SharedPreferences files (sort orders, cluster command
            // history, snippet variable recall) — user data outside the Room DB.
            if (data.namedPreferenceFiles.isNotEmpty() && shouldApplyScope(
                    forceSelectedRemote,
                    preferenceManager.isSyncSettingsEnabled()
                )
            ) {
                appliedCount += applyNamedPreferenceFiles(data.namedPreferenceFiles)
            }

            Logger.i(TAG, "Applied $appliedCount items from sync data")
            ApplyResult.Success(appliedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to apply sync data", e)
            ApplyResult.Error(uiTextResolver.uiText(R.string.sync_error_apply, e.message))
        }
    }

    /**
     * H6 — apply the tombstones carried in a sync payload so remote deletes
     * propagate to this device.
     *
     * Per tombstone, the local row (resolved by its stable cross-device key)
     * is deleted UNLESS a strictly-newer local copy exists, unless the caller
     * passed a three-way-selected tombstone after comparing both rows against
     * their shared base. Three entities carry no modifiedAt
     * (HypervisorProfile, TrustedCertificate, MonitorSlot); for those an
     * incoming tombstone wins unconditionally — documented ceiling in AI.md.
     *
     * When the delete stands, the tombstone is persisted into this device's own
     * sync_tombstones via recordIfAbsent so a third device learns of the delete
     * on the next hop — without this a tombstone dies after one propagation.
     */
    private suspend fun applyTombstones(tombstones: List<SyncTombstone>, forceSelectedRemote: Boolean = false): Int {
        if (tombstones.isEmpty()) return 0
        val dao = database.syncTombstoneDao()

        // Secret tombstones touch the Keystore rather than Room, so they are
        // applied outside the database transaction — Keystore crypto must never
        // hold a write lock.
        val (secretTombstones, entityTombstones) =
            tombstones.partition { it.entityType == TombstoneRecorder.SECRET }
        val secretsDeleted = applySecretTombstones(secretTombstones)
        if (entityTombstones.isEmpty()) return secretsDeleted

        // Natural-key lookup maps for the two Long-PK entities — built once and
        // only when the payload actually carries such a tombstone.
        val hypervisorsByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.HYPERVISOR }) {
                database.hypervisorDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        val accountsByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.HYPERVISOR_ACCOUNT }) {
                database.hypervisorAccountDao().getAllAccountsList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        // Same natural-key treatment for the five Long-PK container entities.
        val containerHostsByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.CONTAINER_HOST }) {
                database.containerHostDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        val registryCredentialsByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.REGISTRY_CREDENTIAL }) {
                database.registryCredentialDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        val composeStacksByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.COMPOSE_STACK }) {
                database.composeStackDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        val singleContainerConfigsByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.SINGLE_CONTAINER_CONFIG }) {
                database.singleContainerConfigDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }
        val containerAutoUpdatePoliciesByKey =
            if (tombstones.any { it.entityType == TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY }) {
                database.containerAutoUpdatePolicyDao().getAllList()
                    .associateBy { TombstoneRecorder.naturalKey(it) }
            } else {
                emptyMap()
            }

        var deleted = secretsDeleted
        database.withTransaction {
            entityTombstones.forEach { t ->
                try {
                    // localWins == a strictly-newer local copy survives the
                    // delete; otherwise the row (if any) is removed here.
                    val localWins: Boolean = if (forceSelectedRemote) {
                        false
                    } else {
                        when (t.entityType) {
                            TombstoneRecorder.CONNECTION -> {
                                val row = database.connectionDao().getConnectionById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) {
                                        database.connectionDao().deleteConnectionById(t.entityKey)
                                        // Keep the Panes registry and any saved pane-group membership accurate.
                                        io.github.tabssh.storage.registry.ConnectableHostRegistry
                                            .removeConnectionProfile(database, t.entityKey)
                                        database.hypervisorDao().clearLinkedConnectionId(t.entityKey)
                                    }
                                    // A monitor slot left behind by an earlier sync points at a connection that is gone
                                    database.monitorSlotDao().deleteByConnectionId(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.GROUP -> {
                                val row = database.connectionGroupDao().getGroupById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.connectionGroupDao().deleteGroupById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.KEY -> {
                                val row = database.keyDao().getKeyById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.keyDao().deleteKeyById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.THEME -> {
                                val row = database.themeDao().getThemeById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.themeDao().deleteThemeById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.HOST_KEY -> {
                                val row = database.hostKeyDao().getHostKeyById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.hostKeyDao().deleteHostKeyById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.WORKSPACE -> {
                                val row = database.workspaceDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.workspaceDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.SNIPPET -> {
                                val row = database.snippetDao().getSnippetById(t.entityKey)
                                if (io.github.tabssh.storage.snippets.BuiltInSnippets.isBuiltIn(t.entityKey)) {
                                    true
                                } else if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.snippetDao().deleteSnippetById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.IDENTITY -> {
                                val row = database.identityDao().getIdentityById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.identityDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.MACRO -> {
                                val row = database.macroDao().getMacroById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.macroDao().deleteMacro(row)
                                    false
                                }
                            }

                            TombstoneRecorder.VNC_HOST -> {
                                val row = database.vncHostDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.vncHostDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.VNC_IDENTITY -> {
                                val row = database.vncIdentityDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.vncIdentityDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.CLOUD_ACCOUNT -> {
                                val row = database.cloudAccountDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) {
                                        database.cloudAccountDao().deleteById(t.entityKey)
                                        // Keep the Panes registry and any saved pane-group membership accurate.
                                        io.github.tabssh.storage.registry.ConnectableHostRegistry
                                            .removeCloudAccount(database, t.entityKey)
                                    }
                                    false
                                }
                            }

                            TombstoneRecorder.PORT_FORWARD -> {
                                val row = database.portForwardDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.portForwardDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.NETWORK_ROUTE -> {
                                val row = database.networkRouteDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.networkRouteDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.DOMAIN -> {
                                val row = database.domainDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.domainDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.VPS_HOST -> {
                                val row = database.vpsHostDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.vpsHostDao().deleteById(t.entityKey)
                                    false
                                }
                            }

                            TombstoneRecorder.TELNET_HOST -> {
                                val row = database.telnetHostDao().getById(t.entityKey)
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) {
                                        database.telnetHostDao().deleteById(t.entityKey)
                                        // Keep the Panes registry and any saved pane-group membership accurate.
                                        io.github.tabssh.storage.registry.ConnectableHostRegistry
                                            .removeTelnetHost(database, t.entityKey)
                                    }
                                    false
                                }
                            }

                            TombstoneRecorder.HYPERVISOR_ACCOUNT -> {
                                val row = accountsByKey[t.entityKey]
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.hypervisorAccountDao().delete(row)
                                    false
                                }
                            }

                            // Timestamp-less entities — no last-write-wins signal, so
                            // an incoming tombstone always wins (documented ceiling).
                            TombstoneRecorder.HYPERVISOR -> {
                                val row = hypervisorsByKey[t.entityKey]
                                if (row != null) database.hypervisorDao().delete(row)
                                false
                            }

                            TombstoneRecorder.CERTIFICATE -> {
                                val row = database.certificateDao().getCertificate(t.entityKey)
                                if (row != null) database.certificateDao().deleteCertificate(row)
                                false
                            }

                            TombstoneRecorder.MONITOR_SLOT -> {
                                val row = database.monitorSlotDao().getById(t.entityKey)
                                if (row != null) database.monitorSlotDao().delete(row)
                                false
                            }

                            TombstoneRecorder.CONTAINER_HOST -> {
                                val row = containerHostsByKey[t.entityKey]
                                if (row != null) {
                                    database.containerHostDao().delete(row)
                                    // Cascade: registry row + saved pane-group member references
                                    io.github.tabssh.storage.registry.ConnectableHostRegistry.removeContainerHost(database, row.id)
                                }
                                false
                            }

                            TombstoneRecorder.REGISTRY_CREDENTIAL -> {
                                val row = registryCredentialsByKey[t.entityKey]
                                if (row != null) database.registryCredentialDao().delete(row)
                                false
                            }

                            TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY -> {
                                val row = containerAutoUpdatePoliciesByKey[t.entityKey]
                                if (row != null) database.containerAutoUpdatePolicyDao().delete(row)
                                false
                            }

                            // ComposeStack/SingleContainerConfig carry a user-edit
                            // timestamp in modifiedAt, so last-write-wins applies the
                            // same way as HYPERVISOR_ACCOUNT. updatedAt is the
                            // last-fetched *status cache* stamp — it moves on every
                            // poll, so comparing it would let a background refresh
                            // outvote a peer's genuine delete forever.
                            TombstoneRecorder.COMPOSE_STACK -> {
                                val row = composeStacksByKey[t.entityKey]
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.composeStackDao().delete(row)
                                    false
                                }
                            }

                            TombstoneRecorder.SINGLE_CONTAINER_CONFIG -> {
                                val row = singleContainerConfigsByKey[t.entityKey]
                                if (row != null && row.modifiedAt > t.deletedAt) {
                                    true
                                } else {
                                    if (row != null) database.singleContainerConfigDao().delete(row)
                                    false
                                }
                            }

                            TombstoneRecorder.DASHBOARD -> {
                                io.github.tabssh.storage.preferences.NamedPreferences
                                    .open(context, "multi_host_dashboard").edit().remove(t.entityKey).apply()
                                false
                            }

                            TombstoneRecorder.NAMED_PREFERENCE -> {
                                val separator = t.entityKey.indexOf('/')
                                if (separator > 0 && separator < t.entityKey.lastIndex) {
                                    val file = t.entityKey.substring(0, separator)
                                    val key = t.entityKey.substring(separator + 1)
                                    if (file in SyncDataCollector.NAMED_PREF_FILES) {
                                        io.github.tabssh.storage.preferences.NamedPreferences
                                            .open(context, file).edit().remove(key).apply()
                                    }
                                }
                                false
                            }

                            else -> false
                        }
                    }
                    if (localWins) {
                        // Local edit outlived the peer's delete — drop the
                        // tombstone so the surviving row is not re-deleted.
                        dao.clear(t.entityType, t.entityKey)
                    } else {
                        // Persist for transitive propagation to a third device.
                        dao.recordIfAbsent(t)
                        deleted++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    rethrowIfDatabaseLocked(e)
                    Logger.w(TAG, "Failed to apply tombstone ${t.entityType}/${t.entityKey}: ${e.message}")
                }
            }
        }
        if (deleted > 0) Logger.i(TAG, "Applied $deleted remote tombstone(s)")
        return deleted
    }

    /**
     * Apply secret tombstones: a credential removed on one device must be
     * removed here too, or the upload-only union resurrects it on the next
     * cycle.
     *
     * Secrets carry no modification timestamp, so there is no last-write-wins
     * comparison to make — a delete always wins. Each alias is still filtered
     * through [isSecretAliasEnabled], so a category the user excluded from sync
     * cannot have its credentials deleted by a peer either.
     */
    private suspend fun applySecretTombstones(tombstones: List<SyncTombstone>): Int {
        if (tombstones.isEmpty()) return 0
        val dao = database.syncTombstoneDao()
        val pm: SecurePasswordManager? = app?.securePasswordManager
        val ks: KeyStorage? = app?.keyStorage
        var deleted = 0
        tombstones.forEach { t ->
            val alias = t.entityKey
            if (!isSecretAliasEnabled(alias)) return@forEach
            try {
                when {
                    alias.startsWith("ssh_key_") -> ks?.deleteKey(alias.removePrefix("ssh_key_"))

                    // Wire alias is conn_pw_{id}; the Keystore alias is the bare id.
                    alias.startsWith("conn_pw_") -> pm?.clearPassword(alias.removePrefix("conn_pw_"))

                    // Wire alias is telnet_pw_{id}; the Keystore alias is the bare id.
                    alias.startsWith("telnet_pw_") -> pm?.clearPassword(alias.removePrefix("telnet_pw_"))

                    else -> pm?.clearPassword(alias)
                }
                // Persist for transitive propagation to a third device.
                dao.recordIfAbsent(t)
                deleted++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to apply secret tombstone for alias $alias: ${e.message}")
            }
        }
        return deleted
    }

    /**
     * Restore Keystore-backed credentials from the sync secrets map.
     *
     * Entries whose key starts with "ssh_key_" are base64-encoded JSch bytes
     * and are stored via [KeyStorage.importKeyFromBackup]. All other entries
     * are password/token strings stored via [SecurePasswordManager.storePassword].
     *
     * Each alias family is gated by the local sync toggle that owns its
     * category — a device that has, say, VNC sync disabled must not adopt
     * `vnc_host_*` secrets from a peer even if that peer had it enabled.
     */
    private suspend fun applySecrets(
        secrets: Map<String, String>,
        secretBase: Map<String, String>?,
        source: SyncMetadata
    ) {
        val writtenHere = secretBase != null && source.deviceId == SyncMetadataManager(context).getDeviceId()
        val pm: SecurePasswordManager? = app?.securePasswordManager
        val ks: KeyStorage? = app?.keyStorage
        if (pm == null) Logger.w(TAG, "SecurePasswordManager unavailable — Keystore-backed secrets will not be restored")
        if (ks == null) Logger.w(TAG, "KeyStorage unavailable — SSH key bytes will not be restored")
        var passwordCount = 0
        var keyCount = 0
        secrets.forEach { (alias, value) ->
            if (value.isEmpty()) return@forEach
            if (!isSecretAliasEnabled(alias)) return@forEach
            // A value kept here is uploaded next, so the peer's older copy does not overwrite it
            if (secretBase != null && pm != null && !alias.startsWith("ssh_key_")) {
                val keystoreAlias = alias.removePrefix("conn_pw_").removePrefix("telnet_pw_")
                val local = try {
                    pm.retrievePassword(keystoreAlias)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (!local.isNullOrEmpty()) {
                    if (local == value) return@forEach
                    if (SecretPrecedence.keepsLocal(
                            SecretHashes.of(local),
                            secretBase[alias],
                            writtenHere,
                            pm.storedAt(keystoreAlias),
                            source.syncTimestamp
                        )
                    ) {
                        Logger.d(TAG, "Kept the local secret for $alias: it is newer than the synced one")
                        return@forEach
                    }
                }
            }
            try {
                if (alias.startsWith("ssh_key_")) {
                    if (ks != null) {
                        val keyId = alias.removePrefix("ssh_key_")
                        val bytes = android.util.Base64.decode(value, android.util.Base64.NO_WRAP)
                        // Re-encrypting identical material on every sync is Keystore work for nothing
                        val changed = ks.retrieveJSchBytes(keyId)?.contentEquals(bytes) != true
                        if (changed && ks.importKeyFromBackup(keyId, bytes)) keyCount++
                    }
                } else if (alias.startsWith("conn_pw_")) {
                    // Wire alias is conn_pw_{id}; the Keystore alias is the bare
                    // connection id, which is what the SSH path reads.
                    if (pm != null) {
                        pm.storePassword(
                            alias.removePrefix("conn_pw_"),
                            value,
                            SecurePasswordManager.StorageLevel.ENCRYPTED
                        )
                        passwordCount++
                    }
                } else if (alias.startsWith("telnet_pw_")) {
                    // Wire alias is telnet_pw_{id}; the Keystore alias is the bare
                    // telnet host id, which is what the connect-time ephemeral
                    // ConnectionProfile synthesis reads.
                    if (pm != null) {
                        pm.storePassword(
                            alias.removePrefix("telnet_pw_"),
                            value,
                            SecurePasswordManager.StorageLevel.ENCRYPTED
                        )
                        passwordCount++
                    }
                } else {
                    if (pm != null) {
                        pm.storePassword(
                            alias,
                            value,
                            SecurePasswordManager.StorageLevel.ENCRYPTED
                        )
                        passwordCount++
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to restore secret $alias: ${e.message}")
            }
        }
        Logger.i(TAG, "Restored $passwordCount passwords and $keyCount SSH keys from sync")
    }

    /**
     * Maps a secret alias to the local sync toggle that owns its category.
     *
     * Deny-by-default: an alias whose prefix this build does not recognise has
     * no owning toggle, so honouring it would silently write a credential the
     * user never consented to sync. Adding a new alias family therefore
     * requires adding its branch here.
     */
    private fun isSecretAliasEnabled(alias: String): Boolean = when {
        alias.startsWith("identity_") -> preferenceManager.isSyncIdentitiesEnabled()

        alias.startsWith("conn_pw_") -> preferenceManager.isSyncConnectionsEnabled()

        alias.startsWith("key_passphrase_") || alias.startsWith("ssh_key_") ->
            preferenceManager.isSyncKeysEnabled()

        alias.startsWith("hypervisor_account_") ||
            alias.startsWith("oci_private_key_account_") ||
            alias.startsWith("oci_passphrase_account_") -> preferenceManager.isSyncHypervisorAccountsEnabled()

        alias.startsWith("hypervisor_") -> preferenceManager.isSyncHypervisorsEnabled()

        alias.startsWith("vnc_identity_") -> preferenceManager.isSyncVncIdentitiesEnabled()

        alias.startsWith("vnc_host_") -> preferenceManager.isSyncVncHostsEnabled()

        alias.startsWith("cloud_token_") -> preferenceManager.isSyncCloudAccountsEnabled()

        alias.startsWith("container_host_") || alias.startsWith("registry_credential_") ->
            preferenceManager.isSyncContainersEnabled()

        alias.startsWith("telnet_pw_") -> preferenceManager.isSyncTelnetHostsEnabled()

        else -> false
    }

    /**
     * Apply merge result to database
     */
    suspend fun applyMergeResult(
        connectionResult: MergeResult<ConnectionProfile>,
        keyResult: MergeResult<StoredKey>,
        themeResult: MergeResult<ThemeDefinition>,
        hostKeyResult: MergeResult<HostKeyEntry>,
        preferences: Map<String, JsonElement>
    ): ApplyResult = withContext(Dispatchers.IO) {
        try {
            var appliedCount = 0

            // Wrap entity writes in a single Room transaction. Without this,
            // a partial failure (DB I/O error, cancellation) midway through
            // applyConnections / applyKeys / applyThemes / applyHostKeys
            // would commit some rows and abort others, leaving the local
            // DB inconsistent with the remote sync state. Preferences live
            // in SharedPreferences (not the Room DB) so the call to
            // applyPreferences is intentionally outside the transaction.
            database.withTransaction {
                appliedCount += applyConnections(connectionResult)
                appliedCount += applyKeys(keyResult)
                appliedCount += applyThemes(themeResult)
                appliedCount += applyHostKeys(hostKeyResult)
            }
            appliedCount += applyPreferences(preferences)

            Logger.d(TAG, "Applied $appliedCount sync changes successfully")

            ApplyResult.Success(appliedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to apply sync data", e)
            ApplyResult.Error(uiTextResolver.uiText(R.string.sync_error_apply, e.message))
        }
    }

    /**
     * Apply connections
     */
    private suspend fun applyConnections(result: MergeResult<ConnectionProfile>): Int {
        var count = 0

        result.added.forEach { connection ->
            try {
                // Same natural-key guard as applyAll(). MergeEngine keys by
                // UUID PK, so a remote row that semantically matches a local
                // one but has a different UUID slips through as "added" — we
                // catch it here and merge instead of inserting a duplicate.
                val sameId = database.connectionDao().getConnectionById(connection.id)
                val existing = sameId ?: database.connectionDao()
                    .findDuplicate(connection.host, connection.port, connection.username, connection.id)
                if (existing != null) {
                    val merged = mergeConnectionFields(existing, connection)
                    database.connectionDao().updateConnection(merged)
                    Logger.d(TAG, "Merged connection into existing: ${connection.name}")
                } else {
                    database.connectionDao().insertConnection(connection)
                    Logger.d(TAG, "Added connection: ${connection.name}")
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to add connection: ${connection.name}", e)
            }
        }

        result.updated.forEach { connection ->
            try {
                // Same-UUID sync update — the common case once a connection has
                // synced once. Must go through mergeConnectionFields (not a raw
                // overwrite): connectionCount/lastConnected are per-device usage
                // stats, and blindly replacing the local row with the incoming
                // one reset them to the remote device's (often lower or zero)
                // values on every sync, silently dropping hosts out of the
                // Frequent tab's `connection_count > 0` filter.
                val existing = database.connectionDao().getConnectionById(connection.id)
                val merged = if (existing != null) mergeConnectionFields(existing, connection) else connection
                database.connectionDao().updateConnection(merged)
                count++
                Logger.d(TAG, "Updated connection: ${connection.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to update connection: ${connection.name}", e)
            }
        }

        result.deleted.forEach { connectionId ->
            try {
                database.connectionDao().deleteConnectionById(connectionId)
                // Clean up orphan soft-FK references left by this connection.
                database.monitorSlotDao().deleteByConnectionId(connectionId)
                database.hypervisorDao().clearLinkedConnectionId(connectionId)
                // Keep the Panes registry and any saved pane-group membership accurate.
                io.github.tabssh.storage.registry.ConnectableHostRegistry
                    .removeConnectionProfile(database, connectionId)
                count++
                Logger.d(TAG, "Deleted connection: $connectionId")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to delete connection: $connectionId", e)
            }
        }

        return count
    }

    /**
     * Apply keys
     */
    private suspend fun applyKeys(result: MergeResult<StoredKey>): Int {
        var count = 0

        result.added.forEach { key ->
            try {
                database.keyDao().upsertKey(key)
                count++
                Logger.d(TAG, "Added key: ${key.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to add key: ${key.name}", e)
            }
        }

        result.updated.forEach { key ->
            try {
                database.keyDao().updateKey(key)
                count++
                Logger.d(TAG, "Updated key: ${key.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to update key: ${key.name}", e)
            }
        }

        result.deleted.forEach { keyId ->
            try {
                database.keyDao().deleteKeyById(keyId)
                count++
                Logger.d(TAG, "Deleted key: $keyId")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to delete key: $keyId", e)
            }
        }

        return count
    }

    /**
     * Apply themes
     */
    private suspend fun applyThemes(result: MergeResult<ThemeDefinition>): Int {
        var count = 0

        result.added.forEach { theme ->
            try {
                database.themeDao().insertTheme(theme)
                count++
                Logger.d(TAG, "Added theme: ${theme.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to add theme: ${theme.name}", e)
            }
        }

        result.updated.forEach { theme ->
            try {
                database.themeDao().updateTheme(theme)
                count++
                Logger.d(TAG, "Updated theme: ${theme.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to update theme: ${theme.name}", e)
            }
        }

        result.deleted.forEach { themeId ->
            try {
                database.themeDao().deleteThemeById(themeId)
                count++
                Logger.d(TAG, "Deleted theme: $themeId")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to delete theme: $themeId", e)
            }
        }

        return count
    }

    /**
     * Apply host keys
     */
    private suspend fun applyHostKeys(result: MergeResult<HostKeyEntry>): Int {
        var count = 0

        result.added.forEach { hostKey ->
            try {
                database.hostKeyDao().insertHostKey(hostKey)
                count++
                Logger.d(TAG, "Added host key: ${hostKey.hostname}:${hostKey.port}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to add host key: ${hostKey.hostname}:${hostKey.port}", e)
            }
        }

        result.updated.forEach { hostKey ->
            try {
                database.hostKeyDao().updateHostKey(hostKey)
                count++
                Logger.d(TAG, "Updated host key: ${hostKey.hostname}:${hostKey.port}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to update host key: ${hostKey.hostname}:${hostKey.port}", e)
            }
        }

        result.deleted.forEach { hostKeyId ->
            try {
                database.hostKeyDao().deleteHostKeyById(hostKeyId)
                count++
                Logger.d(TAG, "Deleted host key: $hostKeyId")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rethrowIfDatabaseLocked(e)
                Logger.e(TAG, "Failed to delete host key: $hostKeyId", e)
            }
        }

        return count
    }

    /** Re-throw transient SQLite write contention so the enclosing sync transaction rolls back. */
    private fun rethrowIfDatabaseLocked(error: Exception) {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is SQLiteDatabaseLockedException ||
                cause.message?.contains("SQLITE_BUSY", ignoreCase = true) == true ||
                cause.message?.contains("database is locked", ignoreCase = true) == true
            ) {
                throw error
            }
            cause = cause.cause
        }
    }

    /**
     * Apply preferences from JsonElement map
     */
    private suspend fun applyPreferences(preferences: Map<String, JsonElement>): Int {
        var count = 0

        suspend fun applyCategory(
            category: String,
            wireName: String = category,
            apply: suspend (Map<String, Any>) -> Int
        ) {
            val payload = decodePreferenceCategory(category, preferences[wireName]) ?: return
            count += apply(payload.values)
            payload.defaultKeys.forEach { key ->
                preferenceManager.resetToDefault(key)
                count++
            }
        }

        try {
            applyCategory("general") { applyGeneralPreferences(it) }
            applyCategory("cluster") { applyClusterPreferences(it) }
            applyCategory("security") { applySecurityPreferences(it) }
            applyCategory("terminal") { applyTerminalPreferences(it) }
            applyCategory("ui") { applyUIPreferences(it) }
            applyCategory("connection") { applyConnectionPreferences(it) }
            applyCategory("keyboard") { applyKeyboardPreferences(it) }
            applyCategory("notifications") { applyNotificationPreferences(it) }
            applyCategory("monitoring") { applyMonitoringPreferences(it) }
            // Device-specific state (enabled flag, file URI, password) is intentionally excluded.
            applyCategory("sync") { applySyncPreferences(it) }
            applyCategory("multiplexer") { applyMultiplexerPreferences(it) }
            applyCategory("accessibility") { applyAccessibilityPreferences(it) }
            applyCategory("paste") { applyPastePreferences(it) }
            applyCategory("recording") { applyRecordingPreferences(it) }
            applyCategory("renewal") { applyRenewalPreferences(it) }
            applyCategory("audit") { applyAuditPreferences(it) }
            applyCategory("tasker") { applyTaskerPreferences(it) }
            applyCategory("logging") { applyLoggingPreferences(it) }
            applyCategory("containers") { applyContainerPreferences(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to apply preferences", e)
        }

        return count
    }

    private fun applySyncPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "frequency" -> preferenceManager.setSyncFrequency(
                        when (value) {
                            is String -> value
                            is Number -> value.toString()
                            else -> "hourly"
                        }
                    )

                    "wifiOnly" -> preferenceManager.setSyncWifiOnly(value as Boolean)

                    "onChangeEnabled" -> preferenceManager.setSyncOnChangeEnabled(value as Boolean)

                    "syncConnections" -> preferenceManager.setSyncConnectionsEnabled(value as Boolean)

                    "syncKeys" -> preferenceManager.setSyncKeysEnabled(value as Boolean)

                    "syncIdentities" -> preferenceManager.setSyncIdentitiesEnabled(value as Boolean)

                    "syncSnippets" -> preferenceManager.setSyncSnippetsEnabled(value as Boolean)

                    "syncSettings" -> preferenceManager.setSyncSettingsEnabled(value as Boolean)

                    "syncThemes" -> preferenceManager.setSyncThemesEnabled(value as Boolean)

                    "syncHostKeys" -> preferenceManager.setSyncHostKeysEnabled(value as Boolean)

                    "syncGroups" -> preferenceManager.setSyncGroupsEnabled(value as Boolean)

                    "syncWorkspaces" -> preferenceManager.setSyncWorkspacesEnabled(value as Boolean)

                    "syncMacros" -> preferenceManager.setSyncMacrosEnabled(value as Boolean)

                    "syncMonitorSlots" -> preferenceManager.setSyncMonitorSlotsEnabled(value as Boolean)

                    "syncHypervisors" -> preferenceManager.setSyncHypervisorsEnabled(value as Boolean)

                    "syncHypervisorAccounts" -> preferenceManager.setSyncHypervisorAccountsEnabled(value as Boolean)

                    "syncVncHosts" -> preferenceManager.setSyncVncHostsEnabled(value as Boolean)

                    "syncVncIdentities" -> preferenceManager.setSyncVncIdentitiesEnabled(value as Boolean)

                    "syncCloudAccounts" -> preferenceManager.setSyncCloudAccountsEnabled(value as Boolean)

                    "syncCertificates" -> preferenceManager.setSyncCertificatesEnabled(value as Boolean)

                    "syncDashboard" -> preferenceManager.setSyncDashboardEnabled(value as Boolean)

                    "syncPortForwards" -> preferenceManager.setSyncPortForwardsEnabled(value as Boolean)

                    "syncNetworkRoutes" -> preferenceManager.setSyncNetworkRoutesEnabled(value as Boolean)

                    "syncPaneGroups" -> preferenceManager.setSyncPaneGroupsEnabled(value as Boolean)

                    "syncContainers" -> preferenceManager.setSyncContainersEnabled(value as Boolean)

                    "syncTelnetHosts" -> preferenceManager.setSyncTelnetHostsEnabled(value as Boolean)

                    "syncDomains" -> preferenceManager.setSyncDomainsEnabled(value as Boolean)

                    "syncVpsHosts" -> preferenceManager.setSyncVpsHostsEnabled(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply sync preference: $key", e)
            }
        }
        return count
    }

    private fun applyClusterPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "maxConcurrent" -> preferenceManager.setClusterMaxConcurrent((value as Number).toInt())
                    "timeoutMs" -> preferenceManager.setClusterTimeoutMs((value as Number).toLong())
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply cluster preference: $key", e)
            }
        }
        return count
    }

    private fun applyMultiplexerPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        try {
            val defaultPrefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
            prefs.forEach { (key, value) ->
                try {
                    when (key) {
                        "gestureType" -> defaultPrefs.edit()
                            .putString(
                                "mux.type",
                                when (value) {
                                    is String -> value
                                    is Number -> value.toString()
                                    else -> "tmux"
                                }
                            ).apply()

                        "prefixTmux" -> preferenceManager.setMultiplexerPrefix(
                            "tmux",
                            when (value) {
                                is String -> value
                                is Number -> value.toString()
                                else -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_TMUX
                            }
                        )

                        "prefixScreen" -> preferenceManager.setMultiplexerPrefix(
                            "screen",
                            when (value) {
                                is String -> value
                                is Number -> value.toString()
                                else -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_SCREEN
                            }
                        )

                        "prefixZellij" -> preferenceManager.setMultiplexerPrefix(
                            "zellij",
                            when (value) {
                                is String -> value
                                is Number -> value.toString()
                                else -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_ZELLIJ
                            }
                        )

                        "prefixHerdr" -> preferenceManager.setMultiplexerPrefix(
                            "herdr",
                            when (value) {
                                is String -> value
                                is Number -> value.toString()
                                else -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_HERDR
                            }
                        )
                    }
                    count++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Failed to apply multiplexer preference: $key", e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to apply multiplexer preferences", e)
        }
        return count
    }

    private fun applyAccessibilityPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "highContrast" -> preferenceManager.setHighContrastMode(value as Boolean)
                    "largeTouchTargets" -> preferenceManager.setLargeTouchTargets(value as Boolean)
                    "screenReader" -> preferenceManager.setScreenReaderEnabled(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply accessibility preference: $key", e)
            }
        }
        return count
    }

    private fun applyPastePreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "service" -> preferenceManager.setPasteService(value as String)
                    "microbinUrl" -> preferenceManager.setPasteMicrobinUrl(value as String)
                    "lenpasteUrl" -> preferenceManager.setPasteLenpasteUrl(value as String)
                    "stikkedUrl" -> preferenceManager.setPasteStikkedUrl(value as String)
                    "pastebinUrl" -> preferenceManager.setPastebinUrl(value as String)
                    "autoUrl" -> preferenceManager.setPasteUrl("auto", value as String)
                    "cairnbinUrl" -> preferenceManager.setPasteUrl("cairnbin", value as String)
                    "hastebinUrl" -> preferenceManager.setPasteUrl("hastebin", value as String)
                    "dpasteUrl" -> preferenceManager.setPasteUrl("dpaste", value as String)
                    "nullpointerUrl" -> preferenceManager.setPasteUrl("nullpointer", value as String)
                    "termbinUrl" -> preferenceManager.setPasteUrl("termbin", value as String)
                    "fallbackUrl" -> preferenceManager.setPasteFallbackUrl(value as String)
                    "pastebinApiKey" -> preferenceManager.setPastebinApiKey(value as String)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply paste preference: $key", e)
            }
        }
        return count
    }

    private fun applyRecordingPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "asciinemaServerUrl" -> preferenceManager.setAsciinemaServerUrl(value as String)
                    "autoTranscript" -> preferenceManager.setAutoRecordSessions(value as Boolean)
                    "includeCast" -> preferenceManager.setVideoRecordingIncludeCastByDefault(value as Boolean)
                    "videoQuality" -> preferenceManager.setVideoRecordingQuality(value as String)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply recording preference: $key", e)
            }
        }
        return count
    }

    private fun applyRenewalPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                if (key == "remindersEnabled") {
                    preferenceManager.setRenewalRemindersEnabled(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply renewal preference: $key", e)
            }
        }
        return count
    }

    private fun applyAuditPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "enabled" -> preferenceManager.setAuditLogEnabled(value as Boolean)
                    "maxSizeMb" -> preferenceManager.setAuditLogMaxSizeMb((value as Number).toInt())
                    "maxAgeDays" -> preferenceManager.setAuditLogMaxAgeDays((value as Number).toInt())
                    "logCommands" -> preferenceManager.setAuditLogCommandsEnabled(value as Boolean)
                    "logOutput" -> preferenceManager.setAuditLogOutputEnabled(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply audit preference: $key", e)
            }
        }
        return count
    }

    private fun applyTaskerPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "enabled" -> preferenceManager.setTaskerEnabled(value as Boolean)

                    "requireUnlock" -> preferenceManager.setTaskerRequireUnlockEnabled(value as Boolean)

                    "includeOutput" -> preferenceManager.setTaskerIncludeOutputEnabled(value as Boolean)

                    "logEvents" -> preferenceManager.setTaskerLogEventsEnabled(value as Boolean)

                    "commandTimeoutMs" -> preferenceManager.setTaskerCommandTimeoutMs((value as Number).toInt())

                    "allowedConnections" -> {
                        // Newline-joined on the wire; empty means "all allowed".
                        val raw = value as? String ?: ""
                        preferenceManager.setTaskerAllowedConnections(
                            raw.split("\n").filter { it.isNotEmpty() }.toSet()
                        )
                    }
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply tasker preference: $key", e)
            }
        }
        return count
    }

    private fun applyLoggingPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "debugLogging" -> preferenceManager.setDebugLoggingEnabled(value as Boolean)
                    "debugLogLevel" -> preferenceManager.setDebugLogLevel(value as String)
                    "logKeystrokeBytes" -> preferenceManager.setLogKeystrokeBytesEnabled(value as Boolean)
                    "hostLogging" -> preferenceManager.setHostLoggingEnabled(value as Boolean)
                    "hostLogMaxSizeMb" -> preferenceManager.setHostLogMaxSizeMb((value as Number).toInt())
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply logging preference: $key", e)
            }
        }
        return count
    }

    private fun applyContainerPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "updateCheckEnabled" -> preferenceManager.setContainerUpdateCheckEnabled(value as Boolean)

                    "updateAutoApply" -> preferenceManager.setContainerAutoApplyEnabled(value as Boolean)

                    "updateIntervalHours" -> preferenceManager.setContainerUpdateIntervalHours(
                        (value as Number).toInt()
                    )
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply docker preference: $key", e)
            }
        }
        return count
    }

    /**
     * Convert JsonObject to Map<String, Any>
     */
    private fun JsonObject.toAnyMap(): Map<String, Any> = this.mapValues { (_, value) ->
        when (value) {
            is JsonPrimitive -> {
                value.booleanOrNull ?: value.intOrNull ?: value.doubleOrNull ?: value.content
            }

            is JsonObject -> value.toAnyMap()

            else -> value.toString()
        }
    }

    private fun applyGeneralPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "startupBehavior" -> preferenceManager.setStartupBehavior(value as String)
                    "language" -> preferenceManager.setLanguage(value as String)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply general preference: $key", e)
            }
        }
        return count
    }

    private fun applySecurityPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "passwordStorageLevel" -> {
                        val level = when (value) {
                            is Number -> value.toString()
                            is String -> value
                            else -> "encrypted"
                        }
                        preferenceManager.setPasswordStorageLevel(level)
                    }

                    "requireBiometric" -> preferenceManager.setRequireBiometricForSensitive(value as Boolean)

                    "strictHostKeyChecking" -> preferenceManager.setStrictHostKeyChecking(value as Boolean)

                    "clearClipboardTimeout" -> {
                        val timeout = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 60
                        }
                        preferenceManager.setClearClipboardTimeout(timeout)
                    }

                    "autoLockEnabled" -> preferenceManager.setAutoLockOnBackground(value as Boolean)

                    "lockTimeout" -> {
                        val timeout = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 300
                        }
                        preferenceManager.setAutoLockTimeout(timeout)
                    }

                    // "passwordTTLHours" from older peers falls through this when unmatched
                    // and is deliberately ignored: no TTL (AI.md PART 5, Storage levels)
                    "preventScreenshots" -> if (!prefs.containsKey("screenshotMode")) preferenceManager.setPreventScreenshots(value as Boolean)

                    "screenshotMode" -> preferenceManager.setScreenshotMode(value as String)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply security preference: $key", e)
            }
        }
        return count
    }

    private suspend fun applyTerminalPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    // Route through ThemeManager.applyTheme() rather than writing
                    // the preference directly — a direct write leaves the running
                    // app's _currentTheme StateFlow (and any UI observing it)
                    // stale until the next process restart.
                    "theme" -> {
                        val themeId = value as String
                        val activeApp = app
                        if (themeId == preferenceManager.getTheme()) {
                            // Reapplying it on every sync reloads the theme for nothing
                        } else if (activeApp != null) {
                            activeApp.themeManager.applyTheme(themeId)
                        } else {
                            preferenceManager.setTheme(themeId)
                        }
                    }

                    "fontSize" -> {
                        val size = when (value) {
                            is Number -> value.toFloat()
                            is String -> value.toFloat()
                            else -> 14f
                        }
                        preferenceManager.setFontSize(size)
                    }

                    "fontFamily" -> preferenceManager.setFontFamily(value as String)

                    "cursorStyle" -> preferenceManager.setCursorStyle(value as String)

                    "cursorBlink" -> preferenceManager.setCursorBlinkEnabled(value as Boolean)

                    "scrollbackLines" -> {
                        val lines = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 1000
                        }
                        preferenceManager.setScrollbackLines(lines)
                    }

                    "terminalBell" -> preferenceManager.setBellNotificationEnabled(value as Boolean)

                    "lineSpacing" -> {
                        val spacing = when (value) {
                            is Number -> value.toFloat()
                            is String -> value.toFloat()
                            else -> 1.2f
                        }
                        preferenceManager.setLineSpacing(spacing)
                    }

                    "reverseScroll" -> preferenceManager.setReverseScrollDirection(value as Boolean)

                    "bellVibrate" -> preferenceManager.setBellVibrate(value as Boolean)

                    "bellVisual" -> preferenceManager.setBellVisual(value as Boolean)

                    "wordWrap" -> preferenceManager.setWordWrap(value as Boolean)

                    "copyOnSelect" -> preferenceManager.setCopyOnSelect(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply terminal preference: $key", e)
            }
        }
        return count
    }

    private fun applyUIPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "maxTabs" -> {
                        val tabs = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 10
                        }
                        preferenceManager.setMaxTabs(tabs)
                    }

                    "confirmTabClose" -> preferenceManager.setConfirmTabClose(value as Boolean)

                    "appTheme" -> preferenceManager.setAppTheme(value as String)

                    "dynamicColors" -> preferenceManager.setDynamicColors(value as Boolean)

                    "fullscreenMode" -> preferenceManager.setFullscreenMode(value as Boolean)

                    "keepScreenOn" -> preferenceManager.setKeepScreenOn(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply UI preference: $key", e)
            }
        }
        return count
    }

    private fun applyConnectionPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "defaultUsername" -> preferenceManager.setDefaultUsername(value as String)

                    "defaultPort" -> {
                        val port = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 22
                        }
                        preferenceManager.setDefaultPort(port)
                    }

                    "connectTimeout" -> {
                        val timeout = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 15
                        }
                        preferenceManager.setConnectTimeout(timeout)
                    }

                    "autoReconnect" -> preferenceManager.setAutoReconnect(value as Boolean)

                    "compression" -> preferenceManager.setCompressionEnabled(value as Boolean)

                    "serverAliveIntervalSec" -> {
                        val sec = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toInt()
                            else -> 60
                        }
                        preferenceManager.setServerAliveIntervalSec(sec)
                    }

                    "x11ForwardingDefault" -> preferenceManager.setX11ForwardingDefault(value as Boolean)

                    "agentForwardingDefault" -> preferenceManager.setAgentForwardingDefault(value as Boolean)

                    "fileOpenSizeLimitMb" -> preferenceManager.setFileOpenSizeLimitMb((value as Number).toInt())

                    // Empty string means "no default route".
                    "defaultRouteId" -> preferenceManager.setDefaultRouteId(
                        (value as? String)?.takeIf { it.isNotBlank() }
                    )

                    "portKnockDefault" -> preferenceManager.setPortKnockEnabledDefault(value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply connection preference: $key", e)
            }
        }
        return count
    }

    private fun applyKeyboardPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "rowCount" -> {
                        val rows = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toIntOrNull() ?: return@forEach
                            else -> return@forEach
                        }
                        preferenceManager.setKeyboardRowCount(rows)
                    }

                    "layoutVersion" -> {
                        val version = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toIntOrNull() ?: return@forEach
                            else -> return@forEach
                        }
                        preferenceManager.setKeyboardLayoutVersion(version)
                    }

                    "layoutCustomized" -> preferenceManager.setKeyboardLayoutCustomized(value as Boolean)

                    "layoutJson" -> preferenceManager.setKeyboardLayoutJson(value as String)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply keyboard preference: $key", e)
            }
        }
        return count
    }

    private fun applyNotificationPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        val defaultPrefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        val editor = defaultPrefs.edit()
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "notifications_enabled",
                    "show_connection_notifications",
                    "show_error_notifications",
                    "show_file_transfer_notifications",
                    "notification_vibrate" -> editor.putBoolean(io.github.tabssh.storage.preferences.SyncPreferenceKeys.current(key), value as Boolean)
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply notification preference: $key", e)
            }
        }
        editor.apply()
        return count
    }

    private fun applyMonitoringPreferences(prefs: Map<String, Any>): Int {
        var count = 0
        val defaultPrefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        val editor = defaultPrefs.edit()
        prefs.forEach { (key, value) ->
            try {
                when (key) {
                    "monitoring_enabled",
                    "monitoring_notifications_enabled",
                    "monitoring_run_in_battery_saver",
                    "monitoring_notify_down",
                    "monitoring_notify_recovery" -> editor.putBoolean(io.github.tabssh.storage.preferences.SyncPreferenceKeys.current(key), value as Boolean)

                    // ListPreference value — stored as String, but toAnyMap() may have
                    // parsed a numeric string like "60" as Int. Coerce back to String.
                    "monitoring_alert_cooldown_minutes" -> editor.putString(
                        io.github.tabssh.storage.preferences.SyncPreferenceKeys.current(key),
                        when (value) {
                            is String -> value
                            is Number -> value.toInt().toString()
                            else -> "60"
                        }
                    )

                    // SeekBarPreference values — must be stored as Int to avoid
                    // ClassCastException when the Preference UI inflates.
                    "monitoring_default_cpu_threshold",
                    "monitoring_default_memory_threshold",
                    "monitoring_default_disk_threshold" -> {
                        val intVal = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toIntOrNull() ?: 0
                            else -> 0
                        }
                        editor.putInt(io.github.tabssh.storage.preferences.SyncPreferenceKeys.current(key), intVal)
                    }
                }
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply monitoring preference: $key", e)
            }
        }
        editor.apply()
        return count
    }

    /**
     * Merge named SharedPreferences files from a peer. Only the files the
     * collector is allowed to send are accepted — an unexpected file name in
     * the payload must never be able to write into an arbitrary preference
     * store on this device.
     */
    private fun applyNamedPreferenceFiles(files: Map<String, Map<String, JsonObject>>): Int {
        var applied = 0
        files.forEach { (name, values) ->
            if (name !in SyncDataCollector.NAMED_PREF_FILES) {
                Logger.w(TAG, "Ignoring unexpected SharedPreferences file in sync payload: $name")
                return@forEach
            }
            try {
                val sp = io.github.tabssh.storage.preferences.NamedPreferences.open(context, name)
                val editor = sp.edit()
                values.forEach { (k, v) -> if (SharedPrefsCodec.decodeInto(editor, k, v)) applied++ }
                editor.apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to apply SharedPreferences file $name: ${e.message}")
            }
        }
        if (applied > 0) Logger.d(TAG, "Applied $applied named SharedPreferences keys")
        return applied
    }

    /**
     * Write dashboard groups/host-membership keys into the `multi_host_dashboard`
     * SharedPreferences file.  Existing keys are overwritten (last-write-wins,
     * matching the behaviour of every other sync entity).  Returns the count of
     * keys written.
     */
    private fun applyDashboardConfig(config: Map<String, JsonObject>, forceSelectedRemote: Boolean): Int {
        return try {
            val sp = io.github.tabssh.storage.preferences.NamedPreferences.open(context, "multi_host_dashboard")
            // The newer edit wins. A copy older than the local dashboard (hosts just added here, not yet
            // uploaded) must not overwrite it; the local one goes up on this sync instead.
            val remoteAt = ((config["dash_modified_at"] as? JsonObject)?.get("v") as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toLongOrNull() ?: 0L
            val localAt = try {
                sp.getLong("dash_modified_at", 0L)
            } catch (_: ClassCastException) {
                0L
            }
            if (!forceSelectedRemote && localAt > remoteAt) {
                Logger.d(TAG, "Kept the local dashboard config (edited after the remote copy)")
                return 0
            }
            val editor = sp.edit()
            var applied = 0
            config.forEach { (k, v) -> if (SharedPrefsCodec.decodeInto(editor, k, v)) applied++ }
            editor.apply()
            Logger.d(TAG, "Applied $applied dashboard config keys")
            applied
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to apply dashboard config: ${e.message}")
            0
        }
    }

    /**
     * Merge an incoming connection into an existing local row when the pair
     * matches by (host, port, username). Rules:
     *   - keep the local UUID (`id`) so foreign references stay intact
     *   - take max of `connectionCount` — summing is not idempotent across
     *     repeated syncs between the same two devices (each pass would
     *     re-add counts already folded in by the previous pass, doubling
     *     the total every cycle and running away toward billions over
     *     time); max() converges once both sides have seen the higher count
     *   - take max of `lastConnected`, `lastSyncedAt`, `syncVersion`, `modifiedAt`
     *   - for every other user-visible field, prefer whichever side has the
     *     newer `modifiedAt` (last-write-wins, matching MergeEngine semantics)
     */
    private fun mergeConnectionFields(local: ConnectionProfile, remote: ConnectionProfile): ConnectionProfile {
        val remoteNewer = remote.modifiedAt > local.modifiedAt
        val winner = if (remoteNewer) remote else local
        return winner.copy(
            id = local.id,
            host = local.host,
            port = local.port,
            username = local.username,
            connectionCount = maxOf(local.connectionCount, remote.connectionCount),
            lastConnected = maxOf(local.lastConnected, remote.lastConnected),
            lastSyncedAt = maxOf(local.lastSyncedAt, remote.lastSyncedAt),
            syncVersion = maxOf(local.syncVersion, remote.syncVersion),
            modifiedAt = maxOf(local.modifiedAt, remote.modifiedAt),
            createdAt = minOf(local.createdAt, remote.createdAt)
        )
    }

    /**
     * Merge two ConnectionGroup rows that matched by (name, parent_id).
     * Local UUID survives; sortOrder/isCollapsed/icon/color follow the
     * newer `modifiedAt`. createdAt keeps the earlier value.
     */
    private fun mergeGroupFields(local: ConnectionGroup, remote: ConnectionGroup): ConnectionGroup {
        val remoteNewer = remote.modifiedAt > local.modifiedAt
        val winner = if (remoteNewer) remote else local
        return winner.copy(
            id = local.id,
            name = local.name,
            parentId = local.parentId,
            createdAt = minOf(local.createdAt, remote.createdAt),
            modifiedAt = maxOf(local.modifiedAt, remote.modifiedAt),
            lastSyncedAt = maxOf(local.lastSyncedAt, remote.lastSyncedAt),
            syncVersion = maxOf(local.syncVersion, remote.syncVersion)
        )
    }

    /**
     * One-time in-place cleanup of any duplicate connection rows already
     * present in the local DB from a pre-fix sync sweep. Groups rows by
     * (lower(host), port, lower(username)), keeps the row with the smallest
     * `createdAt` (earliest survivor — its UUID is what foreign refs likely
     * point at), aggregates counters into it, deletes the others.
     *
     * Returns the number of rows removed. Called at the top of every
     * applyAll() — cheap when there are no duplicates, self-healing when
     * the user hasn't opened a sync sweep since the pre-fix corruption.
     */
    private suspend fun collapseExistingDuplicateConnections(): Int {
        var removed = 0
        val all = database.connectionDao().getAllConnectionsList()
        val groups = all.groupBy { Triple(it.host.trim().lowercase(), it.port, it.username.trim().lowercase()) }
        database.withTransaction {
            groups.values.forEach { rows ->
                if (rows.size <= 1) return@forEach
                val survivor = rows.minByOrNull { it.createdAt } ?: rows.first()
                val duplicates = rows.filter { it.id != survivor.id }
                var merged = survivor
                duplicates.forEach { dup -> merged = mergeConnectionFields(merged, dup) }
                if (merged != survivor) database.connectionDao().updateConnection(merged)
                duplicates.forEach { dup ->
                    database.connectionDao().deleteConnectionById(dup.id)
                    // Keep the Panes registry and any saved pane-group membership accurate.
                    io.github.tabssh.storage.registry.ConnectableHostRegistry
                        .removeConnectionProfile(database, dup.id)
                    removed++
                }
            }
        }
        return removed
    }

    /**
     * Same shape as [collapseExistingDuplicateConnections] but for
     * ConnectionGroup, keyed on (lower(trim(name)), parent_id). Before
     * deleting a duplicate group we repoint any connections whose
     * `group_id` points at that duplicate UUID over to the survivor's
     * UUID so no connection ends up orphaned.
     */
    private suspend fun collapseExistingDuplicateGroups(): Int {
        var removed = 0
        val all = database.connectionGroupDao().getAllGroupsList()
        val groups = all.groupBy { it.name.trim().lowercase() to (it.parentId ?: "") }
        database.withTransaction {
            groups.values.forEach { rows ->
                if (rows.size <= 1) return@forEach
                val survivor = rows.minByOrNull { it.createdAt } ?: rows.first()
                val duplicates = rows.filter { it.id != survivor.id }
                var merged = survivor
                duplicates.forEach { dup -> merged = mergeGroupFields(merged, dup) }
                if (merged != survivor) database.connectionGroupDao().updateGroup(merged)
                duplicates.forEach { dup ->
                    database.connectionGroupDao().repointConnectionsToGroup(dup.id, survivor.id)
                    database.connectionGroupDao().deleteGroupById(dup.id)
                    removed++
                }
            }
        }
        return removed
    }

    /**
     * Import single connection
     */
    suspend fun importConnection(connection: ConnectionProfile, strategy: MergeStrategy): Boolean = try {
        when (strategy) {
            MergeStrategy.KEEP_LOCAL -> false

            MergeStrategy.KEEP_REMOTE, MergeStrategy.MERGE -> {
                database.connectionDao().insertConnection(connection)
                Logger.d(TAG, "Imported connection: ${connection.name}")
                true
            }

            MergeStrategy.KEEP_BOTH -> {
                val newConnection = connection.copy(id = java.util.UUID.randomUUID().toString())
                database.connectionDao().insertConnection(newConnection)
                Logger.d(TAG, "Imported duplicate connection: ${newConnection.name}")
                true
            }

            MergeStrategy.SKIP -> false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to import connection", e)
        false
    }

    /**
     * Import single key
     */
    suspend fun importKey(key: StoredKey, strategy: MergeStrategy): Boolean = try {
        when (strategy) {
            MergeStrategy.KEEP_LOCAL -> false

            MergeStrategy.KEEP_REMOTE, MergeStrategy.MERGE -> {
                database.keyDao().insertKey(key)
                Logger.d(TAG, "Imported key: ${key.name}")
                true
            }

            MergeStrategy.KEEP_BOTH -> {
                val newKey = key.copy(keyId = java.util.UUID.randomUUID().toString())
                database.keyDao().insertKey(newKey)
                Logger.d(TAG, "Imported duplicate key: ${newKey.name}")
                true
            }

            MergeStrategy.SKIP -> false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to import key", e)
        false
    }
}

/**
 * Result of apply operation
 */
sealed class ApplyResult {
    data class Success(val appliedCount: Int) : ApplyResult()
    data class Error(val message: String) : ApplyResult()
}
