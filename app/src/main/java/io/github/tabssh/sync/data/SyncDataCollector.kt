package io.github.tabssh.sync.data

import android.content.Context
import androidx.preference.PreferenceManager as AndroidPreferenceManager
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.crypto.keys.KeyStorage
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.HostKeyEntry
import io.github.tabssh.storage.database.entities.StoredKey
import io.github.tabssh.storage.database.entities.SyncShadow
import io.github.tabssh.storage.database.entities.SyncTombstone
import io.github.tabssh.storage.database.entities.ThemeDefinition
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.sync.metadata.SyncMetadataManager
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.observer.forSync
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.utils.SharedPrefsCodec
import io.github.tabssh.utils.createUiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Collects data for sync operations
 */
class SyncDataCollector {

    companion object {
        private const val TAG = "SyncDataCollector"

        /**
         * Named SharedPreferences files carrying user data outside the Room DB.
         * Must stay in step with the equivalent list in BackupExporter.
         */
        val NAMED_PREF_FILES = listOf("TabSSH", "cluster_commands", "snippet_var_recall")

        /** Wire fields that correspond to registered, user-overridable preference keys. */
        internal val SYNC_PREFERENCE_KEYS: Map<String, Map<String, String>> = mapOf(
            "general" to mapOf(
                "startupBehavior" to "ui.startup",
                "language" to "ui.language"
            ),
            "cluster" to mapOf(
                "maxConcurrent" to "cluster.max_concurrent",
                "timeoutMs" to "cluster.timeout"
            ),
            "security" to mapOf(
                "passwordStorageLevel" to "security.password_storage",
                "requireBiometric" to "security.biometric",
                "strictHostKeyChecking" to "security.strict_host_key",
                "clearClipboardTimeout" to "security.clipboard_clear",
                "autoLockEnabled" to "security.autolock_background",
                "lockTimeout" to "security.autolock_timeout",
                "preventScreenshots" to "security.screenshots",
                "screenshotMode" to "security.screenshots"
            ),
            "terminal" to mapOf(
                "theme" to "terminal.theme",
                "fontSize" to "terminal.font_size",
                "fontFamily" to "terminal.font",
                "cursorStyle" to "terminal.cursor_style",
                "cursorBlink" to "terminal.cursor_blink",
                "scrollbackLines" to "terminal.scrollback",
                "terminalBell" to "terminal.bell",
                "lineSpacing" to "terminal.line_spacing",
                "reverseScroll" to "terminal.reverse_scroll",
                "bellVibrate" to "terminal.bell_vibrate",
                "bellVisual" to "terminal.bell_visual",
                "wordWrap" to "terminal.word_wrap",
                "copyOnSelect" to "terminal.copy_on_select"
            ),
            "ui" to mapOf(
                "maxTabs" to "ui.max_tabs",
                "confirmTabClose" to "ui.confirm_tab_close",
                "appTheme" to "ui.theme",
                "dynamicColors" to "ui.dynamic_colors",
                "fullscreenMode" to "ui.fullscreen_mode",
                "keepScreenOn" to "ui.keep_screen_on"
            ),
            "connection" to mapOf(
                "defaultUsername" to "ssh.default_username",
                "defaultPort" to "ssh.default_port",
                "connectTimeout" to "ssh.connect_timeout",
                "autoReconnect" to "ssh.auto_reconnect",
                "compression" to "ssh.compression",
                "serverAliveIntervalSec" to "ssh.server_alive_interval",
                "x11ForwardingDefault" to "ssh.x11_forwarding",
                "agentForwardingDefault" to "ssh.agent_forwarding",
                "fileOpenSizeLimitMb" to "sftp.open_size_limit_mb",
                "defaultRouteId" to "net.default_route",
                "portKnockDefault" to "ssh.port_knock"
            ),
            "sync" to mapOf(
                "frequency" to "sync.frequency",
                "wifiOnly" to "sync.wifi_only",
                "onChangeEnabled" to "sync.on_change",
                "syncConnections" to "sync.items.connections",
                "syncKeys" to "sync.items.keys",
                "syncIdentities" to "sync.items.identities",
                "syncSnippets" to "sync.items.snippets",
                "syncSettings" to "sync.items.settings",
                "syncThemes" to "sync.items.themes",
                "syncHostKeys" to "sync.items.host_keys",
                "syncGroups" to "sync.items.groups",
                "syncWorkspaces" to "sync.items.workspaces",
                "syncMacros" to "sync.items.macros",
                "syncMonitorSlots" to "sync.items.monitor_slots",
                "syncHypervisors" to "sync.items.hypervisors",
                "syncHypervisorAccounts" to "sync.items.hypervisor_accounts",
                "syncVncHosts" to "sync.items.vnc_hosts",
                "syncVncIdentities" to "sync.items.vnc_identities",
                "syncCloudAccounts" to "sync.items.cloud_accounts",
                "syncCertificates" to "sync.items.certificates",
                "syncDashboard" to "sync.items.dashboard",
                "syncPortForwards" to "sync.items.port_forwards",
                "syncNetworkRoutes" to "sync.items.network_routes",
                "syncPaneGroups" to "sync.items.pane_groups",
                "syncContainers" to "sync.items.containers",
                "syncTelnetHosts" to "sync.items.telnet_hosts",
                "syncDomains" to "sync.items.domains",
                "syncVpsHosts" to "sync.items.vps_hosts"
            ),
            "keyboard" to mapOf(
                "rowCount" to "kbd.row_count",
                "layoutVersion" to "kbd.layout_version",
                "layoutCustomized" to "kbd.layout_customized",
                "layoutJson" to "kbd.layout"
            ),
            "notifications" to mapOf(
                "notifications_enabled" to "notif.enabled",
                "show_connection_notifications" to "notif.connection",
                "show_error_notifications" to "notif.error",
                "show_file_transfer_notifications" to "notif.file_transfer",
                "notification_vibrate" to "notif.vibrate"
            ),
            "monitoring" to mapOf(
                "monitoring_enabled" to "mon.enabled",
                "monitoring_notifications_enabled" to "mon.notifications_enabled",
                "monitoring_run_in_battery_saver" to "mon.run_in_battery_saver",
                "monitoring_notify_down" to "mon.notify_down",
                "monitoring_notify_recovery" to "mon.notify_recovery",
                "monitoring_alert_cooldown_minutes" to "mon.alert_cooldown_minutes",
                "monitoring_default_cpu_threshold" to "mon.default_cpu_threshold",
                "monitoring_default_memory_threshold" to "mon.default_memory_threshold",
                "monitoring_default_disk_threshold" to "mon.default_disk_threshold"
            ),
            "multiplexer" to mapOf(
                "gestureType" to "mux.type",
                "prefixTmux" to "mux.prefix_tmux",
                "prefixScreen" to "mux.prefix_screen",
                "prefixZellij" to "mux.prefix_zellij",
                "prefixHerdr" to "mux.prefix_herdr"
            ),
            "accessibility" to mapOf(
                "highContrast" to "a11y.high_contrast",
                "largeTouchTargets" to "a11y.large_touch_targets",
                "screenReader" to "a11y.screen_reader"
            ),
            "paste" to mapOf(
                "service" to "paste.service",
                "microbinUrl" to "paste.microbin_url",
                "lenpasteUrl" to "paste.lenpaste_url",
                "stikkedUrl" to "paste.stikked_url",
                "pastebinUrl" to "paste.pastebin_url",
                "autoUrl" to "paste.auto_url",
                "cairnbinUrl" to "paste.cairnbin_url",
                "hastebinUrl" to "paste.hastebin_url",
                "dpasteUrl" to "paste.dpaste_url",
                "nullpointerUrl" to "paste.nullpointer_url",
                "termbinUrl" to "paste.termbin_url",
                "fallbackUrl" to "paste.fallback_url"
            ),
            "recording" to mapOf(
                "asciinemaServerUrl" to "asciinema.server_url",
                "autoTranscript" to "rec.auto_transcript",
                "includeCast" to "rec.include_cast",
                "videoQuality" to "rec.video_quality"
            ),
            "renewal" to mapOf(
                "remindersEnabled" to "renewal.reminders"
            ),
            "audit" to mapOf(
                "enabled" to "audit.enabled",
                "maxSizeMb" to "audit.max_size_mb",
                "maxAgeDays" to "audit.max_age_days",
                "logCommands" to "audit.commands",
                "logOutput" to "audit.output"
            ),
            "tasker" to mapOf(
                "enabled" to "tasker.enabled",
                "requireUnlock" to "tasker.require_unlock",
                "includeOutput" to "tasker.include_output",
                "logEvents" to "tasker.log_events",
                "commandTimeoutMs" to "tasker.command_timeout",
                "allowedConnections" to "tasker.allowed_connections"
            ),
            "logging" to mapOf(
                "debugLogging" to "log.debug",
                "debugLogLevel" to "log.debug_level",
                "logKeystrokeBytes" to "log.keystroke_bytes",
                "hostLogging" to "log.host",
                "hostLogMaxSizeMb" to "log.host_max_size_mb"
            ),
            "containers" to mapOf(
                "updateCheckEnabled" to "container.update_check_enabled",
                "updateAutoApply" to "container.update_auto_apply",
                "updateIntervalHours" to "container.update_interval_hours"
            )
        )

        internal fun defaultFields(category: String, manager: PreferenceManager): List<String> = SYNC_PREFERENCE_KEYS[category].orEmpty().filter { (_, key) -> !manager.isUserOverride(key) }.keys.toList()

        /**
         * Tombstone retention: 180 days. The window must comfortably exceed the longest
         * realistic device-offline gap — a peer offline for less than this still receives
         * the tombstone (it rides every payload until purged), so a purged delete cannot
         * be resurrected by that peer. 90 days covers a season of disuse; doubling it also
         * covers a spare device left in a drawer for half a year.
         */
        internal const val TOMBSTONE_RETENTION_MS: Long = 180L * 24 * 60 * 60 * 1000

        /** Cutoff for SyncTombstoneDao.purgeOlderThan — tombstones deleted before this instant are dropped. */
        internal fun tombstonePurgeCutoff(nowMs: Long): Long = nowMs - TOMBSTONE_RETENTION_MS
    }

    private val context: Context
    private val database: TabSSHDatabase
    private val preferenceManager: PreferenceManager
    private val metadataManager: SyncMetadataManager
    private val uiTextResolver by lazy { context.createUiTextResolver() }

    // Credential managers — resolved from Application singleton so that
    // every sync upload includes Keystore-backed secrets (passwords, tokens,
    // SSH key material) inside the AES-GCM encrypted sync envelope.
    private val app: TabSSHApplication?
        get() = context.applicationContext as? TabSSHApplication

    // Simple constructor for SAF sync
    constructor(context: Context) {
        this.context = context
        this.database = TabSSHDatabase.getDatabase(context)
        this.preferenceManager = PreferenceManager(context)
        this.metadataManager = SyncMetadataManager(context)
    }

    // Full constructor for advanced use
    constructor(
        context: Context,
        database: TabSSHDatabase,
        preferenceManager: PreferenceManager,
        metadataManager: SyncMetadataManager
    ) {
        this.context = context
        this.database = database
        this.preferenceManager = preferenceManager
        this.metadataManager = metadataManager
    }

    /**
     * Collect all data for sync (alias for collectAllSyncData)
     */
    suspend fun collectAll(): SyncDataPackage = collectAllSyncData()

    /** Enabled user-data scopes used to qualify the local encrypted base. */
    fun enabledSyncScopes(): Set<String> = buildSet {
        if (preferenceManager.isSyncConnectionsEnabled()) add("connections")
        if (preferenceManager.isSyncKeysEnabled()) add("keys")
        if (preferenceManager.isSyncThemesEnabled()) add("themes")
        if (preferenceManager.isSyncHostKeysEnabled()) add("host_keys")
        if (preferenceManager.isSyncWorkspacesEnabled()) add("workspaces")
        if (preferenceManager.isSyncSnippetsEnabled()) add("snippets")
        if (preferenceManager.isSyncIdentitiesEnabled()) add("identities")
        if (preferenceManager.isSyncGroupsEnabled()) add("groups")
        if (preferenceManager.isSyncHypervisorsEnabled()) add("hypervisors")
        if (preferenceManager.isSyncCertificatesEnabled()) add("certificates")
        if (preferenceManager.isSyncMacrosEnabled()) add("macros")
        if (preferenceManager.isSyncMonitorSlotsEnabled()) add("monitor_slots")
        if (preferenceManager.isSyncHypervisorAccountsEnabled()) add("hypervisor_accounts")
        if (preferenceManager.isSyncVncHostsEnabled()) add("vnc_hosts")
        if (preferenceManager.isSyncVncIdentitiesEnabled()) add("vnc_identities")
        if (preferenceManager.isSyncCloudAccountsEnabled()) add("cloud_accounts")
        if (preferenceManager.isSyncSettingsEnabled()) add("settings")
        if (preferenceManager.isSyncDashboardEnabled()) add("dashboard")
        if (preferenceManager.isSyncPortForwardsEnabled()) add("port_forwards")
        if (preferenceManager.isSyncNetworkRoutesEnabled()) add("network_routes")
        if (preferenceManager.isSyncContainersEnabled()) add("containers")
        if (preferenceManager.isSyncPaneGroupsEnabled()) add("pane_groups")
        if (preferenceManager.isSyncTelnetHostsEnabled()) add("telnet_hosts")
        if (preferenceManager.isSyncDomainsEnabled()) add("domains")
        if (preferenceManager.isSyncVpsHostsEnabled()) add("vps_hosts")
    }

    /**
     * Collect all data for sync
     */
    suspend fun collectAllSyncData(): SyncDataPackage = withContext(Dispatchers.IO) {
        Logger.d(TAG, "Collecting all sync data")

        // Each collection is gated on the corresponding user toggle so that
        // turning off a category in Sync Settings actually stops it from being
        // included in the sync payload.
        val syncConns = preferenceManager.isSyncConnectionsEnabled()
        val syncKeys = preferenceManager.isSyncKeysEnabled()
        val syncThemes = preferenceManager.isSyncThemesEnabled()
        val syncIdentities = preferenceManager.isSyncIdentitiesEnabled()
        val syncSnippets = preferenceManager.isSyncSnippetsEnabled()
        val syncSettings = preferenceManager.isSyncSettingsEnabled()
        val syncHostKeys = preferenceManager.isSyncHostKeysEnabled()
        val syncGroups = preferenceManager.isSyncGroupsEnabled()
        val syncWorkspaces = preferenceManager.isSyncWorkspacesEnabled()
        val syncMacros = preferenceManager.isSyncMacrosEnabled()
        val syncMonitorSlots = preferenceManager.isSyncMonitorSlotsEnabled()
        val syncHypervisors = preferenceManager.isSyncHypervisorsEnabled()
        val syncHypervisorAccounts = preferenceManager.isSyncHypervisorAccountsEnabled()
        val syncVncHosts = preferenceManager.isSyncVncHostsEnabled()
        val syncVncIdentities = preferenceManager.isSyncVncIdentitiesEnabled()
        val syncCloudAccounts = preferenceManager.isSyncCloudAccountsEnabled()
        val syncCertificates = preferenceManager.isSyncCertificatesEnabled()
        val syncDashboard = preferenceManager.isSyncDashboardEnabled()
        val syncPortForwards = preferenceManager.isSyncPortForwardsEnabled()
        val syncNetworkRoutes = preferenceManager.isSyncNetworkRoutesEnabled()
        val syncPaneGroups = preferenceManager.isSyncPaneGroupsEnabled()
        val syncContainers = preferenceManager.isSyncContainersEnabled()
        val syncTelnetHosts = preferenceManager.isSyncTelnetHostsEnabled()
        val syncDomains = preferenceManager.isSyncDomainsEnabled()
        val syncVpsHosts = preferenceManager.isSyncVpsHostsEnabled()

        val connections = if (syncConns) collectConnections() else emptyList()
        val keys = if (syncKeys) collectKeys() else emptyList()
        val themes = if (syncThemes) collectThemes() else emptyList()
        val preferences = if (syncSettings) collectPreferences() else emptyMap()
        val hostKeys = if (syncHostKeys) collectHostKeys() else emptyList()
        val workspaces = if (syncWorkspaces) collectWorkspaces() else emptyList()
        val snippets = if (syncSnippets) collectSnippets() else emptyList()
        val identities = if (syncIdentities) collectIdentities() else emptyList()
        val groups = if (syncGroups) collectGroups() else emptyList()
        val hypervisors = if (syncHypervisors) collectHypervisors() else emptyList()
        val certificates = if (syncCertificates) collectCertificates() else emptyList()
        val macros = if (syncMacros) collectMacros() else emptyList()
        val monitorSlots = if (syncMonitorSlots) collectMonitorSlots() else emptyList()
        val hypervisorAccounts = if (syncHypervisorAccounts) collectHypervisorAccounts() else emptyList()
        val vncHosts = if (syncVncHosts) collectVncHosts() else emptyList()
        val vncIdentities = if (syncVncIdentities) collectVncIdentities() else emptyList()
        val cloudAccounts = if (syncCloudAccounts) collectCloudAccounts() else emptyList()
        val dashboardConfig = if (syncDashboard) collectDashboardConfig() else emptyMap()
        val namedPrefFiles = if (syncSettings) collectNamedPreferenceFiles() else emptyMap()
        val portForwards = if (syncPortForwards) collectPortForwards() else emptyList()
        val networkRoutes = if (syncNetworkRoutes) collectNetworkRoutes() else emptyList()
        val paneGroups = if (syncPaneGroups) collectPaneGroups() else emptyList()
        val containerHosts = if (syncContainers) collectContainerHosts() else emptyList()
        val registryCredentials = if (syncContainers) collectRegistryCredentials() else emptyList()
        val composeStacks = if (syncContainers) collectComposeStacks() else emptyList()
        val singleContainerConfigs = if (syncContainers) collectSingleContainerConfigs() else emptyList()
        val containerAutoUpdatePolicies = if (syncContainers) collectContainerAutoUpdatePolicies() else emptyList()
        val telnetHosts = if (syncTelnetHosts) collectTelnetHosts() else emptyList()
        val domains = if (syncDomains) collectDomains() else emptyList()
        val vpsHosts = if (syncVpsHosts) collectVpsHosts() else emptyList()

        val itemCounts = SyncItemCounts(
            connections = connections.size,
            keys = keys.size,
            themes = themes.size,
            preferences = preferences.size,
            hostKeys = hostKeys.size,
            workspaces = workspaces.size,
            snippets = snippets.size,
            identities = identities.size,
            groups = groups.size,
            hypervisors = hypervisors.size,
            certificates = certificates.size,
            macros = macros.size,
            monitorSlots = monitorSlots.size,
            hypervisorAccounts = hypervisorAccounts.size,
            vncHosts = vncHosts.size,
            vncIdentities = vncIdentities.size,
            cloudAccounts = cloudAccounts.size,
            dashboard = dashboardConfig.size,
            portForwards = portForwards.size,
            networkRoutes = networkRoutes.size,
            paneGroups = paneGroups.size,
            containerHosts = containerHosts.size,
            registryCredentials = registryCredentials.size,
            composeStacks = composeStacks.size,
            singleContainerConfigs = singleContainerConfigs.size,
            containerAutoUpdatePolicies = containerAutoUpdatePolicies.size,
            telnetHosts = telnetHosts.size,
            domains = domains.size,
            vpsHosts = vpsHosts.size
        )

        val metadata = metadataManager.createSyncMetadata(itemCounts)
        val secrets = collectSecrets()
        val tombstones = collectTombstones()

        Logger.d(TAG, "Collected ${itemCounts.total()} items + ${tombstones.size} tombstones for sync")

        SyncDataPackage(
            connections = connections,
            keys = keys,
            themes = themes,
            preferences = preferences,
            hostKeys = hostKeys,
            metadata = metadata,
            workspaces = workspaces,
            snippets = snippets,
            identities = identities,
            groups = groups,
            hypervisors = hypervisors,
            certificates = certificates,
            macros = macros,
            monitorSlots = monitorSlots,
            hypervisorAccounts = hypervisorAccounts,
            vncHosts = vncHosts,
            vncIdentities = vncIdentities,
            cloudAccounts = cloudAccounts,
            dashboardConfig = dashboardConfig,
            namedPreferenceFiles = namedPrefFiles,
            portForwards = portForwards,
            networkRoutes = networkRoutes,
            paneGroups = paneGroups,
            containerHosts = containerHosts,
            registryCredentials = registryCredentials,
            composeStacks = composeStacks,
            singleContainerConfigs = singleContainerConfigs,
            containerAutoUpdatePolicies = containerAutoUpdatePolicies,
            telnetHosts = telnetHosts,
            domains = domains,
            vpsHosts = vpsHosts,
            secrets = secrets,
            tombstones = tombstones
        )
    }

    /** Audit 2026-05-16 — hypervisor credential metadata. The actual
     *  password lives in SecurePasswordManager under
     *  `hypervisor_account_${id}` and is NOT in the synced row, so the
     *  account row arrives "unlocked-by-design" on the destination device
     *  and the user enters the password once there. */
    private suspend fun collectHypervisorAccounts(): List<io.github.tabssh.storage.database.entities.HypervisorAccount> = try {
        database.hypervisorAccountDao().getAllAccountsList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "hypervisor accounts", e)
    }

    /** Wave 13 — direct VNC host rows. No secrets; all columns are safe to sync. */
    private suspend fun collectVncHosts(): List<io.github.tabssh.storage.database.entities.VncHost> = try {
        database.vncHostDao().getAllHostsList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "VNC hosts", e)
    }

    /** Wave 13 — VNC identity metadata. Password remains Keystore-bound on each
     *  device under `vnc_identity_${id}` and is NOT in this row. */
    private suspend fun collectVncIdentities(): List<io.github.tabssh.storage.database.entities.VncIdentity> = try {
        database.vncIdentityDao().getAllIdentitiesList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "VNC identities", e)
    }

    private suspend fun collectHypervisors(): List<io.github.tabssh.storage.database.entities.HypervisorProfile> = try {
        database.hypervisorDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "hypervisors", e)
    }

    private suspend fun collectCertificates(): List<io.github.tabssh.storage.database.entities.TrustedCertificate> = try {
        database.certificateDao().getAllCertificates().first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "certificates", e)
    }

    private suspend fun collectSnippets(): List<io.github.tabssh.storage.database.entities.Snippet> = try {
        database.snippetDao().getAllSnippets().first()
            .filterNot { io.github.tabssh.storage.snippets.BuiltInSnippets.isBuiltIn(it.id) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "snippets", e)
    }

    private suspend fun collectIdentities(): List<io.github.tabssh.storage.database.entities.Identity> = try {
        database.identityDao().getAllIdentitiesList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "identities", e)
    }

    private suspend fun collectGroups(): List<io.github.tabssh.storage.database.entities.ConnectionGroup> = try {
        database.connectionGroupDao().getAllGroups().first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "groups", e)
    }

    /** Wave 5.3 — collect Workspace rows. CloudAccount is intentionally
     *  NOT collected: its encrypted token is per-device hardware-keystore-bound
     *  via SecurePasswordManager, so a synced row without the matching token
     *  would be unusable on the destination device. */
    private suspend fun collectWorkspaces(): List<io.github.tabssh.storage.database.entities.Workspace> = try {
        database.workspaceDao().getAll()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "workspaces", e)
    }

    /** Saved SSH port-forward rules. No secrets; all columns are safe to sync. */
    private suspend fun collectPortForwards(): List<io.github.tabssh.storage.database.entities.PortForward> = try {
        database.portForwardDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "port forwards", e)
    }

    /** Direct Telnet hosts use their dedicated entity. Password
     *  (when saved) stays Keystore-bound under the bare host id and travels via the
     *  secrets map only (see collectSecrets' `telnet_pw_` block). */
    private suspend fun collectTelnetHosts(): List<io.github.tabssh.storage.database.entities.TelnetHost> = try {
        database.telnetHostDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "telnet hosts", e)
    }

    /** Reusable network routes (proxies and SSH jump hosts). No secrets; all columns are safe to sync. */
    private suspend fun collectNetworkRoutes(): List<io.github.tabssh.storage.database.entities.NetworkRoute> = try {
        database.networkRouteDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "network routes", e)
    }

    /** Saved pane groups (tiled multi-connection layouts). No secrets; all columns are safe to sync. */
    private suspend fun collectPaneGroups(): List<io.github.tabssh.storage.database.entities.PaneGroup> = try {
        database.paneGroupDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "pane groups", e)
    }

    /** Tracker: domain registrations (Domain_List.csv round-trip). No secrets; all columns are safe to sync. */
    private suspend fun collectDomains(): List<io.github.tabssh.storage.database.entities.Domain> = try {
        database.domainDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "domains", e)
    }

    /** Tracker: VPS/hosting instances (VPS.md round-trip). No secrets; all columns are safe to sync. */
    private suspend fun collectVpsHosts(): List<io.github.tabssh.storage.database.entities.VpsHost> = try {
        database.vpsHostDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "VPS hosts", e)
    }

    /** Container host connection profiles. Custom-endpoint password travels via secrets. */
    private suspend fun collectContainerHosts(): List<io.github.tabssh.storage.database.entities.ContainerHost> = try {
        database.containerHostDao().getAllList().map { it.forSync() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "container hosts", e)
    }

    /** Private registry credential metadata. The secret itself travels via secrets. */
    private suspend fun collectRegistryCredentials(): List<io.github.tabssh.storage.database.entities.RegistryCredential> = try {
        database.registryCredentialDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "registry credentials", e)
    }

    /** Compose stack definitions tracked per container host. No secrets. */
    private suspend fun collectComposeStacks(): List<io.github.tabssh.storage.database.entities.ComposeStack> = try {
        database.composeStackDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "compose stacks", e)
    }

    /** Single-container run configs tracked per container host. No secrets. */
    private suspend fun collectSingleContainerConfigs(): List<io.github.tabssh.storage.database.entities.SingleContainerConfig> = try {
        database.singleContainerConfigDao().getAllList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "single-container configs", e)
    }

    /** Container/stack auto-update policies — user config, not audit data. */
    private suspend fun collectContainerAutoUpdatePolicies(): List<io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy> = try {
        database.containerAutoUpdatePolicyDao().getAllList().map { it.forSync() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "container auto-update policies", e)
    }

    /** Wave 11 — command macros (reusable multi-step sequences). */
    private suspend fun collectMacros(): List<io.github.tabssh.storage.database.entities.Macro> = try {
        database.macroDao().getAllMacrosList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "macros", e)
    }

    /** Wave 11 — per-host monitoring configuration (alert thresholds, intervals).
     *  MonitorSlot has no modifiedAt column so full-table sync is used. */
    private suspend fun collectMonitorSlots(): List<io.github.tabssh.storage.database.entities.MonitorSlot> = try {
        database.monitorSlotDao().getAllSlots().first().map { it.forSync() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "monitor slots", e)
    }

    /**
     * Named SharedPreferences files with user data that lives outside both the
     * Room DB and the default preference store. Backed up already — they sync
     * too, so a second device does not silently lose sort orders, saved cluster
     * commands, or snippet variable recall.
     */
    private fun collectNamedPreferenceFiles(): Map<String, Map<String, JsonObject>> {
        val out = mutableMapOf<String, Map<String, JsonObject>>()
        NAMED_PREF_FILES.forEach { name ->
            try {
                val sp = io.github.tabssh.storage.preferences.NamedPreferences.open(context, name)
                val values = SharedPrefsCodec.encodeAll(sp)
                if (values.isNotEmpty()) out[name] = values
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to collect SharedPreferences file $name: ${e.message}")
            }
        }
        return out
    }

    /** Dashboard groups and host-membership keys from the `multi_host_dashboard`
     *  SharedPreferences file. Values are type-tagged because the file mixes
     *  string blobs with a Boolean collapse flag. */
    private fun collectDashboardConfig(): Map<String, JsonObject> = try {
        val sp = io.github.tabssh.storage.preferences.NamedPreferences.open(context, "multi_host_dashboard")
        SharedPrefsCodec.encodeAll(sp)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to collect dashboard config", e)
        emptyMap()
    }

    /** Wave 14 — cloud provider account metadata rows. Token lives in
     *  SecurePasswordManager under `cloud_token_${id}` and is captured by
     *  [collectSecrets]. */
    private suspend fun collectCloudAccounts(): List<io.github.tabssh.storage.database.entities.CloudAccount> = try {
        database.cloudAccountDao().getAll()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "cloud accounts", e)
    }

    /**
     * Collect data changed since timestamp
     */
    suspend fun collectChangedSince(timestamp: Long): SyncDataPackage = withContext(Dispatchers.IO) {
        Logger.d(TAG, "Collecting data changed since: $timestamp")

        val syncConns = preferenceManager.isSyncConnectionsEnabled()
        val syncKeys = preferenceManager.isSyncKeysEnabled()
        val syncThemes = preferenceManager.isSyncThemesEnabled()
        val syncIdentities = preferenceManager.isSyncIdentitiesEnabled()
        val syncSnippets = preferenceManager.isSyncSnippetsEnabled()
        val syncSettings = preferenceManager.isSyncSettingsEnabled()
        val syncHostKeys = preferenceManager.isSyncHostKeysEnabled()
        val syncGroups = preferenceManager.isSyncGroupsEnabled()
        val syncWorkspaces = preferenceManager.isSyncWorkspacesEnabled()
        val syncMacros = preferenceManager.isSyncMacrosEnabled()
        val syncMonitorSlots = preferenceManager.isSyncMonitorSlotsEnabled()
        val syncHypervisors = preferenceManager.isSyncHypervisorsEnabled()
        val syncHypervisorAccounts = preferenceManager.isSyncHypervisorAccountsEnabled()
        val syncVncHosts = preferenceManager.isSyncVncHostsEnabled()
        val syncVncIdentities = preferenceManager.isSyncVncIdentitiesEnabled()
        val syncCloudAccounts = preferenceManager.isSyncCloudAccountsEnabled()
        val syncCertificates = preferenceManager.isSyncCertificatesEnabled()
        val syncDashboard = preferenceManager.isSyncDashboardEnabled()
        val syncPortForwards = preferenceManager.isSyncPortForwardsEnabled()
        val syncNetworkRoutes = preferenceManager.isSyncNetworkRoutesEnabled()
        val syncPaneGroups = preferenceManager.isSyncPaneGroupsEnabled()
        val syncContainers = preferenceManager.isSyncContainersEnabled()
        val syncTelnetHosts = preferenceManager.isSyncTelnetHostsEnabled()
        val syncDomains = preferenceManager.isSyncDomainsEnabled()
        val syncVpsHosts = preferenceManager.isSyncVpsHostsEnabled()

        val connections = if (syncConns) collectConnections().filter { it.modifiedAt > timestamp } else emptyList()
        val keys = if (syncKeys) collectKeys().filter { it.modifiedAt > timestamp } else emptyList()
        val themes = if (syncThemes) collectThemes().filter { it.modifiedAt > timestamp } else emptyList()
        val hostKeys = if (syncHostKeys) collectHostKeys().filter { it.modifiedAt > timestamp } else emptyList()
        val workspaces = if (syncWorkspaces) collectWorkspaces().filter { it.modifiedAt > timestamp } else emptyList()
        val snippets = if (syncSnippets) collectSnippets().filter { it.modifiedAt > timestamp } else emptyList()
        val identities = if (syncIdentities) collectIdentities().filter { it.modifiedAt > timestamp } else emptyList()
        val groups = if (syncGroups) collectGroups().filter { it.modifiedAt > timestamp } else emptyList()
        // Wave 7.1 — neither HypervisorProfile nor TrustedCertificate has a
        // modifiedAt column. They're low-volume tables (a few rows per user)
        // so include them all in delta payloads — cheap, never wrong.
        val hypervisors = if (syncHypervisors) collectHypervisors() else emptyList()
        val certificates = if (syncCertificates) collectCertificates() else emptyList()
        // Wave 11 — Macro has modifiedAt; MonitorSlot does not (low-volume, always include in full).
        val macros = if (syncMacros) collectMacros().filter { it.modifiedAt > timestamp } else emptyList()
        val monitorSlots = if (syncMonitorSlots) collectMonitorSlots() else emptyList()
        val hypervisorAccounts = if (syncHypervisorAccounts) {
            collectHypervisorAccounts().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        // Wave 13 — both tables have modifiedAt; delta-filter them.
        val vncHosts = if (syncVncHosts) collectVncHosts().filter { it.modifiedAt > timestamp } else emptyList()
        val vncIdentities = if (syncVncIdentities) collectVncIdentities().filter { it.modifiedAt > timestamp } else emptyList()
        // Wave 14 — CloudAccount has no modifiedAt column; always include all rows (low-volume).
        val cloudAccounts = if (syncCloudAccounts) collectCloudAccounts() else emptyList()
        // Dashboard — SharedPrefs has no per-key timestamp; include all keys when enabled.
        val dashboardConfig = if (syncDashboard) collectDashboardConfig() else emptyMap()
        // PortForward has modifiedAt; delta-filter it like the other simple entities.
        val portForwards = if (syncPortForwards) {
            collectPortForwards().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        // NetworkRoute has modifiedAt; delta-filter it like the other simple entities.
        val networkRoutes = if (syncNetworkRoutes) {
            collectNetworkRoutes().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        // PaneGroup has modifiedAt; delta-filter it like the other simple entities.
        val paneGroups = if (syncPaneGroups) {
            collectPaneGroups().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        // ContainerHost/RegistryCredential/ContainerAutoUpdatePolicy have no modifiedAt
        // column — low-volume, always include in full like HypervisorProfile above.
        // ComposeStack/SingleContainerConfig have updatedAt, so delta-filter them.
        val containerHosts = if (syncContainers) collectContainerHosts() else emptyList()
        val registryCredentials = if (syncContainers) collectRegistryCredentials() else emptyList()
        val composeStacks = if (syncContainers) {
            collectComposeStacks().filter { it.updatedAt > timestamp }
        } else {
            emptyList()
        }
        val singleContainerConfigs = if (syncContainers) {
            collectSingleContainerConfigs().filter { it.updatedAt > timestamp }
        } else {
            emptyList()
        }
        val containerAutoUpdatePolicies = if (syncContainers) collectContainerAutoUpdatePolicies() else emptyList()
        // TelnetHost has modifiedAt; delta-filter it like the other simple entities.
        val telnetHosts = if (syncTelnetHosts) {
            collectTelnetHosts().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        // Domain/VpsHost have modifiedAt; delta-filter them like the other simple entities.
        val domains = if (syncDomains) {
            collectDomains().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }
        val vpsHosts = if (syncVpsHosts) {
            collectVpsHosts().filter { it.modifiedAt > timestamp }
        } else {
            emptyList()
        }

        val preferences = if (syncSettings && hasPreferencesChanged(timestamp)) {
            collectPreferences()
        } else {
            emptyMap()
        }
        // Named SharedPreferences files have no per-key timestamp — include all
        // keys whenever settings sync is on, same policy as the dashboard.
        val namedPrefFiles = if (syncSettings) collectNamedPreferenceFiles() else emptyMap()

        val itemCounts = SyncItemCounts(
            connections = connections.size,
            keys = keys.size,
            themes = themes.size,
            preferences = preferences.size,
            hostKeys = hostKeys.size,
            workspaces = workspaces.size,
            snippets = snippets.size,
            identities = identities.size,
            groups = groups.size,
            hypervisors = hypervisors.size,
            certificates = certificates.size,
            macros = macros.size,
            monitorSlots = monitorSlots.size,
            hypervisorAccounts = hypervisorAccounts.size,
            vncHosts = vncHosts.size,
            vncIdentities = vncIdentities.size,
            cloudAccounts = cloudAccounts.size,
            dashboard = dashboardConfig.size,
            portForwards = portForwards.size,
            networkRoutes = networkRoutes.size,
            paneGroups = paneGroups.size,
            containerHosts = containerHosts.size,
            registryCredentials = registryCredentials.size,
            composeStacks = composeStacks.size,
            singleContainerConfigs = singleContainerConfigs.size,
            containerAutoUpdatePolicies = containerAutoUpdatePolicies.size,
            telnetHosts = telnetHosts.size,
            domains = domains.size,
            vpsHosts = vpsHosts.size
        )

        val metadata = metadataManager.createSyncMetadata(itemCounts)
        val secrets = collectSecrets()
        // Tombstones are never delta-filtered: a deletion must propagate on
        // every sync until every peer has seen it, and rows are purged by age
        // (purgeOlderThan), not by "changed since last sync".
        val tombstones = collectTombstones()

        Logger.d(TAG, "Collected ${itemCounts.total()} changed items + ${tombstones.size} tombstones")

        SyncDataPackage(
            connections = connections,
            keys = keys,
            themes = themes,
            preferences = preferences,
            hostKeys = hostKeys,
            metadata = metadata,
            workspaces = workspaces,
            snippets = snippets,
            identities = identities,
            groups = groups,
            hypervisors = hypervisors,
            certificates = certificates,
            macros = macros,
            monitorSlots = monitorSlots,
            hypervisorAccounts = hypervisorAccounts,
            vncHosts = vncHosts,
            vncIdentities = vncIdentities,
            cloudAccounts = cloudAccounts,
            dashboardConfig = dashboardConfig,
            namedPreferenceFiles = namedPrefFiles,
            portForwards = portForwards,
            networkRoutes = networkRoutes,
            paneGroups = paneGroups,
            containerHosts = containerHosts,
            registryCredentials = registryCredentials,
            composeStacks = composeStacks,
            singleContainerConfigs = singleContainerConfigs,
            containerAutoUpdatePolicies = containerAutoUpdatePolicies,
            telnetHosts = telnetHosts,
            domains = domains,
            vpsHosts = vpsHosts,
            secrets = secrets,
            tombstones = tombstones
        )
    }

    // ---------------------------------------------------------------------
    // H6 — soft-delete tombstones
    //
    // A deletion only propagates if the peer applying our payload is told the
    // row is gone; the upload-only union would otherwise resurrect it. Two
    // sources feed the payload:
    //   1. Explicit tombstones recorded at each delete site (TombstoneRecorder).
    //   2. A diff-at-collect backstop that compares current live keys against
    //      the sync_shadow baseline and tombstones anything that vanished
    //      without an explicit record (best-effort safety net).
    // Only sync-enabled categories contribute — a disabled category is never
    // tombstoned. The shadow baseline is refreshed by snapshotState() AFTER a
    // successful apply, never mid-cycle.
    // ---------------------------------------------------------------------

    /** Every tombstone-eligible entity type, paired with its sync toggle. */
    private fun enabledTombstoneTypes(): Set<String> {
        val out = mutableSetOf<String>()
        // Secrets carry no category toggle of their own: each alias family is
        // gated individually at apply time by SyncDataApplier.isSecretAliasEnabled.
        out += TombstoneRecorder.SECRET
        if (preferenceManager.isSyncConnectionsEnabled()) {
            out += TombstoneRecorder.CONNECTION
        }
        if (preferenceManager.isSyncKeysEnabled()) {
            out += TombstoneRecorder.KEY
        }
        if (preferenceManager.isSyncThemesEnabled()) {
            out += TombstoneRecorder.THEME
        }
        if (preferenceManager.isSyncHostKeysEnabled()) {
            out += TombstoneRecorder.HOST_KEY
        }
        if (preferenceManager.isSyncWorkspacesEnabled()) {
            out += TombstoneRecorder.WORKSPACE
        }
        if (preferenceManager.isSyncSnippetsEnabled()) {
            out += TombstoneRecorder.SNIPPET
        }
        if (preferenceManager.isSyncIdentitiesEnabled()) {
            out += TombstoneRecorder.IDENTITY
        }
        if (preferenceManager.isSyncGroupsEnabled()) {
            out += TombstoneRecorder.GROUP
        }
        if (preferenceManager.isSyncHypervisorsEnabled()) {
            out += TombstoneRecorder.HYPERVISOR
        }
        if (preferenceManager.isSyncCertificatesEnabled()) {
            out += TombstoneRecorder.CERTIFICATE
        }
        if (preferenceManager.isSyncMacrosEnabled()) {
            out += TombstoneRecorder.MACRO
        }
        if (preferenceManager.isSyncMonitorSlotsEnabled()) {
            out += TombstoneRecorder.MONITOR_SLOT
        }
        if (preferenceManager.isSyncHypervisorAccountsEnabled()) {
            out += TombstoneRecorder.HYPERVISOR_ACCOUNT
        }
        if (preferenceManager.isSyncVncHostsEnabled()) {
            out += TombstoneRecorder.VNC_HOST
        }
        if (preferenceManager.isSyncVncIdentitiesEnabled()) {
            out += TombstoneRecorder.VNC_IDENTITY
        }
        if (preferenceManager.isSyncCloudAccountsEnabled()) {
            out += TombstoneRecorder.CLOUD_ACCOUNT
        }
        if (preferenceManager.isSyncPortForwardsEnabled()) {
            out += TombstoneRecorder.PORT_FORWARD
        }
        if (preferenceManager.isSyncNetworkRoutesEnabled()) {
            out += TombstoneRecorder.NETWORK_ROUTE
        }
        if (preferenceManager.isSyncPaneGroupsEnabled()) {
            out += TombstoneRecorder.PANE_GROUP
        }
        if (preferenceManager.isSyncContainersEnabled()) {
            out += TombstoneRecorder.CONTAINER_HOST
            out += TombstoneRecorder.REGISTRY_CREDENTIAL
            out += TombstoneRecorder.COMPOSE_STACK
            out += TombstoneRecorder.SINGLE_CONTAINER_CONFIG
            out += TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY
        }
        if (preferenceManager.isSyncTelnetHostsEnabled()) {
            out += TombstoneRecorder.TELNET_HOST
        }
        if (preferenceManager.isSyncDomainsEnabled()) {
            out += TombstoneRecorder.DOMAIN
        }
        if (preferenceManager.isSyncVpsHostsEnabled()) {
            out += TombstoneRecorder.VPS_HOST
        }
        if (preferenceManager.isSyncSettingsEnabled()) out += TombstoneRecorder.NAMED_PREFERENCE
        if (preferenceManager.isSyncDashboardEnabled()) out += TombstoneRecorder.DASHBOARD
        return out
    }

    /** Current stable cross-device keys for one entity type. Matches the keys
     *  used by TombstoneRecorder at the delete sites so live/shadow/tombstone
     *  all speak the same key space. */
    private suspend fun liveKeys(type: String): List<String> = when (type) {
        TombstoneRecorder.CONNECTION -> collectConnections().map { it.id }

        TombstoneRecorder.KEY -> collectKeys().map { it.keyId }

        TombstoneRecorder.THEME -> collectThemes().map { it.themeId }

        TombstoneRecorder.HOST_KEY -> collectHostKeys().map { it.id }

        TombstoneRecorder.WORKSPACE -> collectWorkspaces().map { it.id }

        TombstoneRecorder.SNIPPET -> collectSnippets().map { it.id }

        TombstoneRecorder.IDENTITY -> collectIdentities().map { it.id }

        TombstoneRecorder.GROUP -> collectGroups().map { it.id }

        TombstoneRecorder.HYPERVISOR -> collectHypervisors().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.CERTIFICATE -> collectCertificates().map { it.id }

        TombstoneRecorder.MACRO -> collectMacros().map { it.id }

        TombstoneRecorder.MONITOR_SLOT -> collectMonitorSlots().map { it.id }

        TombstoneRecorder.HYPERVISOR_ACCOUNT -> collectHypervisorAccounts().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.VNC_HOST -> collectVncHosts().map { it.id }

        TombstoneRecorder.VNC_IDENTITY -> collectVncIdentities().map { it.id }

        TombstoneRecorder.CLOUD_ACCOUNT -> collectCloudAccounts().map { it.id }

        TombstoneRecorder.PORT_FORWARD -> collectPortForwards().map { it.id }

        TombstoneRecorder.NETWORK_ROUTE -> collectNetworkRoutes().map { it.id }

        TombstoneRecorder.PANE_GROUP -> collectPaneGroups().map { it.id }

        TombstoneRecorder.CONTAINER_HOST -> collectContainerHosts().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.REGISTRY_CREDENTIAL -> collectRegistryCredentials().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.COMPOSE_STACK -> collectComposeStacks().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.SINGLE_CONTAINER_CONFIG -> collectSingleContainerConfigs().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY -> collectContainerAutoUpdatePolicies().map { TombstoneRecorder.naturalKey(it) }

        TombstoneRecorder.TELNET_HOST -> collectTelnetHosts().map { it.id }

        TombstoneRecorder.DOMAIN -> collectDomains().map { it.id }

        TombstoneRecorder.VPS_HOST -> collectVpsHosts().map { it.id }

        TombstoneRecorder.NAMED_PREFERENCE -> collectNamedPreferenceFiles()
            .flatMap { (file, values) -> values.keys.map { "$file/$it" } }

        TombstoneRecorder.DASHBOARD -> collectDashboardConfig().keys.toList()

        TombstoneRecorder.SECRET -> liveSecretAliases()

        else -> emptyList()
    }

    /**
     * Every sync wire alias for which this device currently holds a secret,
     * ungated — the per-family sync toggles decide what is *sent*, but the live
     * set must reflect reality or the backstop would tombstone a credential
     * merely because its category is switched off.
     *
     * Throws when the Keystore is unreachable so the caller skips the type
     * rather than mistaking "cannot read" for "everything was deleted".
     */
    private suspend fun liveSecretAliases(): List<String> {
        val pm = app?.securePasswordManager
            ?: throw IllegalStateException("SecurePasswordManager unavailable — secret live set unknown")
        val out = mutableListOf<String>()
        // Alias families whose Keystore alias IS the wire alias.
        val wirePrefixes = listOf(
            "identity_", "hypervisor_", "hypervisor_account_",
            "oci_private_key_account_", "oci_passphrase_account_",
            "vnc_identity_", "vnc_host_", "cloud_token_",
            "key_passphrase_", "container_host_", "registry_credential_"
        )
        pm.storedAliases().forEach { alias ->
            if (wirePrefixes.any { alias.startsWith(it) }) {
                out += alias
            }
        }
        // Connection passwords: Keystore alias is the bare connection id, so it
        // is only recognisable by cross-referencing the connection table.
        database.connectionDao().getAllConnections().first().forEach { c ->
            if (pm.hasStoredPassword(c.id)) {
                out += "conn_pw_${c.id}"
            }
        }
        // SSH private key material lives in KeyStorage, not SecurePasswordManager.
        database.keyDao().getAllKeys().first().forEach { key -> out += "ssh_key_${key.keyId}" }
        return out
    }

    /** Backstop: for each enabled type, tombstone any key present in the shadow
     *  baseline but no longer live. Uses recordIfAbsent so an accurate explicit
     *  tombstone (correct deletedAt) is never clobbered. Does NOT refresh the
     *  shadow — that happens post-apply via snapshotState(). */
    private suspend fun runBackstop(enabled: Set<String>) {
        val tombDao = database.syncTombstoneDao()
        val shadowDao = database.syncShadowDao()
        val deviceId = metadataManager.getDeviceId()
        val now = System.currentTimeMillis()
        for (type in enabled) {
            try {
                val live = liveKeys(type).toSet()
                val shadow = shadowDao.getKeys(type).toSet()
                val vanished = shadow - live
                for (key in vanished) {
                    tombDao.recordIfAbsent(SyncTombstone(type, key, now, deviceId))
                }
                if (vanished.isNotEmpty()) {
                    Logger.d(TAG, "Backstop tombstoned ${vanished.size} vanished $type row(s)")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Backstop failed for type=$type: ${e.message}")
            }
        }
    }

    /** Run the backstop, then return every tombstone for a sync-enabled type. */
    private suspend fun collectTombstones(): List<SyncTombstone> = try {
        val enabled = enabledTombstoneTypes()
        runBackstop(enabled)
        database.syncTombstoneDao().getAll().filter { it.entityType in enabled }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "tombstones", e)
    }

    /**
     * Drops tombstones older than [TOMBSTONE_RETENTION_MS]. Call only after a
     * successful merge+upload: collect runs before purge, so the payload just
     * uploaded still carries every tombstone and each purged row has been
     * offered to the shared store for the full retention window first.
     */
    suspend fun purgeExpiredTombstones() = withContext(Dispatchers.IO) {
        try {
            database.syncTombstoneDao().purgeOlderThan(tombstonePurgeCutoff(System.currentTimeMillis()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Purge is maintenance — a failure must not turn an otherwise successful sync into an error.
            Logger.w(TAG, "Tombstone purge failed: ${e.message}")
        }
    }

    /** Refresh the shadow baseline to the current live keys for every
     *  tombstone-eligible type. MUST be called only AFTER a successful
     *  merge+apply, so the next backstop diff is taken against post-apply
     *  reality. Never call mid-cycle. */
    suspend fun snapshotState() = withContext(Dispatchers.IO) {
        val shadowDao = database.syncShadowDao()
        val allTypes = listOf(
            TombstoneRecorder.CONNECTION, TombstoneRecorder.KEY, TombstoneRecorder.THEME,
            TombstoneRecorder.HOST_KEY, TombstoneRecorder.WORKSPACE, TombstoneRecorder.SNIPPET,
            TombstoneRecorder.IDENTITY, TombstoneRecorder.GROUP, TombstoneRecorder.HYPERVISOR,
            TombstoneRecorder.CERTIFICATE, TombstoneRecorder.MACRO, TombstoneRecorder.MONITOR_SLOT,
            TombstoneRecorder.HYPERVISOR_ACCOUNT, TombstoneRecorder.VNC_HOST,
            TombstoneRecorder.VNC_IDENTITY, TombstoneRecorder.CLOUD_ACCOUNT,
            TombstoneRecorder.PORT_FORWARD, TombstoneRecorder.NETWORK_ROUTE,
            TombstoneRecorder.PANE_GROUP,
            TombstoneRecorder.CONTAINER_HOST,
            TombstoneRecorder.REGISTRY_CREDENTIAL, TombstoneRecorder.COMPOSE_STACK,
            TombstoneRecorder.SINGLE_CONTAINER_CONFIG, TombstoneRecorder.CONTAINER_AUTO_UPDATE_POLICY,
            TombstoneRecorder.TELNET_HOST,
            TombstoneRecorder.DOMAIN, TombstoneRecorder.VPS_HOST,
            TombstoneRecorder.SECRET
        )
        for (type in allTypes) {
            try {
                val rows = liveKeys(type).map { SyncShadow(type, it) }
                shadowDao.clearType(type)
                if (rows.isNotEmpty()) shadowDao.putAll(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "snapshotState failed for type=$type: ${e.message}")
            }
        }
    }

    // Hash of every synced secret as it is now, for the base snapshot's three-way secret rule.
    suspend fun currentSecretHashes(): Map<String, String> = collectSecrets().mapValues { (_, v) -> io.github.tabssh.sync.merge.SecretHashes.of(v) }

    /*
     * Collect all Keystore-backed credentials.
     *
     * Returns a flat map of alias → plaintext value. SSH private key bytes are
     * base64-encoded and stored under key "ssh_key_{keyId}". The map is empty
     * when neither SecurePasswordManager nor KeyStorage is accessible (e.g. in
     * unit tests). Values are plaintext because the sync payload is AES-GCM
     * encrypted before it leaves the device.
     *
     * Unlike the backup exporter (which always exports everything), each
     * alias family here is gated by the sync toggle that owns its category —
     * a credential whose category is excluded from sync must not leak into
     * the sync payload even though it always belongs in a backup.
     */
    private suspend fun collectSecrets(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val pm: SecurePasswordManager? = app?.securePasswordManager
        val ks: KeyStorage? = app?.keyStorage
        val syncIdentities = preferenceManager.isSyncIdentitiesEnabled()
        val syncConnections = preferenceManager.isSyncConnectionsEnabled()
        val syncKeys = preferenceManager.isSyncKeysEnabled()
        val syncHypervisors = preferenceManager.isSyncHypervisorsEnabled()
        val syncHypervisorAccounts = preferenceManager.isSyncHypervisorAccountsEnabled()
        val syncVncHosts = preferenceManager.isSyncVncHostsEnabled()
        val syncVncIdentities = preferenceManager.isSyncVncIdentitiesEnabled()
        val syncCloudAccounts = preferenceManager.isSyncCloudAccountsEnabled()
        val syncContainers = preferenceManager.isSyncContainersEnabled()
        val syncTelnetHosts = preferenceManager.isSyncTelnetHostsEnabled()
        try {
            if (pm != null) {
                // Identity passwords — alias: identity_{id}
                if (syncIdentities) {
                    database.identityDao().getAllIdentitiesList().forEach { id ->
                        pm.retrievePassword("identity_${id.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["identity_${id.id}"] = it }
                    }
                }

                // Per-host hypervisor passwords (no linked account)
                if (syncHypervisors) {
                    database.hypervisorDao().getAllList()
                        .filter { it.accountId == null }
                        .forEach { h ->
                            pm.retrievePassword("hypervisor_${h.id}")
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { out["hypervisor_${h.id}"] = it }
                        }
                }

                // Hypervisor account passwords + OCI secrets
                if (syncHypervisorAccounts) {
                    database.hypervisorAccountDao().getAllAccountsList().forEach { a ->
                        pm.retrievePassword("hypervisor_account_${a.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["hypervisor_account_${a.id}"] = it }
                        pm.retrievePassword("oci_private_key_account_${a.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["oci_private_key_account_${a.id}"] = it }
                        pm.retrievePassword("oci_passphrase_account_${a.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["oci_passphrase_account_${a.id}"] = it }
                    }
                }

                // VNC identity passwords — alias: vnc_identity_{id}
                if (syncVncIdentities) {
                    database.vncIdentityDao().getAllIdentitiesList().forEach { vi ->
                        pm.retrievePassword("vnc_identity_${vi.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["vnc_identity_${vi.id}"] = it }
                    }
                }

                // VNC host passwords — alias: vnc_host_{id}
                if (syncVncHosts) {
                    database.vncHostDao().getAllHostsList().forEach { vh ->
                        pm.retrievePassword("vnc_host_${vh.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["vnc_host_${vh.id}"] = it }
                    }
                }

                // Cloud account tokens — alias: cloud_token_{id}
                if (syncCloudAccounts) {
                    database.cloudAccountDao().getAll().forEach { ca ->
                        pm.retrievePassword("cloud_token_${ca.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["cloud_token_${ca.id}"] = it }
                    }
                }

                // SSH key passphrases — alias: key_passphrase_{keyId}
                if (syncKeys) {
                    database.keyDao().getAllKeys().first().forEach { key ->
                        pm.retrievePassword("key_passphrase_${key.keyId}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["key_passphrase_${key.keyId}"] = it }
                    }
                }

                // Container host custom-endpoint passwords — alias: container_host_{id}
                if (syncContainers) {
                    database.containerHostDao().getAllList()
                        .filter { it.usesCustomEndpoint() }
                        .forEach { h ->
                            pm.retrievePassword("container_host_${h.id}")
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { out["container_host_${h.id}"] = it }
                        }
                }

                // Registry credential secrets — alias: registry_credential_{id}
                if (syncContainers) {
                    database.registryCredentialDao().getAllList().forEach { c ->
                        pm.retrievePassword("registry_credential_${c.id}")
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out["registry_credential_${c.id}"] = it }
                    }
                }

                // Connection passwords — the Keystore alias is the bare connection
                // id, which is what the SSH path reads. Wire alias: conn_pw_{id}.
                if (syncConnections) {
                    database.connectionDao().getAllConnections().first()
                        .filter { c -> c.getAuthTypeEnum() == io.github.tabssh.ssh.auth.AuthType.PASSWORD }
                        .forEach { c ->
                            pm.retrievePassword(c.id)
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { out["conn_pw_${c.id}"] = it }
                        }
                }

                // Telnet host passwords — the Keystore alias is the bare host id
                // (same convention as connections). Wire alias: telnet_pw_{id}.
                if (syncTelnetHosts) {
                    database.telnetHostDao().getAllList()
                        .filter { it.savePassword }
                        .forEach { th ->
                            pm.retrievePassword(th.id)
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { out["telnet_pw_${th.id}"] = it }
                        }
                }
            }

            // SSH private key JSch bytes — stored as "ssh_key_{keyId}"
            if (ks != null && syncKeys) {
                database.keyDao().getAllKeys().first().forEach { key ->
                    val bytes = ks.retrieveJSchBytes(key.keyId)
                    if (bytes != null) {
                        out["ssh_key_${key.keyId}"] = android.util.Base64.encodeToString(
                            bytes,
                            android.util.Base64.NO_WRAP
                        )
                    } else {
                        Logger.w(TAG, "No JSch bytes for key ${key.keyId} (${key.name}) — skipped in sync")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "collectSecrets failed: ${e.message}")
        }
        return out
    }

    /**
     * Collect connection profiles
     */
    private suspend fun collectConnections(): List<ConnectionProfile> = try {
        val connectionsFlow = database.connectionDao().getAllConnections()
        connectionsFlow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "connections", e)
    }

    /**
     * Collect SSH keys
     */
    private suspend fun collectKeys(): List<StoredKey> = try {
        val keysFlow = database.keyDao().getAllKeys()
        keysFlow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "keys", e)
    }

    /**
     * Collect themes
     */
    private suspend fun collectThemes(): List<ThemeDefinition> = try {
        val themesFlow = database.themeDao().getAllThemes()
        themesFlow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "themes", e)
    }

    /**
     * Collect host keys
     */
    private suspend fun collectHostKeys(): List<HostKeyEntry> = try {
        val hostKeysFlow = database.hostKeyDao().getAllHostKeys()
        hostKeysFlow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SyncCollectException(uiTextResolver, "host keys", e)
    }

    /**
     * Collect preferences as map.
     *
     * Each `collectXPreferences()` returns a `Map<String, Any>` with
     * mixed value types (Boolean / Int / Long / String). kotlinx.serialization
     * has no default serializer for `Any`, so we convert each map by
     * hand into a `JsonObject` of `JsonPrimitive`s — that's what was
     * silently failing the whole sync upload before.
     */
    private fun collectPreferences(): Map<String, JsonElement> {
        val prefs = mutableMapOf<String, JsonElement>()
        try {
            val categories = linkedMapOf(
                "general" to collectGeneralPreferences(),
                "cluster" to collectClusterPreferences(),
                "security" to collectSecurityPreferences(),
                "terminal" to collectTerminalPreferences(),
                "ui" to collectUIPreferences(),
                "connection" to collectConnectionPreferences(),
                "sync" to collectSyncPreferences(),
                "keyboard" to collectKeyboardPreferences(),
                "notifications" to collectNotificationPreferences(),
                "monitoring" to collectMonitoringPreferences(),
                "multiplexer" to collectMultiplexerPreferences(),
                "accessibility" to collectAccessibilityPreferences(),
                "paste" to collectPastePreferences(),
                "recording" to collectRecordingPreferences(),
                "renewal" to collectRenewalPreferences(),
                "audit" to collectAuditPreferences(),
                "tasker" to collectTaskerPreferences(),
                "logging" to collectLoggingPreferences(),
                "containers" to collectContainerPreferences()
            )
            categories.forEach { (category, values) ->
                val wire = anyMapToJsonObject(values)
                prefs[category] = JsonObject(
                    wire + (
                        "_defaultFields" to JsonArray(
                            defaultFields(category, preferenceManager).map { JsonPrimitive(it) }
                        )
                        )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to collect preferences", e)
        }
        return prefs
    }

    private fun anyMapToJsonObject(map: Map<String, Any?>): JsonObject = JsonObject(map.mapValues { (_, v) -> anyToJson(v) })

    private fun anyToJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    private fun collectGeneralPreferences(): Map<String, Any> = mapOf(
        "startupBehavior" to preferenceManager.getStartupBehavior(),
        "language" to preferenceManager.getLanguage()
    )

    private fun collectSecurityPreferences(): Map<String, Any> = mapOf(
        "passwordStorageLevel" to preferenceManager.getPasswordStorageLevel(),
        "requireBiometric" to preferenceManager.isRequireBiometricForSensitive(),
        "strictHostKeyChecking" to preferenceManager.isStrictHostKeyChecking(),
        "clearClipboardTimeout" to preferenceManager.getClearClipboardTimeout(),
        "autoLockEnabled" to preferenceManager.isAutoLockOnBackground(),
        "lockTimeout" to preferenceManager.getAutoLockTimeout(),
        "preventScreenshots" to preferenceManager.isPreventScreenshots(),
        "screenshotMode" to preferenceManager.getScreenshotMode()
    )

    private fun collectTerminalPreferences(): Map<String, Any> = mapOf(
        "theme" to preferenceManager.getTheme(),
        "fontSize" to preferenceManager.getFontSize(),
        "fontFamily" to preferenceManager.getFontFamily(),
        "cursorStyle" to preferenceManager.getCursorStyle(),
        "cursorBlink" to preferenceManager.isCursorBlinkEnabled(),
        "scrollbackLines" to preferenceManager.getScrollbackLines(),
        "terminalBell" to preferenceManager.isBellNotificationEnabled(),
        "lineSpacing" to preferenceManager.getLineSpacing(),
        "reverseScroll" to preferenceManager.isReverseScrollDirection(),
        "bellVibrate" to preferenceManager.isBellVibrate(),
        "bellVisual" to preferenceManager.isBellVisual(),
        "wordWrap" to preferenceManager.isWordWrap(),
        "copyOnSelect" to preferenceManager.isCopyOnSelect()
    )

    private fun collectUIPreferences(): Map<String, Any> = mapOf(
        "maxTabs" to preferenceManager.getMaxTabs(),
        "confirmTabClose" to preferenceManager.isConfirmTabClose(),
        "appTheme" to preferenceManager.getAppTheme(),
        "dynamicColors" to preferenceManager.isDynamicColors(),
        "fullscreenMode" to preferenceManager.isFullscreenMode(),
        "keepScreenOn" to preferenceManager.isKeepScreenOn()
    )

    private fun collectConnectionPreferences(): Map<String, Any> = mapOf(
        "defaultUsername" to preferenceManager.getDefaultUsername(),
        "defaultPort" to preferenceManager.getDefaultPort(),
        "connectTimeout" to preferenceManager.getConnectTimeout(),
        "autoReconnect" to preferenceManager.isAutoReconnect(),
        "compression" to preferenceManager.isCompressionEnabled(),
        "serverAliveIntervalSec" to preferenceManager.getServerAliveIntervalSec(),
        "x11ForwardingDefault" to preferenceManager.isX11ForwardingDefault(),
        "agentForwardingDefault" to preferenceManager.isAgentForwardingDefault(),
        "fileOpenSizeLimitMb" to preferenceManager.getFileOpenSizeLimitMb(),
        // Empty string means "no default route".
        "defaultRouteId" to (preferenceManager.getDefaultRouteId() ?: ""),
        "portKnockDefault" to preferenceManager.isPortKnockEnabledDefault()
    )

    private fun collectClusterPreferences(): Map<String, Any> = mapOf(
        "maxConcurrent" to preferenceManager.getClusterMaxConcurrent(),
        "timeoutMs" to preferenceManager.getClusterTimeoutMs()
    )

    private fun collectSyncPreferences(): Map<String, Any> = mapOf(
        "frequency" to preferenceManager.getSyncFrequency(),
        "wifiOnly" to preferenceManager.isSyncWifiOnly(),
        "onChangeEnabled" to preferenceManager.isSyncOnChangeEnabled(),
        "syncConnections" to preferenceManager.isSyncConnectionsEnabled(),
        "syncKeys" to preferenceManager.isSyncKeysEnabled(),
        "syncIdentities" to preferenceManager.isSyncIdentitiesEnabled(),
        "syncSnippets" to preferenceManager.isSyncSnippetsEnabled(),
        "syncSettings" to preferenceManager.isSyncSettingsEnabled(),
        "syncThemes" to preferenceManager.isSyncThemesEnabled(),
        "syncHostKeys" to preferenceManager.isSyncHostKeysEnabled(),
        "syncGroups" to preferenceManager.isSyncGroupsEnabled(),
        "syncWorkspaces" to preferenceManager.isSyncWorkspacesEnabled(),
        "syncMacros" to preferenceManager.isSyncMacrosEnabled(),
        "syncMonitorSlots" to preferenceManager.isSyncMonitorSlotsEnabled(),
        "syncHypervisors" to preferenceManager.isSyncHypervisorsEnabled(),
        "syncHypervisorAccounts" to preferenceManager.isSyncHypervisorAccountsEnabled(),
        "syncVncHosts" to preferenceManager.isSyncVncHostsEnabled(),
        "syncVncIdentities" to preferenceManager.isSyncVncIdentitiesEnabled(),
        "syncCloudAccounts" to preferenceManager.isSyncCloudAccountsEnabled(),
        "syncCertificates" to preferenceManager.isSyncCertificatesEnabled(),
        "syncDashboard" to preferenceManager.isSyncDashboardEnabled(),
        "syncPortForwards" to preferenceManager.isSyncPortForwardsEnabled(),
        "syncNetworkRoutes" to preferenceManager.isSyncNetworkRoutesEnabled(),
        "syncPaneGroups" to preferenceManager.isSyncPaneGroupsEnabled(),
        "syncContainers" to preferenceManager.isSyncContainersEnabled(),
        "syncTelnetHosts" to preferenceManager.isSyncTelnetHostsEnabled(),
        "syncDomains" to preferenceManager.isSyncDomainsEnabled(),
        "syncVpsHosts" to preferenceManager.isSyncVpsHostsEnabled()
    )

    /** Keyboard layout preferences — always included (layout is always meaningful if set). */
    private fun collectKeyboardPreferences(): Map<String, Any> {
        val out = mutableMapOf<String, Any>()
        out["rowCount"] = preferenceManager.getKeyboardRowCount()
        out["layoutVersion"] = preferenceManager.getKeyboardLayoutVersion()
        out["layoutCustomized"] = preferenceManager.isKeyboardLayoutCustomized()
        // Only include the JSON blob when the user has saved a custom layout.
        val layoutJson = preferenceManager.getKeyboardLayoutJson()
        if (!layoutJson.isNullOrEmpty()) out["layoutJson"] = layoutJson
        return out
    }

    /** Notification preferences include defaults so remote overrides can reset deterministically. */
    private fun collectNotificationPreferences(): Map<String, Any> {
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        return mapOf(
            "notifications_enabled" to prefs.getBoolean("notif.enabled", true),
            "show_connection_notifications" to prefs.getBoolean("notif.connection", true),
            "show_error_notifications" to prefs.getBoolean("notif.error", true),
            "show_file_transfer_notifications" to prefs.getBoolean("notif.file_transfer", true),
            "notification_vibrate" to prefs.getBoolean("notif.vibrate", true)
        )
    }

    /** Monitoring preferences include defaults so remote overrides can reset deterministically. */
    private fun collectMonitoringPreferences(): Map<String, Any> {
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        return mapOf(
            "monitoring_enabled" to prefs.getBoolean("mon.enabled", true),
            "monitoring_notifications_enabled" to prefs.getBoolean("mon.notifications_enabled", true),
            "monitoring_run_in_battery_saver" to prefs.getBoolean("mon.run_in_battery_saver", false),
            "monitoring_notify_down" to prefs.getBoolean("mon.notify_down", true),
            "monitoring_notify_recovery" to prefs.getBoolean("mon.notify_recovery", true),
            "monitoring_alert_cooldown_minutes" to (prefs.getString("mon.alert_cooldown_minutes", "60") ?: "60"),
            "monitoring_default_cpu_threshold" to prefs.getInt("mon.default_cpu_threshold", 85),
            "monitoring_default_memory_threshold" to prefs.getInt("mon.default_memory_threshold", 90),
            "monitoring_default_disk_threshold" to prefs.getInt("mon.default_disk_threshold", 80)
        )
    }

    private fun collectMultiplexerPreferences(): Map<String, Any> {
        val defaultPrefs = io.github.tabssh.storage.preferences.NamedPreferences.settings(context)
        return mapOf(
            "gestureType" to (defaultPrefs.getString("mux.type", "tmux") ?: "tmux"),
            "prefixTmux" to preferenceManager.getMultiplexerPrefix("tmux"),
            "prefixScreen" to preferenceManager.getMultiplexerPrefix("screen"),
            "prefixZellij" to preferenceManager.getMultiplexerPrefix("zellij"),
            "prefixHerdr" to preferenceManager.getMultiplexerPrefix("herdr")
        )
    }

    private fun collectAccessibilityPreferences(): Map<String, Any> = mapOf(
        "highContrast" to preferenceManager.isHighContrastMode(),
        "largeTouchTargets" to preferenceManager.isLargeTouchTargets(),
        "screenReader" to preferenceManager.isScreenReaderEnabled()
    )

    private fun collectPastePreferences(): Map<String, Any> = mapOf(
        "service" to preferenceManager.getPasteService(),
        "microbinUrl" to preferenceManager.getPasteMicrobinUrl(),
        "lenpasteUrl" to preferenceManager.getPasteLenpasteUrl(),
        "stikkedUrl" to preferenceManager.getPasteStikkedUrl(),
        "pastebinUrl" to preferenceManager.getPastebinUrl(),
        "autoUrl" to preferenceManager.getPasteUrl("auto"),
        "cairnbinUrl" to preferenceManager.getPasteUrl("cairnbin"),
        "hastebinUrl" to preferenceManager.getPasteUrl("hastebin"),
        "dpasteUrl" to preferenceManager.getPasteUrl("dpaste"),
        "nullpointerUrl" to preferenceManager.getPasteUrl("nullpointer"),
        "termbinUrl" to preferenceManager.getPasteUrl("termbin"),
        "fallbackUrl" to (preferenceManager.getPasteFallbackUrl() ?: ""),
        "pastebinApiKey" to preferenceManager.getPastebinApiKey()
    )

    private fun collectRecordingPreferences(): Map<String, Any> = mapOf(
        "asciinemaServerUrl" to preferenceManager.getAsciinemaServerUrl(),
        "autoTranscript" to preferenceManager.isAutoRecordSessions(),
        "includeCast" to preferenceManager.isVideoRecordingIncludeCastByDefault(),
        "videoQuality" to preferenceManager.getVideoRecordingQuality()
    )

    private fun collectRenewalPreferences(): Map<String, Any> = mapOf(
        "remindersEnabled" to preferenceManager.isRenewalRemindersPreferenceEnabled()
    )

    /** Audit-log policy (preferences_audit.xml) — user policy, so it syncs. */
    private fun collectAuditPreferences(): Map<String, Any> = mapOf(
        "enabled" to preferenceManager.isAuditLogEnabled(),
        "maxSizeMb" to preferenceManager.getAuditLogMaxSizeMb(),
        "maxAgeDays" to preferenceManager.getAuditLogMaxAgeDays(),
        "logCommands" to preferenceManager.isAuditLogCommandsEnabled(),
        "logOutput" to preferenceManager.isAuditLogOutputEnabled()
    )

    /**
     * Tasker/Locale plugin policy (preferences_tasker.xml). These gate an
     * exported receiver, so they are security policy and must stay identical
     * across the user's devices.
     */
    private fun collectTaskerPreferences(): Map<String, Any> = mapOf(
        "enabled" to preferenceManager.isTaskerEnabled(),
        "requireUnlock" to preferenceManager.isTaskerRequireUnlockEnabled(),
        "includeOutput" to preferenceManager.isTaskerIncludeOutputEnabled(),
        "logEvents" to preferenceManager.isTaskerLogEventsEnabled(),
        "commandTimeoutMs" to preferenceManager.getTaskerCommandTimeoutMs(),
        // Empty list = all connections allowed. Newline-joined so the value
        // stays a JSON primitive like every other entry in this map.
        "allowedConnections" to preferenceManager.getTaskerAllowedConnections().joinToString("\n")
    )

    /** Diagnostics (preferences_logging.xml). */
    private fun collectLoggingPreferences(): Map<String, Any> = mapOf(
        "debugLogging" to preferenceManager.isDebugLoggingEnabled(),
        "debugLogLevel" to preferenceManager.getDebugLogLevel(),
        "logKeystrokeBytes" to preferenceManager.isLogKeystrokeBytesEnabled(),
        "hostLogging" to preferenceManager.isHostLoggingEnabled(),
        "hostLogMaxSizeMb" to preferenceManager.getHostLogMaxSizeMb()
    )

    private fun collectContainerPreferences(): Map<String, Any> = mapOf(
        "updateCheckEnabled" to preferenceManager.isContainerUpdateCheckEnabled(),
        "updateAutoApply" to preferenceManager.isContainerAutoApplyEnabled(),
        "updateIntervalHours" to preferenceManager.getContainerUpdateIntervalHours()
    )

    /**
     * Check if preferences have changed since timestamp
     */
    private fun hasPreferencesChanged(timestamp: Long): Boolean {
        val lastModified = preferenceManager.getPreferencesLastModified()
        return lastModified > timestamp
    }

    /**
     * Get item counts for current data
     */
    suspend fun getItemCounts(): SyncItemCounts = withContext(Dispatchers.IO) {
        SyncItemCounts(
            connections = database.connectionDao().getConnectionCount(),
            keys = database.keyDao().getKeyCount(),
            themes = database.themeDao().getThemeCount(),
            preferences = collectPreferences().size,
            hostKeys = database.hostKeyDao().getHostKeyCount(),
            workspaces = try {
                database.workspaceDao().getAll().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            snippets = try {
                database.snippetDao().getAllSnippets().first().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            identities = try {
                database.identityDao().getAllIdentitiesList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            groups = try {
                database.connectionGroupDao().getAllGroups().first().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            hypervisors = try {
                database.hypervisorDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            certificates = try {
                database.certificateDao().getAllCertificates().first().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            macros = try {
                database.macroDao().getAllMacrosList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            monitorSlots = try {
                database.monitorSlotDao().getAllSlots().first().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            hypervisorAccounts = try {
                database.hypervisorAccountDao().getAllAccountsList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            vncHosts = try {
                database.vncHostDao().getAllHostsList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            vncIdentities = try {
                database.vncIdentityDao().getAllIdentitiesList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            cloudAccounts = try {
                database.cloudAccountDao().getAll().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            dashboard = try {
                collectDashboardConfig().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            portForwards = try {
                database.portForwardDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            networkRoutes = try {
                database.networkRouteDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            paneGroups = try {
                database.paneGroupDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            containerHosts = try {
                database.containerHostDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            registryCredentials = try {
                database.registryCredentialDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            composeStacks = try {
                database.composeStackDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            singleContainerConfigs = try {
                database.singleContainerConfigDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            containerAutoUpdatePolicies = try {
                database.containerAutoUpdatePolicyDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            telnetHosts = try {
                database.telnetHostDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            domains = try {
                database.domainDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            },
            vpsHosts = try {
                database.vpsHostDao().getAllList().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            }
        )
    }

    /**
     * Collect specific connection by ID
     */
    suspend fun collectConnection(id: String): ConnectionProfile? = try {
        database.connectionDao().getConnectionById(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to collect connection: $id", e)
        null
    }

    /**
     * Collect specific key by ID
     */
    suspend fun collectKey(id: String): StoredKey? = try {
        database.keyDao().getKeyById(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to collect key: $id", e)
        null
    }

    /**
     * Collect specific theme by ID
     */
    suspend fun collectTheme(id: String): ThemeDefinition? = try {
        database.themeDao().getThemeById(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Failed to collect theme: $id", e)
        null
    }
}

/**
 * A sync category could not be read from the database. Thrown instead of
 * degrading to an empty list: a payload that falsely claims a category is
 * empty makes every peer merge against "user deleted everything", while an
 * aborted sync is safe — the caller reports the error and retries later.
 */
class SyncCollectException(resolver: io.github.tabssh.utils.UiTextResolver, category: String, cause: Throwable) : Exception(resolver.uiText(R.string.sync_error_collect, category, cause.message), cause)
