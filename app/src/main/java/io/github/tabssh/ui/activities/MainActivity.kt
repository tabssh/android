package io.github.tabssh.ui.activities

import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import io.github.tabssh.HardResetCoordinator
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.hypervisor.console.ConsoleErrorClassifier
import io.github.tabssh.hypervisor.vnc.VncDirectConnector
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import io.github.tabssh.storage.database.entities.VncHost
import io.github.tabssh.ui.adapters.MainPagerAdapter
import io.github.tabssh.ui.adapters.MainTab
import io.github.tabssh.utils.ThrowableMapper
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Main activity with 5-tab JuiceSSH-inspired layout
 * Tabs: Frequent | Hosts | Stats | Infra | Auth
 */
class MainActivity : TabSSHActivity() {

    private lateinit var app: TabSSHApplication
    private lateinit var viewPager: ViewPager2
    private lateinit var tabLayout: TabLayout
    private lateinit var pagerAdapter: MainPagerAdapter
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Logger.d("MainActivity", "onCreate - New 5-tab layout")

        app = tabSSHApp

        if (HardResetCoordinator.hasPendingNotice(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hard_reset_notice_title)
                .setMessage(R.string.hard_reset_notice_message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    HardResetCoordinator.acknowledgeNotice(this)
                }
                .setOnCancelListener { HardResetCoordinator.acknowledgeNotice(this) }
                .show()
        }

        // Sweep any per-host SSH notifications that were orphaned by a prior
        // force-stop or OOM kill (onDestroy never ran → notifications survived
        // their normal 20-min safety-net timeout but are now stale).
        // The service sweeps on its own onCreate, but it only starts when the
        // user initiates a new connection — opening MainActivity is the
        // earliest reliable opportunity to clear leftover entries.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val nm = getSystemService(NotificationManager::class.java)
            // Keep notifications whose tab is still alive — cancelling them
            // here removed the shade Disconnect action for live sessions until
            // the service's next heartbeat reposted them.
            val liveIds: Set<Int> = try {
                app.tabManager.getAllTabsSealed()
                    .map { io.github.tabssh.utils.NotificationHelper.perTabNotificationId(it.tabId) }
                    .toSet()
            } catch (_: Exception) {
                emptySet()
            }
            nm.activeNotifications
                .filter { it.id in 10_000..99_999 && it.id !in liveIds }
                .forEach { nm.cancel(it.id) }
        }

        // The drawer itself comes from TabSSHActivity's shared scaffold; the
        // home screen only supplies its own inline hamburger, which sits in
        // the tab row instead of a separate title bar.
        findViewById<android.widget.ImageButton>(R.id.btn_nav_menu).setOnClickListener {
            openNavigationDrawer()
        }

        // Setup ViewPager2 + TabLayout
        viewPager = findViewById(R.id.view_pager)
        tabLayout = findViewById(R.id.tab_layout)

        pagerAdapter = MainPagerAdapter(this)
        viewPager.adapter = pagerAdapter

        // Connect TabLayout with ViewPager2
        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = pagerAdapter.getTabTitle(position)
        }.attach()

        // `general_startup_behavior` pref → land on a specific tab on cold
        // start. "last_tab" is treated like "connections" until we add
        // persistent last-tab tracking; logging both for now.
        val startup = app.preferencesManager.getStartupBehavior()
        // Explicit start_tab extra overrides the pref — used when another
        // activity (e.g. the command palette) navigates here to a specific tab.
        val explicitTab = intent.getIntExtra("start_tab", -1).takeIf { it in 0..4 }
        val initialTabIndex = explicitTab ?: when (startup) {
            // Frequent tab in MainPagerAdapter
            "frequent" -> MainTab.FREQUENT

            "last_tab" -> app.preferencesManager.getLastMainTab(MainTab.HOSTS).coerceIn(0, 4)

            // Connections tab (default)
            else -> MainTab.HOSTS
        }
        // Optional deep-link into Auth's sub-tabs (e.g. Configure OCI -> VMs,
        // unresolved-keys Snackbar / Ctrl+Shift+K "SSH Keys" -> Keys). Written into
        // AuthFragment's own persisted sub-tab index before the pager moves,
        // so AuthFragment.onViewCreated picks it up via the normal read path.
        intent.getIntExtra("start_sub_tab", -1).takeIf { it >= 0 }?.let { subTab ->
            app.preferencesManager.setLastAuthSubTab(subTab)
        }
        viewPager.setCurrentItem(initialTabIndex, false)
        Logger.d("MainActivity", "Startup behavior: $startup → tab $initialTabIndex")

        // Persist whichever tab is showing so "last_tab" startup mode has
        // something to read on next launch.
        viewPager.registerOnPageChangeCallback(object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                app.preferencesManager.setLastMainTab(position)
            }
        })

        // No activity-level FAB: every tab (and every Hosts sub-tab) owns its
        // own add action in its own fragment. A shared FAB scoped to the outer
        // tab could not tell SSH from VNC/Telnet/Active, so it stacked a second
        // + over theirs and created an SSH host from lists that hold neither.

        // Optional exit-confirmation prompt controlled by the user-visible
        // `confirm_exit` preference. Closing an open drawer is handled by
        // TabSSHActivity, whose callback is registered later and therefore
        // runs first.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val confirmExit = app.preferencesManager.isConfirmExit()
                    if (confirmExit) {
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle(R.string.app_name)
                            .setMessage(R.string.exit_confirm_message)
                            .setPositiveButton(R.string.action_exit) { _, _ ->
                                isEnabled = false
                                onBackPressedDispatcher.onBackPressed()
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )

        // A drawer action picked on another screen routes here (MainActivity
        // is singleTop) because its UI lives on the home screen.
        handleNavAction(intent)

        // Show startup error dialog if any component failed to initialize
        checkStartupErrors()

        Logger.i("MainActivity", "MainActivity created successfully")
    }

    /**
     * If any component failed to initialize, show a dialog so the user can see
     * the error without needing ADB or a log viewer.
     */
    private fun checkStartupErrors() {
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(this, io.github.tabssh.TabSSHApplication.STARTUP_PREFS)
        val failedComponents = prefs.getString(io.github.tabssh.TabSSHApplication.KEY_STARTUP_ERROR, null)
        if (!failedComponents.isNullOrBlank()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.main_startup_warning_title)
                .setMessage(getString(R.string.main_startup_warning_message, failedComponents))
                .setPositiveButton(R.string.main_startup_warning_copy_dismiss) { _, _ ->
                    io.github.tabssh.utils.ClipboardHelper.copy(this@MainActivity, "TabSSH Error", failedComponents, sensitive = false)
                    prefs.edit().remove(io.github.tabssh.TabSSHApplication.KEY_STARTUP_ERROR).apply()
                }
                .setNegativeButton(R.string.main_startup_warning_dismiss) { _, _ ->
                    prefs.edit().remove(io.github.tabssh.TabSSHApplication.KEY_STARTUP_ERROR).apply()
                }
                .setCancelable(false)
                .show()
        }
    }

    // Quick Connect is the one drawer entry whose UI lives here: it needs the
    // tab manager and the home screen's connection list. Every other entry is
    // handled identically for all screens by TabSSHActivity.
    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.nav_quick_connect) {
            closeNavigationDrawer()
            showQuickConnectDialog()
            return true
        }
        return super.onNavigationItemSelected(item)
    }

    /**
     * Performs a drawer action that another screen delegated to the home
     * screen by launching it with [EXTRA_NAV_ACTION].
     */
    private fun handleNavAction(source: Intent?) {
        val action = source?.getStringExtra(EXTRA_NAV_ACTION) ?: return
        source.removeExtra(EXTRA_NAV_ACTION)
        if (action == EXTRA_QUICK_CONNECT) {
            showQuickConnectDialog()
        }
    }

    /**
     * Open the appropriate hypervisor manager activity
     */
    private fun openHypervisorManager(hypervisor: HypervisorProfile) {
        if (hypervisor.type == HypervisorType.OCI) {
            showStatusSnackbar(getString(R.string.main_oci_managed_under_cloud_accounts))
            return
        }
        val intent = when (hypervisor.type) {
            HypervisorType.PROXMOX -> Intent(this, ProxmoxManagerActivity::class.java)
            HypervisorType.XCPNG -> Intent(this, XCPngManagerActivity::class.java)
            HypervisorType.VMWARE -> Intent(this, VMwareManagerActivity::class.java)
            HypervisorType.LIBVIRT -> Intent(this, LibvirtManagerActivity::class.java)
        }
        intent.putExtra("hypervisor_id", hypervisor.id)
        startActivity(intent)
    }

    /**
     * Show dialog to select from multiple hypervisors
     */
    private fun showHypervisorSelectionDialog(hypervisors: List<HypervisorProfile>) {
        val names = hypervisors.map { getString(R.string.main_hypervisor_name_host, it.name, it.host) }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.main_select_hypervisor_title)
            .setItems(names) { _, which ->
                openHypervisorManager(hypervisors[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        // Fragments will handle their own data refreshing
        offerPendingSyncConflicts()
    }

    /**
     * Conflicts a background sync deferred used to surface only when the Sync screen was opened,
     * which nobody does once sync is set up. Offer them here, on every return to the app.
     */
    private fun offerPendingSyncConflicts() {
        lifecycleScope.launch {
            val waiting = try {
                withContext(Dispatchers.IO) { app.database.pendingSyncConflictDao().getCount() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                0
            }
            if (waiting <= 0 || isFinishing || isDestroyed) return@launch
            com.google.android.material.snackbar.Snackbar.make(
                findViewById(android.R.id.content),
                resources.getQuantityString(R.plurals.sync_conflicts_notification_title, waiting, waiting),
                com.google.android.material.snackbar.Snackbar.LENGTH_INDEFINITE
            ).setAction(R.string.sync_conflicts_resolve) {
                startActivity(android.content.Intent(this@MainActivity, SyncSettingsActivity::class.java))
            }.show()
        }
    }

    /** Handle re-delivery of start_tab intent when activity is brought to front. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tab = intent.getIntExtra("start_tab", -1).takeIf { it in 0..4 }
        intent.getIntExtra("start_sub_tab", -1).takeIf { it >= 0 }?.let { subTab ->
            app.preferencesManager.setLastAuthSubTab(subTab)
        }
        if (tab != null) viewPager.setCurrentItem(tab, true)
        handleNavAction(intent)
    }

    // Modern result API — replaces startActivityForResult/onActivityResult.
    override fun onPause() {
        super.onPause()
    }

    /**
     * Show quick connect dialog for fast SSH connections.
     * If user types only a hostname (no @), resolves username from
     * Settings > Connection > Default Username, falling back to "root".
     */
    private fun showQuickConnectDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_quick_connect, null)
        val chipGroupProtocol = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chip_group_protocol)
        val chipSsh = view.findViewById<com.google.android.material.chip.Chip>(R.id.chip_ssh)
        val chipVnc = view.findViewById<com.google.android.material.chip.Chip>(R.id.chip_vnc)
        val hostInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_host)
        val hostLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_host)
        val portInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_port)
        val passwordInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_password)
        val passwordLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_password)
        val switchSave = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_save_connection)
        val layoutSaveName = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_save_name)
        val inputSaveName = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input_save_name)
        val keyLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layout_key)
        val keyDropdown = view.findViewById<com.google.android.material.textfield.MaterialAutoCompleteTextView>(R.id.dropdown_key)

        // The key that signs in when the password is blank: pick one of the saved keys, or none (the
        // server then asks for a password). A single saved key is preselected so it is never a guess.
        var selectedKeyId: String? = null
        lifecycleScope.launch {
            val keys = withContext(Dispatchers.IO) {
                try {
                    app.database.keyDao().getAllKeysList()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }
            val none = getString(R.string.main_quick_connect_key_none)
            val labels = listOf(none) + keys.map { it.getDisplayName() }
            keyDropdown.setAdapter(android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, labels))
            keyDropdown.setOnItemClickListener { _, _, position, _ ->
                selectedKeyId = keys.getOrNull(position - 1)?.keyId
            }
            val initial = if (keys.size == 1) 1 else 0
            keyDropdown.setText(labels[initial], false)
            selectedKeyId = keys.getOrNull(initial - 1)?.keyId
            if (keys.isEmpty()) keyLayout.visibility = View.GONE
        }

        // Update hints when protocol selection changes.
        chipGroupProtocol.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.contains(R.id.chip_vnc)) {
                hostLayout.hint = getString(R.string.main_quick_connect_hint_host_vnc)
                keyLayout.visibility = View.GONE
                portInput.setText("5900")
                passwordLayout.hint = getString(R.string.main_quick_connect_hint_password_vnc)
            } else {
                hostLayout.hint = getString(R.string.main_quick_connect_hint_host_ssh)
                keyLayout.visibility = if ((keyDropdown.adapter?.count ?: 0) > 1) View.VISIBLE else View.GONE
                portInput.setText(app.preferencesManager.getDefaultPort().coerceIn(1, 65535).toString())
                passwordLayout.hint = getString(R.string.main_quick_connect_hint_password_ssh)
            }
        }

        // Toggle: "Save this connection" reveals/hides the name field.
        switchSave.setOnCheckedChangeListener { _, checked ->
            layoutSaveName.visibility = if (checked) View.VISIBLE else View.GONE
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.quick_connect_title)
            .setView(view)
            // set below to prevent auto-dismiss on error
            .setPositiveButton(R.string.connect_button, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = hostInput.text.toString().trim()
                val password = passwordInput.text.toString()

                if (raw.isEmpty()) {
                    hostLayout.error = getString(R.string.main_quick_connect_error_enter_hostname)
                    return@setOnClickListener
                }
                hostLayout.error = null

                val savePermanent = switchSave.isChecked
                val saveName = inputSaveName.text?.toString()?.trim()

                if (chipVnc.isChecked) {
                    val port = portInput.text.toString().toIntOrNull() ?: 5900
                    dialog.dismiss()
                    if (savePermanent) {
                        lifecycleScope.launch {
                            val now = System.currentTimeMillis()
                            val vncHost = VncHost(
                                id = java.util.UUID.randomUUID().toString(),
                                name = saveName?.takeIf { it.isNotBlank() } ?: "$raw:$port",
                                host = raw,
                                port = port,
                                createdAt = now,
                                modifiedAt = now
                            )
                            try {
                                app.database.vncHostDao().insert(vncHost)
                                if (password.isNotEmpty()) {
                                    app.securePasswordManager.storePassword(
                                        "vnc_host_${vncHost.id}",
                                        password,
                                        io.github.tabssh.crypto.storage.SecurePasswordManager.StorageLevel.ENCRYPTED
                                    )
                                }
                                val (rfbClient, _) = withContext(Dispatchers.IO) {
                                    VncDirectConnector.connect(
                                        vncHost,
                                        password.takeIf { it.isNotEmpty() },
                                        context = applicationContext,
                                        uiTextResolver = app.uiTextResolver
                                    )
                                }
                                val tab = app.tabManager.createVncTab(vncHost)
                                if (tab == null) {
                                    try {
                                        rfbClient.stop()
                                    } catch (e: Exception) {
                                        Logger.d("MainActivity", "rfbClient.stop() suppressed after max-tabs reject: ${e.message}")
                                    }
                                    showErrorSnackbar(message = getString(R.string.virt_viewer_max_tabs))
                                    return@launch
                                }
                                tab.rfbClient = rfbClient
                                tab.setConnectionState(io.github.tabssh.ssh.connection.ConnectionState.CONNECTED)
                                startActivity(
                                    android.content.Intent(this@MainActivity, TabTerminalActivity::class.java).apply {
                                        putExtra(TabTerminalActivity.EXTRA_TAB_ID, tab.tabId)
                                    }
                                )
                            } catch (e: Exception) {
                                val mapped = ThrowableMapper.map(this@MainActivity, "MainActivity", e, "Failed to save VNC host")
                                showErrorSnackbar(message = getString(R.string.main_quick_connect_save_failed, mapped.message))
                            }
                        }
                    } else {
                        lifecycleScope.launch {
                            try {
                                val now = System.currentTimeMillis()
                                val transientHost = VncHost(
                                    id = java.util.UUID.randomUUID().toString(),
                                    name = "$raw:$port",
                                    host = raw,
                                    port = port,
                                    createdAt = now,
                                    modifiedAt = now
                                )
                                val (rfbClient, _) = withContext(Dispatchers.IO) {
                                    VncDirectConnector.connect(
                                        transientHost,
                                        password.takeIf { it.isNotEmpty() },
                                        context = applicationContext,
                                        uiTextResolver = app.uiTextResolver
                                    )
                                }
                                val tab = app.tabManager.createVncTab(null, ephemeralDisplayName = transientHost.name)
                                if (tab == null) {
                                    try {
                                        rfbClient.stop()
                                    } catch (e: Exception) {
                                        Logger.d("MainActivity", "rfbClient.stop() suppressed after max-tabs reject: ${e.message}")
                                    }
                                    showErrorSnackbar(message = getString(R.string.virt_viewer_max_tabs))
                                    return@launch
                                }
                                tab.rfbClient = rfbClient
                                tab.setConnectionState(io.github.tabssh.ssh.connection.ConnectionState.CONNECTED)
                                startActivity(
                                    android.content.Intent(this@MainActivity, TabTerminalActivity::class.java).apply {
                                        putExtra(TabTerminalActivity.EXTRA_TAB_ID, tab.tabId)
                                    }
                                )
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Logger.e("MainActivity", "VNC connect failed", e)
                                if (isFinishing || isDestroyed) return@launch
                                val info = ConsoleErrorClassifier.classify(this@MainActivity, "VNC", e)
                                showError(
                                    getString(R.string.main_quick_connect_vnc_connection_failed, raw, port, info.userMessage),
                                    copyText = info.technicalDetails
                                )
                            }
                        }
                    }
                } else {
                    val port = portInput.text.toString().toIntOrNull() ?: app.preferencesManager.getDefaultPort().coerceIn(1, 65535)
                    val (username, hostname) = resolveQuickConnectUser(raw)
                    dialog.dismiss()

                    if (savePermanent) {
                        saveAndConnect(
                            name = saveName?.takeIf { it.isNotBlank() } ?: "$username@$hostname",
                            username = username,
                            hostname = hostname,
                            port = port,
                            password = password.takeIf { it.isNotEmpty() },
                            keyId = selectedKeyId
                        )
                    } else {
                        quickConnect(username, hostname, port, password.takeIf { it.isNotEmpty() }, selectedKeyId)
                    }
                }
            }
        }

        dialog.show()
        hostInput.requestFocus()
    }

    /**
     * Persist a Quick-Connect dialog's host/port/user/password as a
     * permanent ConnectionProfile, then launch a connect on it. The
     * password (if any) is stored at PERSISTENT level via
     * SecurePasswordManager so the user doesn't get reprompted on
     * future connects.
     */
    private fun saveAndConnect(
        name: String,
        username: String,
        hostname: String,
        port: Int,
        password: String?,
        keyId: String?
    ) {
        lifecycleScope.launch {
            // A typed password wins; otherwise the chosen key; otherwise the server asks.
            val defaults = io.github.tabssh.storage.database.entities.ConnectionSettingsResolver.defaults(
                app.preferencesManager
            )
            val profile = ConnectionProfile(
                id = java.util.UUID.randomUUID().toString(),
                name = name,
                host = hostname,
                port = port,
                username = username,
                authType = quickAuthType(password, keyId).name,
                keyId = if (password == null) keyId else null,
                savePassword = password != null,
                groupId = null,
                compression = app.preferencesManager.isCompressionEnabled(),
                connectTimeout = app.preferencesManager.getConnectTimeout().coerceIn(1, 600),
                theme = defaults.theme,
                x11Forwarding = defaults.x11Forwarding,
                agentForwarding = defaults.agentForwarding
            ).let { entered ->
                entered.copy(
                    settingOverrides = io.github.tabssh.storage.database.entities.ConnectionSettingsResolver
                        .overridesForSave(entered, defaults, previous = null)
                )
            }
            try {
                app.database.connectionDao().insertConnection(profile)
                if (password != null) {
                    app.securePasswordManager.storePassword(
                        profile.id,
                        password,
                        io.github.tabssh.crypto.storage.SecurePasswordManager.StorageLevel.ENCRYPTED
                    )
                }
                Logger.i("MainActivity", "Saved + connecting to $username@$hostname:$port (id=${profile.id})")
                showStatusSnackbar(getString(R.string.main_quick_connect_saved, name))
                val intent = TabTerminalActivity.createIntent(this@MainActivity, profile, autoConnect = true)
                startActivity(intent)
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@MainActivity, "MainActivity", e, "Failed to save connection")
                showErrorSnackbar(message = getString(R.string.main_quick_connect_save_failed, mapped.message))
            }
        }
    }

    /**
     * Splits "user@host" or resolves username for plain "host".
     * Priority: explicit user@ > Settings default username > "root"
     */
    private fun showStatusSnackbar(message: String) {
        val content = findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
    }

    private fun resolveQuickConnectUser(input: String): Pair<String, String> = if (input.contains("@")) {
        val atIdx = input.indexOf("@")
        input.substring(0, atIdx) to input.substring(atIdx + 1)
    } else {
        val defaultUser = app.preferencesManager.getDefaultUsername().trim()
        val user = if (defaultUser.isNotEmpty()) defaultUser else "root"
        user to input
    }

    /** A typed password wins; otherwise the chosen key; otherwise keyboard-interactive so the server asks. */
    private fun quickAuthType(password: String?, keyId: String?): AuthType = when {
        password != null -> AuthType.PASSWORD
        keyId != null -> AuthType.PUBLIC_KEY
        else -> AuthType.KEYBOARD_INTERACTIVE
    }

    /**
     * Quick connect to SSH server without saving profile
     */
    private fun quickConnect(username: String, hostname: String, port: Int, password: String? = null, keyId: String? = null) {
        val defaults = io.github.tabssh.storage.database.entities.ConnectionSettingsResolver.defaults(
            app.preferencesManager
        )
        val quickProfile = ConnectionProfile(
            id = java.util.UUID.randomUUID().toString(),
            name = getString(R.string.main_quick_connect_profile_name, username, hostname),
            host = hostname,
            port = port,
            username = username,
            authType = quickAuthType(password, keyId).name,
            keyId = if (password == null) keyId else null,
            groupId = null,
            compression = app.preferencesManager.isCompressionEnabled(),
            connectTimeout = app.preferencesManager.getConnectTimeout().coerceIn(1, 600),
            theme = defaults.theme,
            x11Forwarding = defaults.x11Forwarding,
            agentForwarding = defaults.agentForwarding
        ).let { entered ->
            entered.copy(
                settingOverrides = io.github.tabssh.storage.database.entities.ConnectionSettingsResolver
                    .overridesForSave(entered, defaults, previous = null)
            )
        }

        // Store password for this session only — cleared when app restarts
        if (password != null) {
            lifecycleScope.launch {
                app.securePasswordManager.storePassword(
                    quickProfile.id,
                    password,
                    io.github.tabssh.crypto.storage.SecurePasswordManager.StorageLevel.SESSION_ONLY
                )
            }
        }

        val intent = TabTerminalActivity.createIntent(this, quickProfile, autoConnect = true)
        startActivity(intent)

        Logger.i("MainActivity", "Quick connecting to $username@$hostname:$port")
    }
}
