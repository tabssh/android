package io.github.tabssh.ui.activities

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import io.github.tabssh.R
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.PendingSyncConflictCodec
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.sync.SAFSyncManager
import io.github.tabssh.sync.SyncDownload
import io.github.tabssh.sync.SyncFileStatus
import io.github.tabssh.sync.data.SyncDataCollector
import io.github.tabssh.sync.merge.ConflictResolver
import io.github.tabssh.sync.merge.SyncMergeCoordinator
import io.github.tabssh.sync.models.Conflict
import io.github.tabssh.sync.models.ConflictResolution
import io.github.tabssh.sync.worker.SyncWorkScheduler
import io.github.tabssh.ui.dialogs.ConflictResolutionDialog
import io.github.tabssh.ui.utils.secureWindow
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.showErrorSnackbar
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal fun resetSyncEnabledToDefault(
    preferences: PreferenceManager,
    updateSwitch: (Boolean) -> Unit
): Boolean {
    preferences.resetToDefault(PreferenceManager.KEY_SYNC_ENABLED)
    val enabled = preferences.isSyncEnabled()
    updateSwitch(enabled)
    return enabled
}

class SyncSettingsActivity : TabSSHActivity() {

    companion object {
        private const val TAG = "SyncSettingsActivity"
        private const val PREF_ENABLED = PreferenceManager.KEY_SYNC_ENABLED
        private const val PREF_WIFI_ONLY = "sync.wifi_only"
        private const val PREF_ON_CHANGE = "sync.on_change"
        private const val PREF_CONNECTIONS = "sync.items.connections"
        private const val PREF_IDENTITIES = "sync.items.identities"
        private const val PREF_KEYS = "sync.items.keys"
        private const val PREF_SNIPPETS = "sync.items.snippets"
        private const val PREF_THEMES = "sync.items.themes"
        private const val PREF_HOST_KEYS = "sync.items.host_keys"
        private const val PREF_GROUPS = "sync.items.groups"
        private const val PREF_WORKSPACES = "sync.items.workspaces"
        private const val PREF_MACROS = "sync.items.macros"
        private const val PREF_MONITOR_SLOTS = "sync.items.monitor_slots"
        private const val PREF_HYPERVISORS = "sync.items.hypervisors"
        private const val PREF_HYPERVISOR_ACCOUNTS = "sync.items.hypervisor_accounts"
        private const val PREF_VNC_HOSTS = "sync.items.vnc_hosts"
        private const val PREF_VNC_IDENTITIES = "sync.items.vnc_identities"
        private const val PREF_CLOUD_ACCOUNTS = "sync.items.cloud_accounts"
        private const val PREF_CERTIFICATES = "sync.items.certificates"
        private const val PREF_DASHBOARD = "sync.items.dashboard"
        private const val PREF_PORT_FORWARDS = "sync.items.port_forwards"
        private const val PREF_NETWORK_ROUTES = "sync.items.network_routes"
        private const val PREF_PANE_GROUPS = "sync.items.pane_groups"
        private const val PREF_CONTAINERS = "sync.items.containers"
        private const val PREF_TELNET_HOSTS = "sync.items.telnet_hosts"
        private const val PREF_DOMAINS = "sync.items.domains"
        private const val PREF_VPS_HOSTS = "sync.items.vps_hosts"
        private const val PREF_FREQUENCY = "sync.frequency"
        private val FREQUENCY_LABELS = mapOf(
            "manual" to "Manual only",
            "15min" to "Every 15 minutes",
            "30min" to "Every 30 minutes",
            "1h" to "Every hour",
            "3h" to "Every 3 hours",
            "6h" to "Every 6 hours",
            "12h" to "Every 12 hours",
            "24h" to "Every 24 hours"
        )
        private val FREQUENCY_KEYS = FREQUENCY_LABELS.keys.toTypedArray()
        private val FREQUENCY_VALUES = FREQUENCY_LABELS.values.toTypedArray()
    }

    private lateinit var syncManager: SAFSyncManager
    private lateinit var workScheduler: SyncWorkScheduler
    private lateinit var preferenceManager: PreferenceManager
    private var updatingSyncEnabledSwitch = false
    private var resolvingDeferredConflicts = false

    private lateinit var createFileLauncher: ActivityResultLauncher<Intent>
    private lateinit var openFileLauncher: ActivityResultLauncher<Intent>

    // Views
    private lateinit var statusIcon: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var btnSyncNow: MaterialButton
    private lateinit var progressSync: View
    private lateinit var textLastSync: TextView
    private lateinit var badgeLocation: TextView
    private lateinit var textLocationSummary: TextView
    private lateinit var badgePassword: TextView
    private lateinit var textPasswordSummary: TextView
    private lateinit var textToggleHint: TextView
    private lateinit var switchEnabled: MaterialSwitch
    private lateinit var sectionOptions: LinearLayout
    private lateinit var textFrequencyValue: TextView
    private lateinit var switchWifiOnly: MaterialSwitch
    private lateinit var switchOnChange: MaterialSwitch
    private var locationNameLookup: Job? = null
    private var locationNameUri: Uri? = null
    private var cachedLocationName: String? = null

    // What-to-sync rows
    // (row, prefKey, subtitle)
    private lateinit var syncItems: List<Triple<View, String, String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync_settings)

        syncManager = SAFSyncManager(this)
        workScheduler = SyncWorkScheduler(this)
        preferenceManager = PreferenceManager.of(this)

        // Toolbar
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))

        // File picker launchers
        createFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    syncManager.saveSyncUri(uri)
                    refresh()
                    toast(getString(R.string.sync_settings_toast_location_set))
                }
            }
        }
        openFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    syncManager.saveSyncUri(uri)
                    showVerifyPasswordForExistingFile(uri)
                }
            }
        }

        bindViews()
        wireListeners()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        checkDeferredConflicts()
    }

    /**
     * A headless (WorkManager) sync may have deferred conflicts it couldn't
     * resolve in the background — see [io.github.tabssh.sync.merge.SyncMergeCoordinator].
     * Resurface them here on every foreground open until the user resolves them.
     */
    private fun checkDeferredConflicts() {
        if (resolvingDeferredConflicts) return
        lifecycleScope.launch {
            val database = TabSSHDatabase.getDatabase(this@SyncSettingsActivity)
            val pendingDao = database.pendingSyncConflictDao()
            val rows = withContext(Dispatchers.IO) { pendingDao.getAll() }
            if (rows.isEmpty()) return@launch

            resolvingDeferredConflicts = true
            try {
                val conflicts = rows.map { PendingSyncConflictCodec.toConflict(it) }
                val resolutions = resolveConflictsInteractively(conflicts)
                withContext(Dispatchers.IO) {
                    val result = ConflictResolver(this@SyncSettingsActivity, database)
                        .applyResolutions(resolutions)
                    val failedKeys = result.failedConflicts.map {
                        it.entityType to it.entityId
                    }.toSet()
                    val resolvedKeys = resolutions
                        .filterNot { (it.conflict.entityType to it.conflict.entityId) in failedKeys }
                        .map { it.conflict.entityType to it.conflict.entityId }
                        .toSet()
                    rows.filter { (it.entityType to it.entityId) in resolvedKeys }
                        .forEach { pendingDao.deleteById(it.id) }
                }
                if (withContext(Dispatchers.IO) { pendingDao.getAll().isEmpty() }) {
                    io.github.tabssh.utils.NotificationHelper.cancelSyncConflicts(this@SyncSettingsActivity)
                    toast(getString(R.string.sync_settings_toast_deferred_resolved))
                }
            } finally {
                resolvingDeferredConflicts = false
            }
        }
    }

    private fun bindViews() {
        statusIcon = findViewById(R.id.text_status_icon)
        statusTitle = findViewById(R.id.text_status_title)
        statusSubtitle = findViewById(R.id.text_status_subtitle)
        btnSyncNow = findViewById(R.id.btn_sync_now)
        progressSync = findViewById(R.id.progress_sync)
        textLastSync = findViewById(R.id.text_last_sync)
        badgeLocation = findViewById(R.id.badge_location)
        textLocationSummary = findViewById(R.id.text_location_summary)
        badgePassword = findViewById(R.id.badge_password)
        textPasswordSummary = findViewById(R.id.text_password_summary)
        textToggleHint = findViewById(R.id.text_toggle_hint)
        switchEnabled = findViewById(R.id.switch_sync_enabled)
        sectionOptions = findViewById(R.id.section_options)
        textFrequencyValue = findViewById(R.id.text_frequency_value)
        switchWifiOnly = findViewById(R.id.switch_wifi_only)
        switchOnChange = findViewById(R.id.switch_sync_on_change)

        // Bind what-to-sync rows
        syncItems = listOf(
            Triple(findViewById(R.id.row_sync_connections), PREF_CONNECTIONS, getString(R.string.sync_settings_subtitle_connections)),
            Triple(findViewById(R.id.row_sync_identities), PREF_IDENTITIES, getString(R.string.sync_settings_subtitle_identities)),
            Triple(findViewById(R.id.row_sync_keys), PREF_KEYS, getString(R.string.sync_settings_subtitle_keys)),
            Triple(findViewById(R.id.row_sync_snippets), PREF_SNIPPETS, getString(R.string.sync_settings_subtitle_snippets)),
            Triple(findViewById(R.id.row_sync_themes), PREF_THEMES, getString(R.string.sync_settings_subtitle_themes)),
            Triple(findViewById(R.id.row_sync_host_keys), PREF_HOST_KEYS, getString(R.string.sync_settings_subtitle_host_keys)),
            Triple(findViewById(R.id.row_sync_groups), PREF_GROUPS, getString(R.string.sync_settings_subtitle_groups)),
            Triple(findViewById(R.id.row_sync_workspaces), PREF_WORKSPACES, getString(R.string.sync_settings_title_workspaces)),
            Triple(findViewById(R.id.row_sync_macros), PREF_MACROS, getString(R.string.sync_settings_subtitle_macros)),
            Triple(findViewById(R.id.row_sync_monitor_slots), PREF_MONITOR_SLOTS, getString(R.string.sync_settings_subtitle_monitor_slots)),
            Triple(findViewById(R.id.row_sync_hypervisors), PREF_HYPERVISORS, getString(R.string.sync_settings_subtitle_hypervisors)),
            Triple(findViewById(R.id.row_sync_hypervisor_accounts), PREF_HYPERVISOR_ACCOUNTS, getString(R.string.sync_settings_subtitle_hypervisor_accounts)),
            Triple(findViewById(R.id.row_sync_vnc_hosts), PREF_VNC_HOSTS, getString(R.string.sync_settings_subtitle_vnc_hosts)),
            Triple(findViewById(R.id.row_sync_vnc_identities), PREF_VNC_IDENTITIES, getString(R.string.sync_settings_subtitle_vnc_identities)),
            Triple(findViewById(R.id.row_sync_cloud_accounts), PREF_CLOUD_ACCOUNTS, getString(R.string.sync_settings_subtitle_cloud_accounts)),
            Triple(findViewById(R.id.row_sync_certificates), PREF_CERTIFICATES, getString(R.string.sync_settings_subtitle_certificates)),
            Triple(findViewById(R.id.row_sync_dashboard), PREF_DASHBOARD, getString(R.string.sync_settings_subtitle_dashboard)),
            Triple(findViewById(R.id.row_sync_port_forwards), PREF_PORT_FORWARDS, getString(R.string.sync_settings_subtitle_port_forwards)),
            Triple(findViewById(R.id.row_sync_network_routes), PREF_NETWORK_ROUTES, getString(R.string.sync_network_routes_summary)),
            Triple(findViewById(R.id.row_sync_containers), PREF_CONTAINERS, getString(R.string.sync_settings_subtitle_containers)),
            Triple(findViewById(R.id.row_sync_pane_groups), PREF_PANE_GROUPS, getString(R.string.sync_settings_subtitle_pane_groups)),
            Triple(findViewById(R.id.row_sync_telnet_hosts), PREF_TELNET_HOSTS, getString(R.string.sync_settings_subtitle_telnet_hosts)),
            Triple(findViewById(R.id.row_sync_domains), PREF_DOMAINS, getString(R.string.sync_settings_subtitle_domains)),
            Triple(findViewById(R.id.row_sync_vps_hosts), PREF_VPS_HOSTS, getString(R.string.sync_settings_subtitle_vps_hosts))
        )
        val titles = listOf(
            getString(R.string.prefcat_main_connections), getString(R.string.import_export_identities_action), getString(R.string.identity_ssh_keys_title), getString(R.string.nav_item_snippets), getString(R.string.sync_settings_title_themes),
            getString(R.string.sync_settings_title_host_keys), getString(R.string.nav_item_groups), getString(R.string.sync_settings_title_workspaces), getString(R.string.sync_settings_title_macros), getString(R.string.sync_settings_title_monitor_slots),
            getString(R.string.infra_tab_hypervisors), getString(R.string.sync_settings_title_hypervisor_accounts), getString(R.string.nav_item_vnc_hosts), getString(R.string.identity_vnc_title),
            getString(R.string.activity_label_cloud_accounts), getString(R.string.sync_settings_title_certificates), getString(R.string.container_manager_tab_dashboard), getString(R.string.routing_section_forwards_title),
            getString(R.string.sync_network_routes), getString(R.string.container_manager_tab_containers), getString(R.string.main_tab_panes), getString(R.string.sync_settings_title_telnet_hosts),
            getString(R.string.sync_settings_title_domains), getString(R.string.sync_settings_title_vps_hosts)
        )
        syncItems.forEachIndexed { i, (row, prefKey, subtitle) ->
            row.findViewById<TextView>(R.id.text_sync_item_title).text = titles[i]
            row.findViewById<TextView>(R.id.text_sync_item_subtitle).text = subtitle
            val sw = row.findViewById<MaterialSwitch>(R.id.switch_sync_item)
            val updateValue: (Boolean) -> Unit = { checked ->
                preferenceManager.setBoolean(prefKey, checked)
                renderSyncItemDefaultState(row, prefKey)
            }
            sw.isChecked = preferenceManager.getBoolean(prefKey)
            sw.setOnCheckedChangeListener { _, checked -> updateValue(checked) }
            row.findViewById<View>(R.id.button_sync_item_reset).setOnClickListener {
                preferenceManager.resetToDefault(prefKey)
                sw.setOnCheckedChangeListener(null)
                sw.isChecked = preferenceManager.getBoolean(prefKey)
                sw.setOnCheckedChangeListener { _, checked -> updateValue(checked) }
                renderSyncItemDefaultState(row, prefKey)
            }
            renderSyncItemDefaultState(row, prefKey)
        }
    }

    private fun renderSyncItemDefaultState(row: View, key: String) {
        val wrapper = preferenceManager
        val isCustom = wrapper.isUserOverride(key)
        row.findViewById<TextView>(R.id.text_sync_item_state).setText(
            if (isCustom) {
                R.string.settings_preference_state_custom
            } else {
                R.string.settings_preference_state_default
            }
        )
        row.findViewById<View>(R.id.button_sync_item_reset).visibility =
            if (isCustom) View.VISIBLE else View.GONE
    }

    private fun renderRegisteredPreferenceState(key: String, state: TextView, reset: View) {
        val isCustom = preferenceManager.isUserOverride(key)
        state.setText(
            if (isCustom) {
                R.string.settings_preference_state_custom
            } else {
                R.string.settings_preference_state_default
            }
        )
        reset.visibility = if (isCustom) View.VISIBLE else View.GONE
    }

    private fun wireListeners() {
        // Location row
        findViewById<View>(R.id.row_location).setOnClickListener { showLocationOptions() }

        // Password row
        findViewById<View>(R.id.row_password).setOnClickListener { showPasswordDialog() }

        // Enable switch — restore persisted state before wiring the listener
        // so that entering and leaving the screen doesn't flip it off.
        switchEnabled.isChecked = preferenceManager.isSyncEnabled()
        switchEnabled.setOnCheckedChangeListener { _, checked ->
            if (updatingSyncEnabledSwitch) return@setOnCheckedChangeListener
            preferenceManager.setSyncEnabled(checked)
            renderRegisteredPreferenceState(
                PREF_ENABLED,
                findViewById(R.id.text_sync_enabled_state),
                findViewById(R.id.button_sync_enabled_reset)
            )
            if (checked) {
                lifecycleScope.launch {
                    val status = withContext(Dispatchers.IO) { syncManager.checkSyncFile() }
                    withContext(Dispatchers.Main) {
                        if (status == SyncFileStatus.OK) {
                            workScheduler.schedulePeriodicSync()
                            refresh()
                        } else {
                            switchEnabled.isChecked = false
                            preferenceManager.setSyncEnabled(false)
                            showError(
                                getString(R.string.sync_file_error_message, status.toString()),
                                getString(R.string.sync_file_error_title)
                            )
                        }
                    }
                }
            } else {
                workScheduler.cancelPeriodicSync()
                refresh()
            }
        }
        findViewById<View>(R.id.button_sync_enabled_reset).setOnClickListener {
            val enabled = resetSyncEnabledToDefault(preferenceManager) { defaultEnabled ->
                updatingSyncEnabledSwitch = true
                try {
                    switchEnabled.isChecked = defaultEnabled
                } finally {
                    updatingSyncEnabledSwitch = false
                }
            }
            if (enabled) {
                workScheduler.schedulePeriodicSync()
            } else {
                workScheduler.cancelPeriodicSync()
            }
            renderRegisteredPreferenceState(
                PREF_ENABLED,
                findViewById(R.id.text_sync_enabled_state),
                findViewById(R.id.button_sync_enabled_reset)
            )
            refresh()
        }
        renderRegisteredPreferenceState(
            PREF_ENABLED,
            findViewById(R.id.text_sync_enabled_state),
            findViewById(R.id.button_sync_enabled_reset)
        )

        // Sync Now
        btnSyncNow.setOnClickListener { performSync() }

        // Frequency row
        findViewById<View>(R.id.row_frequency).setOnClickListener { showFrequencyPicker() }
        findViewById<View>(R.id.button_frequency_reset).setOnClickListener {
            preferenceManager.resetToDefault(PREF_FREQUENCY)
            refresh()
            if (switchEnabled.isChecked) workScheduler.schedulePeriodicSync()
            renderRegisteredPreferenceState(
                PREF_FREQUENCY,
                findViewById(R.id.text_frequency_state),
                findViewById(R.id.button_frequency_reset)
            )
        }
        renderRegisteredPreferenceState(
            PREF_FREQUENCY,
            findViewById(R.id.text_frequency_state),
            findViewById(R.id.button_frequency_reset)
        )

        // Options switches
        switchWifiOnly.isChecked = preferenceManager.isSyncWifiOnly()
        val updateWifiOnly: (Boolean) -> Unit = { checked ->
            preferenceManager.setSyncWifiOnly(checked)
            renderRegisteredPreferenceState(
                PREF_WIFI_ONLY,
                findViewById(R.id.text_wifi_only_state),
                findViewById(R.id.button_wifi_only_reset)
            )
            if (switchEnabled.isChecked) workScheduler.schedulePeriodicSync()
        }
        switchWifiOnly.setOnCheckedChangeListener { _, checked -> updateWifiOnly(checked) }
        findViewById<View>(R.id.button_wifi_only_reset).setOnClickListener {
            preferenceManager.resetToDefault(PREF_WIFI_ONLY)
            switchWifiOnly.setOnCheckedChangeListener(null)
            switchWifiOnly.isChecked = preferenceManager.isSyncWifiOnly()
            switchWifiOnly.setOnCheckedChangeListener { _, checked -> updateWifiOnly(checked) }
            renderRegisteredPreferenceState(
                PREF_WIFI_ONLY,
                findViewById(R.id.text_wifi_only_state),
                findViewById(R.id.button_wifi_only_reset)
            )
            if (switchEnabled.isChecked) workScheduler.schedulePeriodicSync()
        }
        renderRegisteredPreferenceState(
            PREF_WIFI_ONLY,
            findViewById(R.id.text_wifi_only_state),
            findViewById(R.id.button_wifi_only_reset)
        )

        switchOnChange.isChecked = preferenceManager.isSyncOnChangeEnabled()
        val updateOnChange: (Boolean) -> Unit = { checked ->
            preferenceManager.setSyncOnChangeEnabled(checked)
            renderRegisteredPreferenceState(
                PREF_ON_CHANGE,
                findViewById(R.id.text_sync_on_change_state),
                findViewById(R.id.button_sync_on_change_reset)
            )
        }
        switchOnChange.setOnCheckedChangeListener { _, checked -> updateOnChange(checked) }
        findViewById<View>(R.id.button_sync_on_change_reset).setOnClickListener {
            preferenceManager.resetToDefault(PREF_ON_CHANGE)
            switchOnChange.setOnCheckedChangeListener(null)
            switchOnChange.isChecked = preferenceManager.isSyncOnChangeEnabled()
            switchOnChange.setOnCheckedChangeListener { _, checked -> updateOnChange(checked) }
            renderRegisteredPreferenceState(
                PREF_ON_CHANGE,
                findViewById(R.id.text_sync_on_change_state),
                findViewById(R.id.button_sync_on_change_reset)
            )
        }
        renderRegisteredPreferenceState(
            PREF_ON_CHANGE,
            findViewById(R.id.text_sync_on_change_state),
            findViewById(R.id.button_sync_on_change_reset)
        )

        // Advanced
        findViewById<View>(R.id.btn_force_upload).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sync_settings_force_upload_title)
                .setMessage(R.string.sync_settings_force_upload_message)
                .setPositiveButton(R.string.upload_file) { _, _ -> performSync() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        findViewById<View>(R.id.btn_force_download).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sync_settings_force_download_title)
                .setMessage(R.string.sync_settings_force_download_message)
                .setPositiveButton(R.string.download_file) { _, _ -> performDownload() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        findViewById<View>(R.id.btn_view_sync_log).setOnClickListener {
            startActivity(Intent(this, SyncLogActivity::class.java))
        }
        findViewById<View>(R.id.btn_clear_config).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sync_settings_clear_config_title)
                .setMessage(R.string.sync_settings_clear_config_message)
                .setPositiveButton(R.string.action_clear) { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { syncManager.clearConfiguration() }
                        switchEnabled.isChecked = false
                        workScheduler.cancelPeriodicSync()
                        refresh()
                        toast(getString(R.string.sync_settings_toast_config_cleared))
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    // ── State refresh ────────────────────────────────────────────────────────

    private fun refresh() {
        val syncUri = syncManager.getSyncUri()
        val hasLocation = syncUri != null
        val hasPassword = syncManager.hasPassword()
        val isEnabled = syncManager.isConfigured() && switchEnabled.isChecked

        // Location badge
        badgeLocation.visibility = if (hasLocation) View.VISIBLE else View.GONE
        updateLocationName(syncUri)

        // Password badge
        badgePassword.visibility = if (hasPassword) View.VISIBLE else View.GONE
        textPasswordSummary.text = if (hasPassword) getString(R.string.sync_settings_password_summary_set) else getString(R.string.sync_settings_password_summary_required)

        renderReadinessState(hasLocation, hasPassword, isEnabled)

        // Frequency label
        val freqKey = preferenceManager.getSyncFrequency()
        textFrequencyValue.text = FREQUENCY_LABELS[freqKey] ?: "Every hour"
    }

    private fun updateLocationName(syncUri: Uri?) {
        val fallback = getString(R.string.sync_settings_location_summary)
        if (syncUri == locationNameUri) {
            textLocationSummary.text = cachedLocationName ?: fallback
            return
        }

        locationNameLookup?.cancel()
        locationNameUri = syncUri
        cachedLocationName = null
        textLocationSummary.text = fallback
        if (syncUri == null) return

        locationNameLookup = lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { syncManager.getSyncLocationName() }
            if (syncManager.getSyncUri() == syncUri) {
                cachedLocationName = name
                textLocationSummary.text = name ?: fallback
            }
        }
    }

    internal fun renderReadinessState(hasLocation: Boolean, hasPassword: Boolean, isEnabled: Boolean) {
        val isReady = hasLocation && hasPassword

        // Enable toggle
        switchEnabled.isEnabled = isReady
        textToggleHint.text = when {
            !hasLocation && !hasPassword -> getString(R.string.sync_settings_toggle_hint_location_and_password)
            !hasLocation -> getString(R.string.sync_settings_toggle_hint_location)
            !hasPassword -> getString(R.string.sync_settings_toggle_hint_password)
            else -> getString(R.string.sync_settings_toggle_hint_ready)
        }

        // Status card
        when {
            isEnabled -> {
                statusIcon.text = "🔄"
                statusTitle.text = getString(R.string.sync_settings_status_active)
                statusSubtitle.text = getString(R.string.cloud_accounts_last_sync, formatLastSync(syncManager.getLastSyncTime()))
                btnSyncNow.visibility = View.VISIBLE
                textLastSync.visibility = View.VISIBLE
                textLastSync.text = getString(R.string.sync_settings_last_sync_short, formatLastSync(syncManager.getLastSyncTime()))
            }

            isReady -> {
                statusIcon.text = "✅"
                statusTitle.text = getString(R.string.sync_settings_status_ready)
                statusSubtitle.text = getString(R.string.sync_settings_status_ready_subtitle)
                btnSyncNow.visibility = View.GONE
                textLastSync.visibility = View.GONE
            }

            else -> {
                statusIcon.text = "⚙️"
                statusTitle.text = getString(R.string.sync_settings_status_not_configured)
                statusSubtitle.text = buildString {
                    if (!hasLocation) append(getString(R.string.sync_settings_status_bullet_choose_location) + "\n")
                    if (!hasPassword) append(getString(R.string.sync_settings_status_bullet_set_password))
                }.trimEnd()
                btnSyncNow.visibility = View.GONE
                textLastSync.visibility = View.GONE
            }
        }

        // Options section
        sectionOptions.visibility = if (isEnabled) View.VISIBLE else View.GONE
    }

    // ── Actions ──────────────────────────────────────────────────────────────

    private fun showLocationOptions() {
        val hasExisting = syncManager.getSyncUri() != null
        val options = buildList {
            add(getString(R.string.sync_settings_location_option_create))
            add(getString(R.string.sync_settings_location_option_open))
            if (hasExisting) add(getString(R.string.sync_settings_location_option_clear))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_settings_location_dialog_title)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> createFileLauncher.launch(syncManager.getCreateFileIntent())

                    1 -> openFileLauncher.launch(syncManager.getOpenFileIntent())

                    2 -> lifecycleScope.launch {
                        withContext(Dispatchers.IO) { syncManager.clearConfiguration() }
                        refresh()
                        toast(getString(R.string.sync_settings_toast_location_cleared))
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPasswordDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_sync_password, null)
        val passwordInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_password)
        val confirmInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_confirm)
        val passwordLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_password)
        val confirmLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_confirm)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_settings_password_dialog_title)
            .setMessage(R.string.sync_settings_password_dialog_message)
            .setView(view)
            .setPositiveButton(R.string.sync_settings_set_password, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()
        // Sync passphrase entry — always block screenshots.
        dialog.secureWindow()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pw = passwordInput?.text.toString()
            val cfm = confirmInput?.text.toString()
            passwordLayout?.error = null
            confirmLayout?.error = null
            val errTooShort = getString(R.string.sync_password_too_short)
            val errMismatch = getString(R.string.sync_password_mismatch)
            when {
                pw.length < 8 -> passwordLayout?.error = errTooShort

                pw != cfm -> confirmLayout?.error = errMismatch

                else -> {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { syncManager.setSyncPassword(pw) }
                        refresh()
                        toast(getString(R.string.sync_settings_toast_password_set))
                        dialog.dismiss()
                    }
                }
            }
        }
    }

    /**
     * After the user picks an EXISTING sync file, prompt for the password
     * and verify it can decrypt the file before accepting it.
     * If the file is empty (not yet written) the password is accepted without verification.
     */
    private fun showVerifyPasswordForExistingFile(uri: Uri) {
        val view = layoutInflater.inflate(R.layout.dialog_sync_password, null)
        val passwordInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_password)
        val passwordLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_password)
        val confirmLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_confirm)

        // Hide the confirm field — not needed when opening an existing file
        confirmLayout?.visibility = View.GONE

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_settings_verify_password_dialog_title)
            .setMessage(R.string.sync_settings_verify_password_dialog_message)
            .setView(view)
            .setPositiveButton(R.string.sync_settings_verify_and_use, null)
            .setNegativeButton(R.string.cancel) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { syncManager.clearConfiguration() }
                    refresh()
                }
            }
            .setCancelable(false)
            .create()

        dialog.show()
        // Sync passphrase entry — always block screenshots.
        dialog.secureWindow()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pw = passwordInput?.text?.toString() ?: ""
            passwordLayout?.error = null
            if (pw.length < 8) {
                passwordLayout?.error = getString(R.string.sync_password_too_short)
                return@setOnClickListener
            }
            val btn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btn.isEnabled = false
            btn.text = getString(R.string.sync_settings_verifying)
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) { syncManager.verifyPassword(uri, pw) }
                if (ok) {
                    withContext(Dispatchers.IO) { syncManager.setSyncPassword(pw) }
                    withContext(Dispatchers.Main) {
                        refresh()
                        toast(getString(R.string.sync_settings_toast_location_set_and_verified))
                        dialog.dismiss()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        btn.isEnabled = true
                        btn.text = getString(R.string.sync_settings_verify_and_use)
                        passwordLayout?.error = getString(R.string.sync_settings_error_wrong_password)
                    }
                }
            }
        }
    }

    private fun showFrequencyPicker() {
        val current = preferenceManager.getSyncFrequency()
        val currentIdx = FREQUENCY_KEYS.indexOf(current).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_settings_frequency_dialog_title)
            .setSingleChoiceItems(FREQUENCY_VALUES, currentIdx) { d, which ->
                preferenceManager.setSyncFrequency(FREQUENCY_KEYS[which])
                textFrequencyValue.text = FREQUENCY_VALUES[which]
                if (switchEnabled.isChecked) workScheduler.schedulePeriodicSync()
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun performSync() {
        if (!syncManager.isConfigured()) {
            toast(getString(R.string.sync_settings_toast_not_configured))
            return
        }
        progressSync.visibility = View.VISIBLE
        btnSyncNow.isEnabled = false
        lifecycleScope.launch {
            try {
                val (payload, ok) = withContext(Dispatchers.IO) {
                    // H6 — two-way: pull and merge the peer state before
                    // re-uploading so remote changes are ingested and remote
                    // deletes are not resurrected by the union upload.
                    val collector = SyncDataCollector(this@SyncSettingsActivity)
                    val coordinator = SyncMergeCoordinator(this@SyncSettingsActivity)
                    var deferred = 0
                    val remote = syncManager.download()
                    when (remote) {
                        // The remote file exists but is unreadable. Uploading
                        // now would destroy a peer's data we merely failed to
                        // read, so fail the sync instead of overwriting it.
                        is SyncDownload.Failed -> throw IOException(remote.message)

                        is SyncDownload.Empty -> Unit

                        is SyncDownload.Data -> {
                            // §9.6 three-way merge. Foreground: hand conflicts to the
                            // resolution dialog on the main thread.
                            deferred = coordinator.merge(
                                remote.payload,
                                syncManager.getEncryptionPassword(),
                                resolveConflicts = { conflicts -> resolveConflictsInteractively(conflicts) }
                            ).deferredConflicts
                        }
                    }
                    val p = collector.collectAll()
                    val uploaded = syncManager.uploadIfChanged(p, remote)
                    // Refresh the shadow baseline only on a successful upload.
                    if (uploaded) {
                        if (deferred == 0) coordinator.commitBase(syncManager.getEncryptionPassword())
                        collector.snapshotState()
                        // Purge only after a successful merge+upload — the payload just uploaded still carried every tombstone.
                        collector.purgeExpiredTombstones()
                    }
                    p to uploaded
                }
                withContext(Dispatchers.Main) {
                    progressSync.visibility = View.GONE
                    btnSyncNow.isEnabled = true
                    if (ok) {
                        refresh()
                        toast(getString(R.string.sync_settings_toast_sync_complete))
                    } else {
                        toast(getString(R.string.sync_settings_toast_sync_failed_check_log))
                    }
                }
            } catch (e: Exception) {
                Logger.e(TAG, "Sync failed", e)
                withContext(Dispatchers.Main) {
                    progressSync.visibility = View.GONE
                    btnSyncNow.isEnabled = true
                    showErrorSnackbar(retry = { performSync() })
                }
            }
        }
    }

    private fun performDownload() {
        if (!syncManager.isConfigured()) {
            toast(getString(R.string.sync_settings_toast_not_configured))
            return
        }
        progressSync.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                when (val remote = withContext(Dispatchers.IO) { syncManager.download() }) {
                    // Unreadable remote (IO error, wrong password, corrupt
                    // payload) is a real failure, not an empty store — reporting
                    // "nothing to download" would hide data the user still has.
                    is SyncDownload.Failed -> throw IOException(remote.message)

                    is SyncDownload.Empty -> withContext(Dispatchers.Main) {
                        progressSync.visibility = View.GONE
                        toast(getString(R.string.sync_settings_toast_nothing_to_download))
                    }

                    is SyncDownload.Data -> {
                        withContext(Dispatchers.IO) {
                            // §9.6 three-way merge with interactive resolution.
                            SyncMergeCoordinator(this@SyncSettingsActivity).merge(
                                remote.payload,
                                syncManager.getEncryptionPassword(),
                                resolveConflicts = { conflicts -> resolveConflictsInteractively(conflicts) }
                            )
                            // Refresh the shadow baseline so the deletes just
                            // applied are not re-detected as local deletions by the
                            // next collect's tombstone backstop.
                            SyncDataCollector(this@SyncSettingsActivity).snapshotState()
                        }
                        withContext(Dispatchers.Main) {
                            progressSync.visibility = View.GONE
                            refresh()
                            toast(getString(R.string.sync_settings_toast_download_complete))
                        }
                    }
                }
            } catch (e: Exception) {
                Logger.e(TAG, "Download failed", e)
                withContext(Dispatchers.Main) {
                    progressSync.visibility = View.GONE
                    showErrorSnackbar(retry = { performDownload() })
                }
            }
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    // Bridge the callback-based ConflictResolutionDialog to a suspend function
    // for SyncMergeCoordinator. The dialog must run on the main thread; the
    // coroutine resumes once the user has decided every conflict.
    private suspend fun resolveConflictsInteractively(
        conflicts: List<Conflict>
    ): List<ConflictResolution> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            ConflictResolutionDialog(this@SyncSettingsActivity, conflicts) { resolutions ->
                if (cont.isActive) cont.resume(resolutions)
            }.show()
        }
    }

    // DateUtils renders the "N minutes/hours/days ago" phrasing in the device
    // locale, so the relative time never has to be hand-assembled here.
    private fun formatLastSync(ts: Long): String {
        if (ts == 0L) return getString(R.string.sync_last_never)
        val now = System.currentTimeMillis()
        if (now - ts < DateUtils.MINUTE_IN_MILLIS) return getString(R.string.sync_last_just_now)
        return DateUtils.getRelativeTimeSpanString(ts, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }

    private fun toast(msg: String) = com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), msg, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
}
