package io.github.tabssh.backup.import

import android.content.Context
import androidx.room.withTransaction
import io.github.tabssh.R
import io.github.tabssh.backup.export.BackupExporter
import io.github.tabssh.crypto.keys.KeyStorage
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.AuditLogEntry
import io.github.tabssh.storage.database.entities.CloudAccount
import io.github.tabssh.storage.database.entities.ComposeStack
import io.github.tabssh.storage.database.entities.ConnectionGroup
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.storage.database.entities.Domain
import io.github.tabssh.storage.database.entities.HostKeyEntry
import io.github.tabssh.storage.database.entities.HypervisorAccount
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.Identity
import io.github.tabssh.storage.database.entities.Macro
import io.github.tabssh.storage.database.entities.MonitorSlot
import io.github.tabssh.storage.database.entities.NetworkRoute
import io.github.tabssh.storage.database.entities.PaneGroup
import io.github.tabssh.storage.database.entities.PortForward
import io.github.tabssh.storage.database.entities.RegistryCredential
import io.github.tabssh.storage.database.entities.SingleContainerConfig
import io.github.tabssh.storage.database.entities.Snippet
import io.github.tabssh.storage.database.entities.StoredKey
import io.github.tabssh.storage.database.entities.TabSession
import io.github.tabssh.storage.database.entities.TelnetHost
import io.github.tabssh.storage.database.entities.ThemeDefinition
import io.github.tabssh.storage.database.entities.TrustedCertificate
import io.github.tabssh.storage.database.entities.VncHost
import io.github.tabssh.storage.database.entities.VncIdentity
import io.github.tabssh.storage.database.entities.VpsHost
import io.github.tabssh.storage.database.entities.Workspace
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.utils.localized
import io.github.tabssh.utils.localizedQuantity
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject

/**
 * Handles importing data from backup.
 *
 * Reads the entity-serialised name→JSON map emitted by [BackupExporter]. The
 * archive container (current ZIP or legacy single-JSON) is unpacked upstream
 * by [io.github.tabssh.backup.BackupManager]; unsupported formats never reach
 * this class.
 */
class BackupImporter(
    private val context: Context,
    private val database: TabSSHDatabase,
    private val preferenceManager: PreferenceManager,
    private val securePasswordManager: SecurePasswordManager? = null,
    private val keyStorage: KeyStorage? = null
) {

    companion object {
        private const val TAG = "BackupImporter"

        /**
         * Read-only fallback: a backup taken by the development build, before the
         * container feature was made engine-agnostic, names the container-host
         * table `docker_hosts.json`. Import still accepts that entry and restores
         * it into container_hosts; export only ever writes the new name.
         */
        private const val LEGACY_FILE_DOCKER_HOSTS = "docker_hosts.json"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Per-table restored counts plus every per-item failure encountered on the way. */
    data class RestoreOutcome(
        val restoredItems: Map<String, Int>,
        val errors: List<String>
    )

    // Per-item failures collected during a restore run so the caller can report
    // a qualified result instead of an unconditional success.
    private val restoreErrors = mutableListOf<String>()
    private val legacyIdentityPasswords = linkedMapOf<String, String>()

    /**
     * Restore everything present in [backupData]. Returns a per-table count of
     * rows inserted (skipping rows that already exist when [overwriteExisting]
     * is false) together with any per-item failures.
     *
     * All database work — including the table clearing [replaceMode] performs —
     * runs inside a single Room transaction, so a failure mid-restore rolls the
     * database back instead of leaving it wiped or half-populated.
     *
     * @param replaceMode true snapshot restore: every entity table present in
     *   [backupData] is cleared first (see [clearTablesForReplace]), so the
     *   restored rows are all that remain — no leftover local-only rows
     *   survive. Forces overwrite-on-conflict semantics for every table since
     *   the table is empty going in. Tables absent from the backup are left
     *   untouched either way.
     */
    suspend fun restoreBackupData(
        backupData: Map<String, String>,
        overwriteExisting: Boolean,
        replaceMode: Boolean = false
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        val out = mutableMapOf<String, Int>()
        restoreErrors.clear()
        legacyIdentityPasswords.clear()
        val effectiveOverwrite = overwriteExisting || replaceMode

        // One transaction around the wipe and every row insert: a failure
        // mid-restore rolls the database back instead of leaving it wiped or
        // half-populated by replace mode's delete-then-insert sequence.
        database.withTransaction {
            // Legacy archives carry connections but no audit_log/tab_sessions
            // section, so those tables are never cleared directly — but
            // deleteAllConnections CASCADEs their rows away anyway. Snapshot
            // them first and re-insert (after restore) the rows whose parent
            // connection/VNC host exists again, instead of silently losing them.
            val preserveAuditLog = replaceMode &&
                backupData.containsKey(BackupExporter.FILE_CONNECTIONS) &&
                !backupData.containsKey(BackupExporter.FILE_AUDIT_LOG)
            val preserveTabSessions = replaceMode &&
                (
                    backupData.containsKey(BackupExporter.FILE_CONNECTIONS) ||
                        backupData.containsKey(BackupExporter.FILE_VNC_HOSTS)
                    ) &&
                !backupData.containsKey(BackupExporter.FILE_TAB_SESSIONS)
            val savedAuditLog =
                if (preserveAuditLog) database.auditLogDao().getByTimeRange(0, Long.MAX_VALUE) else emptyList()
            val savedTabSessions =
                if (preserveTabSessions) database.tabSessionDao().getAllTabs() else emptyList()

            if (replaceMode) clearTablesForReplace(backupData)
            restoreDatabaseTables(backupData, effectiveOverwrite, out)

            for (entry in savedAuditLog) {
                if (database.auditLogDao().getById(entry.id) == null &&
                    database.connectionDao().getConnectionById(entry.connectionId) != null
                ) {
                    database.auditLogDao().insert(entry)
                }
            }
            for (session in savedTabSessions) {
                val parentExists =
                    (
                        session.connectionId != null &&
                            database.connectionDao().getConnectionById(session.connectionId) != null
                        ) ||
                        (session.vncHostId != null && database.vncHostDao().getById(session.vncHostId) != null)
                if (parentExists && database.tabSessionDao().getSessionByTabId(session.tabId) == null) {
                    database.tabSessionDao().insertSession(session)
                }
            }
        }

        // Preference files and Keystore secrets live outside the database, so
        // they are applied only after the transaction has committed — secrets
        // last so every row they reference already exists.
        if (replaceMode) clearSharedPreferencesForReplace(backupData)
        backupData[BackupExporter.FILE_PREFERENCES]?.let {
            restorePreferences(it)
            out["preferences"] = 1
            Logger.d(TAG, "Restored preferences")
        } ?: Logger.d(TAG, "Skipping preferences — not in backup")
        backupData[BackupExporter.FILE_DASHBOARD]?.let {
            val n = restoreDashboardConfig(it, effectiveOverwrite)
            out["dashboard_config"] = n
            Logger.d(TAG, "Restored $n dashboard config keys")
        } ?: Logger.d(TAG, "Skipping dashboard config — not in backup (pre-v4)")
        backupData[BackupExporter.FILE_PREFS_TABSSH]?.let {
            val n = restoreSharedPrefs("TabSSH", it, effectiveOverwrite)
            out["prefs_tabssh"] = n
            Logger.d(TAG, "Restored $n TabSSH prefs keys")
        } ?: Logger.d(TAG, "Skipping TabSSH prefs — not in backup")
        backupData[BackupExporter.FILE_PREFS_CLUSTER_COMMANDS]?.let {
            val n = restoreSharedPrefs("cluster_commands", it, effectiveOverwrite)
            out["prefs_cluster_commands"] = n
            Logger.d(TAG, "Restored $n cluster_commands prefs keys")
        } ?: Logger.d(TAG, "Skipping cluster_commands prefs — not in backup")
        backupData[BackupExporter.FILE_PREFS_SNIPPET_VAR_RECALL]?.let {
            val n = restoreSharedPrefs("snippet_var_recall", it, effectiveOverwrite)
            out["prefs_snippet_var_recall"] = n
            Logger.d(TAG, "Restored $n snippet_var_recall prefs keys")
        } ?: Logger.d(TAG, "Skipping snippet_var_recall prefs — not in backup")

        // Old backup versions serialized identity passwords inline in the row.
        // Move those values to Keystore before the portable secret section so
        // the explicit secret section remains authoritative when both exist.
        var failedLegacyIdentityPasswords = 0
        legacyIdentityPasswords.forEach { (alias, value) ->
            if (!restorePassword(alias, value, effectiveOverwrite)) failedLegacyIdentityPasswords++
        }
        if (failedLegacyIdentityPasswords > 0) {
            restoreErrors.add(
                context.localizedQuantity(
                    R.plurals.restore_passwords_failed,
                    failedLegacyIdentityPasswords,
                    failedLegacyIdentityPasswords
                )
            )
        }

        // Secrets must be restored AFTER entity rows so all IDs are present.
        backupData[BackupExporter.FILE_SECRETS]?.let {
            restoreSecrets(it, effectiveOverwrite)
            out["secrets"] = 1
            Logger.d(TAG, "Restored credentials from secrets file")
        } ?: Logger.d(TAG, "Skipping secrets — not in backup (pre-v3 or unencrypted backup)")

        RestoreOutcome(out.toMap(), restoreErrors.toList())
    }

    /** Every Room-table restore, in dependency order. Runs inside the restore transaction. */
    private suspend fun restoreDatabaseTables(
        backupData: Map<String, String>,
        effectiveOverwrite: Boolean,
        out: MutableMap<String, Int>
    ) {
        suspend fun <R> table(
            key: String,
            label: String,
            doRestore: suspend (String) -> R,
            onResult: (R) -> Unit
        ) {
            val data = backupData[key]
            if (data == null) {
                Logger.d(TAG, "Skipping $label — not in backup")
            } else {
                val result = doRestore(data)
                onResult(result)
            }
        }

        table(
            BackupExporter.FILE_CONNECTIONS,
            "connections",
            { restoreConnections(it, effectiveOverwrite) }
        ) {
            out["connections"] = it
            Logger.d(TAG, "Restored $it connections")
        }
        table(
            BackupExporter.FILE_KEYS,
            "keys",
            { restoreKeys(it, effectiveOverwrite) }
        ) {
            out["keys"] = it
            Logger.d(TAG, "Restored $it keys")
        }
        table(
            BackupExporter.FILE_THEMES,
            "themes",
            { restoreThemes(it, effectiveOverwrite) }
        ) {
            out["themes"] = it
            Logger.d(TAG, "Restored $it themes")
        }
        table(
            BackupExporter.FILE_CERTIFICATES,
            "certificates",
            { restoreCertificates(it, effectiveOverwrite) }
        ) {
            out["certificates"] = it
            Logger.d(TAG, "Restored $it certificates")
        }
        table(
            BackupExporter.FILE_HOST_KEYS,
            "host_keys",
            { restoreHostKeys(it, effectiveOverwrite) }
        ) {
            out["host_keys"] = it
            Logger.d(TAG, "Restored $it host keys")
        }
        table(
            BackupExporter.FILE_IDENTITIES,
            "identities",
            { restoreIdentities(it, effectiveOverwrite) }
        ) {
            out["identities"] = it
            Logger.d(TAG, "Restored $it identities")
        }
        table(
            BackupExporter.FILE_GROUPS,
            "connection_groups",
            { restoreGroups(it, effectiveOverwrite) }
        ) {
            out["connection_groups"] = it
            Logger.d(TAG, "Restored $it connection groups")
        }
        table(
            BackupExporter.FILE_SNIPPETS,
            "snippets",
            { restoreSnippets(it, effectiveOverwrite) }
        ) {
            out["snippets"] = it
            Logger.d(TAG, "Restored $it snippets")
        }
        table(
            BackupExporter.FILE_HYPERVISORS,
            "hypervisors",
            { restoreHypervisors(it, effectiveOverwrite) }
        ) {
            out["hypervisors"] = it
            Logger.d(TAG, "Restored $it hypervisors")
        }
        table(
            BackupExporter.FILE_HYPERVISOR_ACCTS,
            "hypervisor_accounts",
            { restoreHypervisorAccounts(it, effectiveOverwrite) }
        ) {
            out["hypervisor_accounts"] = it
            Logger.d(TAG, "Restored $it hypervisor accounts")
        }
        table(
            BackupExporter.FILE_WORKSPACES,
            "workspaces",
            { restoreWorkspaces(it, effectiveOverwrite) }
        ) {
            out["workspaces"] = it
            Logger.d(TAG, "Restored $it workspaces")
        }
        table(
            BackupExporter.FILE_CLOUD_ACCOUNTS,
            "cloud_accounts",
            { restoreCloudAccounts(it, effectiveOverwrite) }
        ) {
            out["cloud_accounts"] = it
            Logger.d(TAG, "Restored $it cloud accounts")
        }
        table(
            BackupExporter.FILE_MACROS,
            "macros",
            { restoreMacros(it, effectiveOverwrite) }
        ) {
            out["macros"] = it
            Logger.d(TAG, "Restored $it macros")
        }
        table(
            BackupExporter.FILE_MONITOR_SLOTS,
            "monitor_slots",
            { restoreMonitorSlots(it, effectiveOverwrite) }
        ) {
            out["monitor_slots"] = it
            Logger.d(TAG, "Restored $it monitor slots")
        }
        table(
            BackupExporter.FILE_VNC_HOSTS,
            "vnc_hosts",
            { restoreVncHosts(it, effectiveOverwrite) }
        ) {
            out["vnc_hosts"] = it
            Logger.d(TAG, "Restored $it VNC hosts")
        }
        table(
            BackupExporter.FILE_VNC_IDENTITIES,
            "vnc_identities",
            { restoreVncIdentities(it, effectiveOverwrite) }
        ) {
            out["vnc_identities"] = it
            Logger.d(TAG, "Restored $it VNC identities")
        }
        table(
            BackupExporter.FILE_TELNET_HOSTS,
            "telnet_hosts",
            { restoreTelnetHosts(it, effectiveOverwrite) }
        ) {
            out["telnet_hosts"] = it
            Logger.d(TAG, "Restored $it telnet hosts")
        }
        table(
            BackupExporter.FILE_PORT_FORWARDS,
            "port_forwards",
            { restorePortForwards(it, effectiveOverwrite) }
        ) {
            out["port_forwards"] = it
            Logger.d(TAG, "Restored $it port forwards")
        }
        table(
            BackupExporter.FILE_NETWORK_ROUTES,
            "network_routes",
            { restoreNetworkRoutes(it, effectiveOverwrite) }
        ) {
            out["network_routes"] = it
            Logger.d(TAG, "Restored $it network routes")
        }
        table(
            BackupExporter.FILE_PANE_GROUPS,
            "pane_groups",
            { restorePaneGroups(it, effectiveOverwrite) }
        ) {
            out["pane_groups"] = it
            Logger.d(TAG, "Restored $it pane groups")
        }
        table(
            BackupExporter.FILE_DOMAINS,
            "domains",
            { restoreDomains(it, effectiveOverwrite) }
        ) {
            out["domains"] = it
            Logger.d(TAG, "Restored $it domains")
        }
        table(
            BackupExporter.FILE_VPS_HOSTS,
            "vps_hosts",
            { restoreVpsHosts(it, effectiveOverwrite) }
        ) {
            out["vps_hosts"] = it
            Logger.d(TAG, "Restored $it VPS hosts")
        }
        // Prefer the current entry name; fall back to the development build's
        // docker_hosts.json so an old archive still restores into container_hosts.
        val containerHostsKey =
            if (backupData.containsKey(BackupExporter.FILE_CONTAINER_HOSTS)) {
                BackupExporter.FILE_CONTAINER_HOSTS
            } else {
                LEGACY_FILE_DOCKER_HOSTS
            }
        table(
            containerHostsKey,
            "container_hosts",
            { restoreContainerHosts(it, effectiveOverwrite) }
        ) {
            out["container_hosts"] = it
            Logger.d(TAG, "Restored $it container hosts")
        }
        table(
            BackupExporter.FILE_REGISTRY_CREDENTIALS,
            "registry_credentials",
            { restoreRegistryCredentials(it, effectiveOverwrite) }
        ) {
            out["registry_credentials"] = it
            Logger.d(TAG, "Restored $it registry credentials")
        }
        table(
            BackupExporter.FILE_COMPOSE_STACKS,
            "compose_stacks",
            { restoreComposeStacks(it, effectiveOverwrite) }
        ) {
            out["compose_stacks"] = it
            Logger.d(TAG, "Restored $it compose stacks")
        }
        table(
            BackupExporter.FILE_SINGLE_CONTAINER_CONFIGS,
            "single_container_configs",
            { restoreSingleContainerConfigs(it, effectiveOverwrite) }
        ) {
            out["single_container_configs"] = it
            Logger.d(TAG, "Restored $it single-container configs")
        }
        table(
            BackupExporter.FILE_CONTAINER_AUTO_UPDATE_POLICIES,
            "container_auto_update_policies",
            { restoreContainerAutoUpdatePolicies(it, effectiveOverwrite) }
        ) {
            out["container_auto_update_policies"] = it
            Logger.d(TAG, "Restored $it container auto-update policies")
        }
        table(
            BackupExporter.FILE_TAB_SESSIONS,
            "tab_sessions",
            { restoreTabSessions(it, effectiveOverwrite) }
        ) {
            out["tab_sessions"] = it
            Logger.d(TAG, "Restored $it tab sessions")
        }
        table(
            BackupExporter.FILE_AUDIT_LOG,
            "audit_log",
            { restoreAuditLog(it, effectiveOverwrite) }
        ) {
            out["audit_log"] = it
            Logger.d(TAG, "Restored $it audit log entries")
        }
    }

    /**
     * True snapshot restore support — clear every entity table [backupData]
     * contains before the row-by-row restore runs, so no local-only row that
     * is absent from the backup survives. Tables not present in the backup
     * are left untouched. Themes only clear custom (non-built-in) rows so the
     * built-in theme set is never lost.
     */
    private suspend fun clearTablesForReplace(backupData: Map<String, String>) {
        if (backupData.containsKey(BackupExporter.FILE_CONNECTIONS)) database.connectionDao().deleteAllConnections()
        if (backupData.containsKey(BackupExporter.FILE_KEYS)) database.keyDao().deleteAllKeys()
        if (backupData.containsKey(BackupExporter.FILE_THEMES)) database.themeDao().deleteAllCustomThemes()
        if (backupData.containsKey(BackupExporter.FILE_CERTIFICATES)) database.certificateDao().deleteAllCertificates()
        if (backupData.containsKey(BackupExporter.FILE_HOST_KEYS)) database.hostKeyDao().deleteAllHostKeys()
        if (backupData.containsKey(BackupExporter.FILE_IDENTITIES)) database.identityDao().deleteAll()
        if (backupData.containsKey(BackupExporter.FILE_GROUPS)) database.connectionGroupDao().clearAllGroups()
        if (backupData.containsKey(BackupExporter.FILE_SNIPPETS)) database.snippetDao().clearAllSnippets()
        if (backupData.containsKey(BackupExporter.FILE_HYPERVISORS)) {
            database.hypervisorDao().getAllList().forEach { database.hypervisorDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_HYPERVISOR_ACCTS)) {
            database.hypervisorAccountDao().getAllAccountsList().forEach { database.hypervisorAccountDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_WORKSPACES)) {
            database.workspaceDao().getAll().forEach { database.workspaceDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_CLOUD_ACCOUNTS)) {
            database.cloudAccountDao().getAll().forEach { database.cloudAccountDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_MACROS)) {
            database.macroDao().getAllMacrosList().forEach { database.macroDao().deleteMacro(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_MONITOR_SLOTS)) {
            database.monitorSlotDao().getAllSlots().first().forEach { database.monitorSlotDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_VNC_HOSTS)) {
            database.vncHostDao().getAllHostsList().forEach { database.vncHostDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_VNC_IDENTITIES)) {
            database.vncIdentityDao().getAllIdentitiesList().forEach { database.vncIdentityDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_TELNET_HOSTS)) {
            database.telnetHostDao().getAllList().forEach { database.telnetHostDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_PORT_FORWARDS)) {
            database.portForwardDao().getAllList().forEach { database.portForwardDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_NETWORK_ROUTES)) {
            database.networkRouteDao().getAllList().forEach { database.networkRouteDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_PANE_GROUPS)) {
            database.paneGroupDao().getAllList().forEach { database.paneGroupDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_DOMAINS)) {
            database.domainDao().getAllList().forEach { database.domainDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_VPS_HOSTS)) {
            database.vpsHostDao().getAllList().forEach { database.vpsHostDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_CONTAINER_HOSTS) ||
            backupData.containsKey(LEGACY_FILE_DOCKER_HOSTS)
        ) {
            database.containerHostDao().getAllList().forEach { database.containerHostDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_REGISTRY_CREDENTIALS)) {
            database.registryCredentialDao().getAllList().forEach { database.registryCredentialDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_COMPOSE_STACKS)) {
            database.composeStackDao().getAllList().forEach { database.composeStackDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_SINGLE_CONTAINER_CONFIGS)) {
            database.singleContainerConfigDao().getAllList().forEach { database.singleContainerConfigDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_CONTAINER_AUTO_UPDATE_POLICIES)) {
            database.containerAutoUpdatePolicyDao().getAllList().forEach { database.containerAutoUpdatePolicyDao().delete(it) }
        }
        if (backupData.containsKey(BackupExporter.FILE_TAB_SESSIONS)) database.tabSessionDao().deleteAllSessions()
        if (backupData.containsKey(BackupExporter.FILE_AUDIT_LOG)) database.auditLogDao().deleteAll()
    }

    /** SharedPreferences are outside Room's transaction; clear them only after the database restore commits. */
    private fun clearSharedPreferencesForReplace(backupData: Map<String, String>) {
        val files = listOf(
            BackupExporter.FILE_DASHBOARD to "multi_host_dashboard",
            BackupExporter.FILE_PREFS_TABSSH to "TabSSH",
            BackupExporter.FILE_PREFS_CLUSTER_COMMANDS to "cluster_commands",
            BackupExporter.FILE_PREFS_SNIPPET_VAR_RECALL to "snippet_var_recall"
        )
        files.forEach { (backupKey, prefsName) ->
            if (backupData.containsKey(backupKey)) {
                io.github.tabssh.storage.preferences.NamedPreferences.open(context, prefsName)
                    .edit().clear().apply()
            }
        }
    }

    // ── Connections ──────────────────────────────────────────────────────────

    private suspend fun restoreConnections(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in connections section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(ConnectionProfile.serializer()),
            itemsArr
        )
        // Connection passwords arrive via secrets.json (conn_pw_{id}), not a
        // sidecar on this file — one restore path for every secret.
        for (c in items) {
            val existing = database.connectionDao().getConnectionById(c.id)
            if (existing != null && !overwriteExisting) continue
            if (existing != null) {
                // Update in place — insertConnection's REPLACE deletes the
                // old row first, and with foreign_keys=ON that CASCADEs away
                // the connection's tab_sessions and audit_log children.
                database.connectionDao().updateConnection(c)
            } else {
                database.connectionDao().insertConnection(c)
            }
            count++
        }
        return count
    }

    // ── Keys ─────────────────────────────────────────────────────────────────

    private suspend fun restoreKeys(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in keys section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(StoredKey.serializer()),
            itemsArr
        )
        for (k in items) {
            val existing = database.keyDao().getKey(k.keyId)
            if (existing != null && !overwriteExisting) continue
            if (existing != null) {
                // insertKey is a plain @Insert (ABORT) — inserting over an
                // existing id would roll back the whole restore transaction.
                database.keyDao().updateKey(k)
            } else {
                database.keyDao().insertKey(k)
            }
            count++
        }
        return count
    }

    // ── Themes ───────────────────────────────────────────────────────────────

    private suspend fun restoreThemes(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in themes section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(ThemeDefinition.serializer()),
            itemsArr
        )
        for (t in items) {
            val existing = database.themeDao().getTheme(t.themeId)
            if (existing != null && !overwriteExisting) continue
            database.themeDao().insertTheme(t)
            count++
        }
        return count
    }

    // ── Certificates ─────────────────────────────────────────────────────────

    private suspend fun restoreCertificates(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in certificates section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(TrustedCertificate.serializer()),
            itemsArr
        )
        for (c in items) {
            val existing = database.certificateDao().getCertificateByHostAndPort(c.hostname, c.port)
            if (existing != null && !overwriteExisting) continue
            database.certificateDao().insertCertificate(c)
            count++
        }
        return count
    }

    // ── Host keys ────────────────────────────────────────────────────────────

    private suspend fun restoreHostKeys(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in host keys section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(HostKeyEntry.serializer()),
            itemsArr
        )
        for (h in items) {
            val existing = database.hostKeyDao().getHostKey(h.hostname, h.port)
            if (existing != null && !overwriteExisting) continue
            database.hostKeyDao().insertHostKey(h)
            count++
        }
        return count
    }

    // ── Identities ───────────────────────────────────────────────────────────

    private suspend fun restoreIdentities(data: String, overwriteExisting: Boolean): Int {
        val root = json.parseToJsonElement(data).jsonObject
        var count = 0
        val itemsArr = root["items"] as? JsonArray ?: run {
            Logger.w(TAG, "backup missing 'items' in identities section")
            return 0
        }
        val items = json.decodeFromJsonElement(
            ListSerializer(Identity.serializer()),
            itemsArr
        )
        // Older backup versions may have carried this compatibility column
        // inline. Keep the value out of Room and migrate it to Keystore below.
        for (id in items) {
            val existing = database.identityDao().getIdentityById(id.id)
            if (existing != null && !overwriteExisting) continue
            id.password?.takeIf { it.isNotEmpty() }?.let {
                legacyIdentityPasswords["identity_${id.id}"] = it
            }
            database.identityDao().insert(id.copy(password = ""))
            count++
        }
        return count
    }

    // ── Entity tables ───────────────────────────────────────────────────────

    private suspend fun restoreGroups(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(ConnectionGroup.serializer())) { g ->
        val existing = database.connectionGroupDao().getGroupById(g.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.connectionGroupDao().insertGroup(g)
        true
    }

    private suspend fun restoreSnippets(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(Snippet.serializer())) { s ->
        val existing = database.snippetDao().getSnippetById(s.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.snippetDao().insertSnippet(s)
        true
    }

    // The row carries no password — the secret is restored from the secrets file (hypervisor_{id} or
    // hypervisor_account_{id}) when present in the backup. All other config lands immediately.
    private suspend fun restoreHypervisors(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(HypervisorProfile.serializer())) { h ->
        val existing = database.hypervisorDao().getById(h.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.hypervisorDao().upsertForSync(h)
        true
    }

    private suspend fun restoreHypervisorAccounts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(HypervisorAccount.serializer())) { a ->
        val existing = database.hypervisorAccountDao().getById(a.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        // insert is a plain @Insert (ABORT) — update existing rows so
        // overwrite mode actually overwrites instead of aborting the restore
        if (existing != null) {
            database.hypervisorAccountDao().update(a)
        } else {
            database.hypervisorAccountDao().insert(a)
        }
        true
    }

    private suspend fun restoreWorkspaces(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(Workspace.serializer())) { w ->
        val existing = database.workspaceDao().getById(w.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.workspaceDao().upsert(w)
        true
    }

    // Cloud API token is NOT in this entity row — it lives in SecurePasswordManager under cloud_token_{id} and is
    // restored from the secrets file when present.
    private suspend fun restoreCloudAccounts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(CloudAccount.serializer())) { c ->
        val existing = database.cloudAccountDao().getById(c.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.cloudAccountDao().upsert(c)
        true
    }

    private suspend fun restoreMacros(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(Macro.serializer())) { m ->
        val existing = database.macroDao().getMacroById(m.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.macroDao().insertMacro(m)
        true
    }

    private suspend fun restoreMonitorSlots(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(MonitorSlot.serializer())) { s ->
        val existing = database.monitorSlotDao().getById(s.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.monitorSlotDao().insertOrReplace(s)
        true
    }

    private suspend fun restoreVncHosts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(VncHost.serializer())) { h ->
        val existing = database.vncHostDao().getById(h.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.vncHostDao().insert(h)
        true
    }

    // Password is NOT in this entity (it lives in SecurePasswordManager under vnc_identity_{id}); it is restored from
    // the secrets file when present in the backup.
    private suspend fun restoreVncIdentities(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(VncIdentity.serializer())) { vi ->
        val existing = database.vncIdentityDao().getById(vi.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.vncIdentityDao().insert(vi)
        true
    }

    // Password is NOT in this entity (it lives in SecurePasswordManager under the bare host id); it is restored from
    // the secrets file's telnet_pw_{id} alias.
    private suspend fun restoreTelnetHosts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(TelnetHost.serializer())) { th ->
        val existing = database.telnetHostDao().getById(th.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.telnetHostDao().insert(th)
        true
    }

    private suspend fun restorePortForwards(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(PortForward.serializer())) { pf ->
        val existing = database.portForwardDao().getById(pf.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.portForwardDao().insert(pf)
        true
    }

    // Non-secret routing metadata only — a route carries no password (proxies auth by username; jump hosts reuse the
    // connection's own credentials at connect time), so nothing is restored from secrets.
    private suspend fun restoreNetworkRoutes(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(NetworkRoute.serializer())) { route ->
        val existing = database.networkRouteDao().getById(route.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.networkRouteDao().insert(route)
        } else {
            database.networkRouteDao().update(route)
        }
        true
    }

    private suspend fun restorePaneGroups(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(PaneGroup.serializer())) { group ->
        val existing = database.paneGroupDao().getById(group.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.paneGroupDao().insert(group)
        } else {
            database.paneGroupDao().update(group)
        }
        true
    }

    // No secret column — registrar credentials are never stored on-device.
    private suspend fun restoreDomains(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(Domain.serializer())) { domain ->
        val existing = database.domainDao().getById(domain.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.domainDao().insert(domain)
        } else {
            database.domainDao().update(domain)
        }
        true
    }

    // No secret column — a host's own SSH credentials, if tracked, live as a separate ConnectionProfile row.
    private suspend fun restoreVpsHosts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(VpsHost.serializer())) { host ->
        val existing = database.vpsHostDao().getById(host.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.vpsHostDao().insert(host)
        } else {
            database.vpsHostDao().update(host)
        }
        true
    }

    // ── Containers ───────────────────────────────────────────────────────────

    // Custom-endpoint SSH password is NOT in this entity (it lives in SecurePasswordManager under container_host_{id});
    // it is restored from the secrets file when present in the backup.
    private suspend fun restoreContainerHosts(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(ContainerHost.serializer())) { h ->
        val existing = database.containerHostDao().getById(h.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.containerHostDao().insert(h)
        } else {
            database.containerHostDao().update(h)
        }
        true
    }

    // Credential secret is NOT in this entity (it lives in SecurePasswordManager under registry_credential_{id}); it
    // is restored from the secrets file when present.
    private suspend fun restoreRegistryCredentials(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(RegistryCredential.serializer())) { c ->
        val existing = database.registryCredentialDao().getById(c.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.registryCredentialDao().insert(c)
        } else {
            database.registryCredentialDao().update(c)
        }
        true
    }

    private suspend fun restoreComposeStacks(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(ComposeStack.serializer())) { s ->
        val existing = database.composeStackDao().getById(s.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.composeStackDao().insert(s)
        } else {
            database.composeStackDao().update(s)
        }
        true
    }

    private suspend fun restoreSingleContainerConfigs(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(SingleContainerConfig.serializer())) { c ->
        val existing = database.singleContainerConfigDao().getById(c.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.singleContainerConfigDao().insert(c)
        } else {
            database.singleContainerConfigDao().update(c)
        }
        true
    }

    private suspend fun restoreContainerAutoUpdatePolicies(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(ContainerAutoUpdatePolicy.serializer())) { p ->
        val existing = database.containerAutoUpdatePolicyDao().getById(p.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        if (existing == null) {
            database.containerAutoUpdatePolicyDao().insert(p)
        } else {
            database.containerAutoUpdatePolicyDao().update(p)
        }
        true
    }

    // ── Tab sessions / audit log (backup-only, never synced) ────────────────

    private suspend fun restoreTabSessions(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(TabSession.serializer())) { s ->
        val existing = database.tabSessionDao().getSessionByTabId(s.tabId)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.tabSessionDao().insertSession(s)
        true
    }

    private suspend fun restoreAuditLog(data: String, overwriteExisting: Boolean): Int = restoreEntityList(data, ListSerializer(AuditLogEntry.serializer())) { a ->
        val existing = database.auditLogDao().getById(a.id)
        if (existing != null && !overwriteExisting) return@restoreEntityList false
        database.auditLogDao().insert(a)
        true
    }

    private suspend fun <T> restoreEntityList(
        data: String,
        serializer: kotlinx.serialization.KSerializer<List<T>>,
        applyOne: suspend (T) -> Boolean
    ): Int {
        val root = json.parseToJsonElement(data).jsonObject
        val items = (root["items"] as? JsonArray) ?: run {
            Logger.w(TAG, "entity list root missing 'items' key")
            return 0
        }
        val list = json.decodeFromJsonElement(serializer, items)
        var count = 0
        for (item in list) {
            try {
                if (applyOne(item)) count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Collected, not swallowed: the failure reaches the caller's
                // RestoreOutcome so the restore is never reported as an
                // unqualified success. The item itself is never logged.
                Logger.w(TAG, "Failed to restore item from entity list: ${e.message}")
                restoreErrors.add(context.localized(R.string.restore_item_failed, e.message ?: e.javaClass.simpleName))
            }
        }
        return count
    }

    // ── Secrets ──────────────────────────────────────────────────────────────

    /**
     * Restore all Keystore-backed credentials from [BackupExporter.FILE_SECRETS].
     *
     * Passwords are written back via [SecurePasswordManager.storePassword] using
     * the same alias strings the app uses at runtime, so every subsystem
     * (HypervisorPasswordStore, VMConsoleActivity, TabTerminalActivity, etc.)
     * picks them up on the next access without any migration code.
     *
     * SSH key JSch bytes are re-encrypted with fresh Keystore AES keys via
     * [KeyStorage.importKeyFromBackup] so the companion [StoredKey] metadata rows
     * (restored by [restoreKeys]) are immediately usable for SSH authentication.
     *
     * A merge ([overwriteExisting] false) leaves a secret the device already has,
     * just as it leaves the row that owns it. Every secret that cannot be written
     * is reported in the restore outcome.
     */
    private suspend fun restoreSecrets(data: String, overwriteExisting: Boolean) {
        try {
            val root = json.parseToJsonElement(data).jsonObject

            // Passwords / tokens / OCI keys / connection passwords
            var failedPasswords = 0
            (root["passwords"] as? JsonObject)?.forEach { (alias, element) ->
                val value = element.jsonPrimitive.content
                if (value.isNotEmpty() && !restorePassword(alias, value, overwriteExisting)) failedPasswords++
            }
            if (failedPasswords > 0) {
                restoreErrors.add(context.localizedQuantity(R.plurals.restore_passwords_failed, failedPasswords, failedPasswords))
            }

            // SSH private key JSch bytes
            var failedKeys = 0
            (root["ssh_keys"] as? JsonObject)?.forEach { (keyId, element) ->
                val b64 = element.jsonPrimitive.content
                if (b64.isNotEmpty() && !restoreKeyMaterial(keyId, b64, overwriteExisting)) failedKeys++
            }
            if (failedKeys > 0) {
                restoreErrors.add(context.localizedQuantity(R.plurals.restore_keys_failed, failedKeys, failedKeys))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to parse secrets file: ${e.message}")
            restoreErrors.add(context.localized(R.string.restore_secrets_unreadable))
        }
    }

    /** True when [alias] ends up stored, or was deliberately kept as it is. */
    private suspend fun restorePassword(alias: String, value: String, overwriteExisting: Boolean): Boolean {
        val pm = securePasswordManager ?: return false
        // Connection and telnet passwords travel as conn_pw_{id} and telnet_pw_{id},
        // but the SSH and telnet paths read them under the bare id
        val stored = alias.removePrefix("conn_pw_").removePrefix("telnet_pw_")
        return try {
            (!overwriteExisting && pm.hasStoredPassword(stored)) ||
                pm.storePassword(stored, value, SecurePasswordManager.StorageLevel.ENCRYPTED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to restore secret $alias: ${e.message}")
            false
        }
    }

    /** True when the key material of [keyId] ends up stored, or was deliberately kept as it is. */
    private fun restoreKeyMaterial(keyId: String, b64: String, overwriteExisting: Boolean): Boolean {
        val ks = keyStorage ?: return false
        return try {
            (!overwriteExisting && ks.retrieveJSchBytes(keyId) != null) ||
                ks.importKeyFromBackup(keyId, android.util.Base64.decode(b64, android.util.Base64.NO_WRAP))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to restore SSH key $keyId: ${e.message}")
            false
        }
    }

    // ── Preferences ──────────────────────────────────────────────────────────

    private suspend fun restorePreferences(data: String) {
        val root = JSONObject(data)
        root.optJSONObject("general")?.let { g ->
            preferenceManager.setAutoBackupEnabled(g.optBoolean("autoBackup", true))
            preferenceManager.setStartupBehavior(g.optString("startupBehavior", "last_session"))
            preferenceManager.setLanguage(g.optString("language", "system"))
        }
        root.optJSONObject("security")?.let { s ->
            preferenceManager.setPasswordStorageLevel(s.optString("passwordStorageLevel", "encrypted"))
            preferenceManager.setRequireBiometricForSensitive(s.optBoolean("requireBiometric", true))
            preferenceManager.setStrictHostKeyChecking(s.optBoolean("strictHostKeyChecking", true))
            preferenceManager.setClearClipboardTimeout(s.optInt("clearClipboardTimeout", 60))
            preferenceManager.setAutoLockOnBackground(s.optBoolean("autoLockEnabled", false))
            preferenceManager.setAutoLockTimeout(s.optInt("lockTimeout", 300))
            // "passwordTTLHours" from pre-removal archives is deliberately read-and-ignored:
            // ENCRYPTED credentials never expire (AI.md PART 5, Storage levels — no TTL)
            if (s.has("screenshotMode")) {
                preferenceManager.setScreenshotMode(s.optString("screenshotMode"))
            } else {
                preferenceManager.setPreventScreenshots(s.optBoolean("preventScreenshots", false))
            }
        }
        root.optJSONObject("terminal")?.let { t ->
            // Route through ThemeManager.applyTheme() rather than writing the
            // preference directly — a direct write leaves the running app's
            // _currentTheme StateFlow (and any UI observing it) stale until
            // the next process restart.
            val themeId = t.optString("theme", "dracula")
            val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
            if (app != null) {
                app.themeManager.applyTheme(themeId)
            } else {
                preferenceManager.setTheme(themeId)
            }
            preferenceManager.setFontSize(t.optDouble("fontSize", 14.0).toFloat())
            preferenceManager.setFontFamily(t.optString("fontFamily", "Roboto Mono"))
            preferenceManager.setCursorStyle(t.optString("cursorStyle", "bar"))
            preferenceManager.setCursorBlinkEnabled(t.optBoolean("cursorBlink", true))
            preferenceManager.setScrollbackLines(t.optInt("scrollbackLines", 1000))
            preferenceManager.setBellNotificationEnabled(t.optBoolean("terminalBell", false))
            preferenceManager.setLineSpacing(t.optDouble("lineSpacing", 1.2).toFloat())
            preferenceManager.setReverseScrollDirection(t.optBoolean("reverseScroll", false))
            preferenceManager.setBellVibrate(t.optBoolean("bellVibrate", true))
            preferenceManager.setBellVisual(t.optBoolean("bellVisual", true))
            preferenceManager.setWordWrap(t.optBoolean("wordWrap", true))
            preferenceManager.setCopyOnSelect(t.optBoolean("copyOnSelect", true))
        }
        root.optJSONObject("ui")?.let { u ->
            preferenceManager.setMaxTabs(u.optInt("maxTabs", 10))
            preferenceManager.setConfirmTabClose(u.optBoolean("confirmTabClose", true))
            preferenceManager.setAppTheme(u.optString("appTheme", "system"))
            preferenceManager.setDynamicColors(u.optBoolean("dynamicColors", false))
            preferenceManager.setFullscreenMode(u.optBoolean("fullscreenMode", false))
            preferenceManager.setKeepScreenOn(u.optBoolean("keepScreenOn", false))
        }
        root.optJSONObject("keyboard")?.let { k ->
            preferenceManager.setKeyboardRowCount(k.optInt("rowCount", 3))
            preferenceManager.setKeyboardLayoutVersion(k.optInt("layoutVersion", 0))
            preferenceManager.setKeyboardLayoutCustomized(k.optBoolean("layoutCustomized", false))
            val layoutJson = k.optString("layoutJson", "")
            preferenceManager.setKeyboardLayoutJson(if (layoutJson.isEmpty()) null else layoutJson)
        }

        // Notification and monitoring preferences are stored as raw keys in
        // the default SharedPreferences (no PreferenceManager wrappers). Write
        // them directly via the same editor path the Preference UI uses.
        val defaultPrefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        root.optJSONObject("notifications")?.let { n ->
            defaultPrefs.edit().apply {
                putBoolean("notif.enabled", n.optBoolean("notifications_enabled", true))
                putBoolean("notif.connection", n.optBoolean("show_connection_notifications", true))
                putBoolean("notif.error", n.optBoolean("show_error_notifications", true))
                putBoolean("notif.file_transfer", n.optBoolean("show_file_transfer_notifications", true))
                putBoolean("notif.vibrate", n.optBoolean("notification_vibrate", true))
            }.apply()
        }
        root.optJSONObject("monitoring")?.let { m ->
            defaultPrefs.edit().apply {
                putBoolean("mon.enabled", m.optBoolean("monitoring_enabled", true))
                putBoolean("mon.run_in_battery_saver", m.optBoolean("monitoring_run_in_battery_saver", false))
                putBoolean("mon.notify_down", m.optBoolean("monitoring_notify_down", true))
                putBoolean("mon.notify_recovery", m.optBoolean("monitoring_notify_recovery", true))
                // ListPreference stores its value as String.
                putString("mon.alert_cooldown_minutes", m.optString("monitoring_alert_cooldown_minutes", "60"))
                // SeekBarPreference stores its value as Int — must restore as Int to avoid
                // ClassCastException when the Preference UI inflates.
                putInt("mon.default_cpu_threshold", m.optInt("monitoring_default_cpu_threshold", 85))
                putInt("mon.default_memory_threshold", m.optInt("monitoring_default_memory_threshold", 90))
                putInt("mon.default_disk_threshold", m.optInt("monitoring_default_disk_threshold", 80))
            }.apply()
        }
        root.optJSONObject("connection")?.let { c ->
            preferenceManager.setDefaultUsername(c.optString("defaultUsername", "root"))
            preferenceManager.setDefaultPort(c.optInt("defaultPort", 22))
            preferenceManager.setConnectTimeout(c.optInt("connectTimeout", 15))
            preferenceManager.setAutoReconnect(c.optBoolean("autoReconnect", true))
            preferenceManager.setCompressionEnabled(c.optBoolean("compression", true))
            preferenceManager.setServerAliveIntervalSec(c.optInt("serverAliveIntervalSec", 60))
            preferenceManager.setX11ForwardingDefault(c.optBoolean("x11ForwardingDefault", false))
            preferenceManager.setAgentForwardingDefault(c.optBoolean("agentForwardingDefault", false))
            preferenceManager.setFileOpenSizeLimitMb(
                c.optInt("fileOpenSizeLimitMb", io.github.tabssh.utils.FileOpenPolicy.DEFAULT_SIZE_LIMIT_MB)
            )
            // Empty string means "no default route".
            preferenceManager.setDefaultRouteId(c.optString("defaultRouteId", "").takeIf { it.isNotBlank() })
        }
        root.optJSONObject("sync")?.let { s ->
            preferenceManager.setSyncFrequency(s.optString("frequency", "hourly"))
            preferenceManager.setSyncWifiOnly(s.optBoolean("wifiOnly", false))
            preferenceManager.setSyncOnChangeEnabled(s.optBoolean("onChangeEnabled", false))
            preferenceManager.setSyncConnectionsEnabled(s.optBoolean("syncConnections", true))
            preferenceManager.setSyncKeysEnabled(s.optBoolean("syncKeys", true))
            preferenceManager.setSyncIdentitiesEnabled(s.optBoolean("syncIdentities", true))
            preferenceManager.setSyncSnippetsEnabled(s.optBoolean("syncSnippets", true))
            preferenceManager.setSyncSettingsEnabled(s.optBoolean("syncSettings", true))
            preferenceManager.setSyncThemesEnabled(s.optBoolean("syncThemes", true))
            preferenceManager.setSyncHostKeysEnabled(s.optBoolean("syncHostKeys", true))
            preferenceManager.setSyncGroupsEnabled(s.optBoolean("syncGroups", true))
            preferenceManager.setSyncWorkspacesEnabled(s.optBoolean("syncWorkspaces", true))
            preferenceManager.setSyncMacrosEnabled(s.optBoolean("syncMacros", true))
            preferenceManager.setSyncMonitorSlotsEnabled(s.optBoolean("syncMonitorSlots", true))
            preferenceManager.setSyncHypervisorsEnabled(s.optBoolean("syncHypervisors", true))
            preferenceManager.setSyncHypervisorAccountsEnabled(s.optBoolean("syncHypervisorAccounts", true))
            preferenceManager.setSyncVncHostsEnabled(s.optBoolean("syncVncHosts", true))
            preferenceManager.setSyncVncIdentitiesEnabled(s.optBoolean("syncVncIdentities", true))
            preferenceManager.setSyncTelnetHostsEnabled(s.optBoolean("syncTelnetHosts", true))
            preferenceManager.setSyncCloudAccountsEnabled(s.optBoolean("syncCloudAccounts", true))
            preferenceManager.setSyncCertificatesEnabled(s.optBoolean("syncCertificates", true))
            preferenceManager.setSyncDashboardEnabled(s.optBoolean("syncDashboard", false))
            // `syncDocker` is the development build's old key, read as the fallback only.
            preferenceManager.setSyncContainersEnabled(s.optBoolean("syncContainers", s.optBoolean("syncDocker", true)))
            preferenceManager.setSyncPortForwardsEnabled(s.optBoolean("syncPortForwards", true))
            preferenceManager.setSyncNetworkRoutesEnabled(s.optBoolean("syncNetworkRoutes", true))
            preferenceManager.setSyncPaneGroupsEnabled(s.optBoolean("syncPaneGroups", true))
            // syncRegistryCredentials/syncComposeStacks/syncSingleContainerConfigs/
            // syncContainerAutoUpdatePolicies were removed: those entities always
            // followed syncContainers and had no toggle of their own. A backup
            // written by an older version may still carry these keys; ignore them.
        }
        root.optJSONObject("multiplexer")?.let { m ->
            defaultPrefs.edit().apply {
                putString("mux.type", m.optString("gestureType", "tmux"))
            }.apply()
            preferenceManager.setMultiplexerPrefix("tmux", m.optString("prefixTmux", PreferenceManager.DEFAULT_PREFIX_TMUX))
            preferenceManager.setMultiplexerPrefix("screen", m.optString("prefixScreen", PreferenceManager.DEFAULT_PREFIX_SCREEN))
            preferenceManager.setMultiplexerPrefix("zellij", m.optString("prefixZellij", PreferenceManager.DEFAULT_PREFIX_ZELLIJ))
        }
        root.optJSONObject("accessibility")?.let { a ->
            preferenceManager.setHighContrastMode(a.optBoolean("highContrast", false))
            preferenceManager.setLargeTouchTargets(a.optBoolean("largeTouchTargets", false))
            preferenceManager.setScreenReaderEnabled(a.optBoolean("screenReader", false))
        }
        root.optJSONObject("paste")?.let { p ->
            preferenceManager.setPasteService(p.optString("service", "auto"))
            preferenceManager.setPasteMicrobinUrl(p.optString("microbinUrl", "https://mb.pste.us"))
            preferenceManager.setPasteLenpasteUrl(p.optString("lenpasteUrl", "https://lp.pste.us"))
            preferenceManager.setPasteStikkedUrl(p.optString("stikkedUrl", io.github.tabssh.utils.paste.PasteServices.defaultUrl(io.github.tabssh.utils.paste.PasteServices.STIKKED)))
            // Newer services: absent in older backups, so only write what is present
            for ((id, key) in listOf(
                "pastebin" to "pastebinUrl",
                "auto" to "autoUrl",
                "cairnbin" to "cairnbinUrl",
                "hastebin" to "hastebinUrl",
                "dpaste" to "dpasteUrl",
                "nullpointer" to "nullpointerUrl",
                "termbin" to "termbinUrl"
            )) {
                p.optString(key, "").takeIf { it.isNotEmpty() }?.let { preferenceManager.setPasteUrl(id, it) }
            }
            // Legacy backups only — current exports carry the key in the
            // encrypted secrets.json (alias pastebin_api_key). Never write
            // the empty default: it would wipe a locally stored key when
            // restoring a new-format backup.
            p.optString("pastebinApiKey", "")
                .takeIf { it.isNotEmpty() }
                ?.let { preferenceManager.setPastebinApiKey(it) }
        }
        root.optJSONObject("audit")?.let { a ->
            preferenceManager.setAuditLogEnabled(a.optBoolean("enabled", false))
            preferenceManager.setAuditLogMaxSizeMb(a.optInt("maxSizeMb", 100))
            preferenceManager.setAuditLogMaxAgeDays(a.optInt("maxAgeDays", 30))
            preferenceManager.setAuditLogCommandsEnabled(a.optBoolean("logCommands", true))
            preferenceManager.setAuditLogOutputEnabled(a.optBoolean("logOutput", false))
        }
        root.optJSONObject("tasker")?.let { t ->
            preferenceManager.setTaskerEnabled(t.optBoolean("enabled", false))
            preferenceManager.setTaskerRequireUnlockEnabled(t.optBoolean("requireUnlock", false))
            preferenceManager.setTaskerIncludeOutputEnabled(t.optBoolean("includeOutput", false))
            preferenceManager.setTaskerLogEventsEnabled(t.optBoolean("logEvents", true))
            preferenceManager.setTaskerCommandTimeoutMs(t.optInt("commandTimeoutMs", 30000))
            val allowed = t.optJSONArray("allowedConnections")
            if (allowed != null) {
                preferenceManager.setTaskerAllowedConnections(
                    (0 until allowed.length()).map { allowed.getString(it) }.toSet()
                )
            }
        }
        root.optJSONObject("logging")?.let { l ->
            preferenceManager.setDebugLoggingEnabled(l.optBoolean("debugLogging", false))
            preferenceManager.setDebugLogLevel(l.optString("debugLogLevel", "debug"))
            preferenceManager.setLogKeystrokeBytesEnabled(l.optBoolean("logKeystrokeBytes", false))
            preferenceManager.setHostLoggingEnabled(l.optBoolean("hostLogging", false))
            preferenceManager.setHostLogMaxSizeMb(l.optInt("hostLogMaxSizeMb", 1))
        }
        // "docker" is the group name the development build's exporter wrote;
        // export only ever emits "containers" now.
        (root.optJSONObject("containers") ?: root.optJSONObject("docker"))?.let { d ->
            preferenceManager.setContainerUpdateCheckEnabled(d.optBoolean("updateCheckEnabled", true))
        }

        // Proxy configuration lives on NetworkRoute rows, which are restored as
        // entities; there is no separate global-proxy preference group.
    }

    // ── Dashboard config ──────────────────────────────────────────────────────

    /**
     * Restore multi-host dashboard groups and host membership from the flat
     * key→value JSON blob written by [BackupExporter.exportDashboardConfig].
     *
     * Values are type-tagged by [io.github.tabssh.utils.SharedPrefsCodec]; the
     * "v" version key is silently skipped.  When [overwriteExisting] is false,
     * keys that already exist in the SharedPreferences are left untouched so
     * a partial restore does not clobber a user's current dashboard layout.
     */
    private fun restoreDashboardConfig(data: String, overwriteExisting: Boolean): Int = try {
        val root = json.parseToJsonElement(data).jsonObject
        val dashPrefs = io.github.tabssh.storage.preferences.NamedPreferences.open(context, "multi_host_dashboard")
        val editor = dashPrefs.edit()
        var count = 0
        for ((k, v) in root) {
            if (k == "v") continue
            if (!overwriteExisting && dashPrefs.contains(k)) continue
            if (io.github.tabssh.utils.SharedPrefsCodec.decodeInto(editor, k, v)) count++
        }
        editor.apply()
        count
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Failed to restore dashboard config: ${e.message}")
        0
    }

    // ── Other non-default SharedPreferences files ───────────────────────────

    /**
     * Restore a flat key→value JSON blob written by [BackupExporter.exportSharedPrefs]
     * into the named SharedPreferences file. Same "v" skip / overwrite semantics
     * as [restoreDashboardConfig].
     */
    private fun restoreSharedPrefs(prefsName: String, data: String, overwriteExisting: Boolean): Int = try {
        val root = json.parseToJsonElement(data).jsonObject
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(context, prefsName)
        val editor = prefs.edit()
        var count = 0
        for ((k, v) in root) {
            if (k == "v") continue
            if (!overwriteExisting && prefs.contains(k)) continue
            if (io.github.tabssh.utils.SharedPrefsCodec.decodeInto(editor, k, v)) count++
        }
        editor.apply()
        count
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Failed to restore SharedPreferences '$prefsName': ${e.message}")
        0
    }
}
