package io.github.tabssh.ui.activities
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.crypto.storage.HypervisorPasswordStore
import io.github.tabssh.hypervisor.HypervisorInventorySnapshotMapper
import io.github.tabssh.hypervisor.xcpng.XCPngApiClient
import io.github.tabssh.hypervisor.xcpng.XenOrchestraApiClient
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.ssh.config.BulkImportParser
import io.github.tabssh.storage.database.SystemGroupHelper
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import io.github.tabssh.ui.dialogs.DialogFields
import io.github.tabssh.ui.tabs.HypervisorConsoleType
import io.github.tabssh.utils.Format
import io.github.tabssh.utils.ThrowableMapper
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.replaceAllWithDiff
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class XCPngManagerActivity : TabSSHActivity() {

    companion object {
        private const val TAG = "XCPngManager"

        /** C0/C1 controls plus bidi overrides a hostile or broken API could embed in a name/message. */
        private val CONTROL_CHARS = Regex("[\\p{Cntrl}\\u0080-\\u009F\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]+")

        /**
         * Reduce a server- or exception-supplied string to something safe to put in a
         * log line, a Toast or a dialog: control characters collapsed to a space and
         * the result length-capped, so a hostile XAPI/XO response cannot forge log
         * lines or flood the UI with an unbounded body.
         */
        internal fun safeText(value: String?, max: Int = 160): String {
            val cleaned = value.orEmpty().replace(CONTROL_CHARS, " ").trim()
            return when {
                cleaned.isEmpty() -> "unknown"
                cleaned.length <= max -> cleaned
                else -> cleaned.take(max) + "…"
            }
        }
    }

    private lateinit var app: TabSSHApplication

    // UI Components
    private lateinit var serverSpinner: Spinner
    private lateinit var vmRecyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var addServerButton: Button
    private lateinit var refreshButton: Button
    private lateinit var backupJobsButton: Button
    private lateinit var infrastructureButton: Button
    private lateinit var liveIndicator: View
    private lateinit var liveText: TextView

    private val hypervisors = mutableListOf<HypervisorProfile>()
    private val vms = mutableListOf<XCPngApiClient.XenVM>()
    private var currentHypervisorId: Long = -1L
    private var currentClient: XCPngApiClient? = null
    private var currentXoClient: XenOrchestraApiClient? = null

    // Console managers whose ConsoleEventListener is an anonymous object
    // holding this Activity (runOnUiThread, progress views). The tab — and
    // therefore the manager — outlives this screen, so onDestroy() must
    // detach the listener or the destroyed Activity is retained for the
    // life of the console connection.
    private val spawnedConsoleManagers =
        mutableListOf<io.github.tabssh.hypervisor.console.HypervisorConsoleManager>()
    private var isXenOrchestra: Boolean = false
    private lateinit var vmAdapter: VMAdapter

    // Single-flight latch for the VM power/console buttons: a second tap while a
    // request is still in flight would fire a duplicate start/stop/reset.
    private var vmActionInFlight = false

    // Single-flight latch for the spinner-driven connect, so a spinner that
    // re-fires while a connect is running cannot leave two clients half-built.
    private var connectInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Use XCP-ng specific layout
        setContentView(R.layout.activity_xcpng_manager)

        app = tabSSHApp

        setupToolbar()
        setupViews()
        loadHypervisors()
    }

    private fun setupToolbar() {
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.title = getString(R.string.activity_label_xcpng_manager)
    }

    private fun setupViews() {
        serverSpinner = findViewById(R.id.server_spinner)
        refreshButton = findViewById(R.id.refresh_button)
        addServerButton = findViewById(R.id.add_server_button)
        backupJobsButton = findViewById(R.id.backup_jobs_button)
        infrastructureButton = findViewById(R.id.infrastructure_button)
        vmRecyclerView = findViewById(R.id.vm_recycler_view)
        progressBar = findViewById(R.id.progress_bar)
        statusText = findViewById(R.id.status_text)
        liveIndicator = findViewById(R.id.live_indicator)
        liveText = findViewById(R.id.live_text)

        vmRecyclerView.layoutManager = LinearLayoutManager(this)
        // One adapter for the life of the activity: rebuilding it on every
        // refresh dropped scroll position and raced the WebSocket's
        // notifyItemChanged/notifyItemRemoved against a freshly swapped adapter.
        vmAdapter = VMAdapter(vms) { vm, action -> handleVMAction(vm, action) }
        vmRecyclerView.adapter = vmAdapter

        refreshButton.setOnClickListener { refreshVMs() }
        addServerButton.setOnClickListener { showAddServerDialog() }
        backupJobsButton.setOnClickListener { showBackupJobsDialog() }
        infrastructureButton.setOnClickListener { showInfrastructureDialog() }

        // Hide live indicator and buttons initially
        liveIndicator.visibility = View.GONE
        liveText.visibility = View.GONE
        backupJobsButton.visibility = View.GONE
        infrastructureButton.visibility = View.GONE

        serverSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position >= 0 && position < hypervisors.size) {
                    connectToHypervisor(hypervisors[position])
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun loadHypervisors() {
        lifecycleScope.launch {
            try {
                val servers = app.database.hypervisorDao().getByType(HypervisorType.XCPNG)
                hypervisors.clear()
                hypervisors.addAll(servers)

                if (hypervisors.isEmpty()) {
                    resetStatusTextStyle()
                    statusText.text = getString(R.string.xcpng_no_servers)
                    statusText.visibility = View.VISIBLE
                } else {
                    statusText.visibility = View.GONE
                    val adapter = ArrayAdapter(
                        this@XCPngManagerActivity,
                        android.R.layout.simple_spinner_item,
                        hypervisors.map { it.name }
                    )
                    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    serverSpinner.adapter = adapter
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to load XCP-ng hypervisor list", e)

                // Distinct from the empty-server-list text above — error color
                // plus a tap-to-retry affordance instead of identical plain text.
                statusText.text = getString(R.string.xcpng_error_load_servers)
                statusText.visibility = View.VISIBLE
                statusText.setTextColor(
                    androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.error)
                )
                statusText.setOnClickListener { loadHypervisors() }
            }
        }
    }

    /** Restores [statusText] to its neutral loading/empty appearance. */
    private fun resetStatusTextStyle() {
        statusText.setTextColor(
            androidx.core.content.ContextCompat.getColor(this, R.color.on_surface_variant)
        )
        statusText.setOnClickListener(null)
    }

    private fun connectToHypervisor(profile: HypervisorProfile) {
        if (connectInFlight) return
        currentHypervisorId = profile.id
        connectInFlight = true
        lifecycleScope.launch {
            try {
                progressBar.visibility = View.VISIBLE
                statusText.text = getString(R.string.xcpng_connecting_fmt, profile.name)
                statusText.visibility = View.VISIBLE

                // The account name identifies the operator; Logger only redacts the
                // "username=" / "user@host" forms, so mask it explicitly here.
                Logger.d(
                    TAG,
                    "Connecting to ${profile.host}:${profile.port} " +
                        "as ${if (profile.username.isEmpty()) "<none>" else "xxxxx"}"
                )

                // Auto-detect: Try Xen Orchestra first, then XCP-ng direct
                val (authenticated, detectedXO) = autoDetectAndConnect(profile)
                isXenOrchestra = detectedXO

                if (authenticated) {
                    // Persist the auto-detected API type when it differs from the stored override.
                    val detectedOverride = if (detectedXO) "centralized" else "direct"
                    if (profile.apiTypeOverride != detectedOverride) {
                        Logger.i(TAG, "Auto-detected API type: ${if (detectedXO) "Xen Orchestra" else "XCP-ng Direct"}")
                        app.database.hypervisorDao().updateApiTypeOverride(profile.id, detectedOverride)
                    }

                    val modeText = if (detectedXO) getString(R.string.xcpng_mode_xen_orchestra) else getString(R.string.xcpng_mode_direct)
                    statusText.text = getString(R.string.xcpng_connected_fmt, profile.name, modeText)
                    app.database.hypervisorDao().updateLastConnected(profile.id, System.currentTimeMillis())

                    // Show XO-specific buttons
                    if (detectedXO) {
                        backupJobsButton.visibility = View.VISIBLE
                        infrastructureButton.visibility = View.VISIBLE
                    } else {
                        backupJobsButton.visibility = View.GONE
                        infrastructureButton.visibility = View.GONE
                    }

                    refreshVMs()
                } else {
                    statusText.text = getString(R.string.xcpng_auth_failed)
                    showError(getString(R.string.xcpng_auth_failed_details_fmt, profile.host, profile.port, profile.verifySsl.toString()), getString(R.string.terminal_connection_error_title))
                    progressBar.visibility = View.GONE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.net.UnknownHostException) {
                Logger.e(TAG, "Unknown host: ${profile.host}", e)
                statusText.text = getString(R.string.xcpng_error_host_not_found_fmt, profile.host)
                showError(getString(R.string.xcpng_cannot_resolve_fmt, profile.host), getString(R.string.status_error))
                progressBar.visibility = View.GONE
            } catch (e: java.net.ConnectException) {
                Logger.e(TAG, "Connection refused", e)
                statusText.text = getString(R.string.xcpng_error_connection_refused)
                val apiType = if (profile.apiTypeOverride == "centralized") getString(R.string.xcpng_mode_xen_orchestra) else getString(R.string.xcpng_label_xcpng)
                showErrorSnackbar(message = getString(R.string.xcpng_connection_refused_details_fmt, profile.port, apiType))
                progressBar.visibility = View.GONE
            } catch (e: javax.net.ssl.SSLHandshakeException) {
                Logger.e(TAG, "SSL handshake failed", e)
                statusText.text = getString(R.string.xcpng_error_ssl)
                showError(getString(R.string.xcpng_ssl_error_message), getString(R.string.status_error))
                progressBar.visibility = View.GONE
            } catch (e: Exception) {
                // Map to a friendly message; the raw server/exception text is
                // logged and kept behind the dialog's Copy action, never spliced
                // directly into the status line or dialog body.
                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Connection failed")
                statusText.text = getString(R.string.xcpng_connection_error_fmt, mapped.message)
                showError(
                    getString(R.string.xcpng_connect_failed_fmt, profile.name, mapped.message),
                    getString(R.string.status_error),
                    copyText = mapped.technicalDetail
                )
                progressBar.visibility = View.GONE
            } finally {
                connectInFlight = false
            }
        }
    }

    /**
     * Auto-detect whether the server is Xen Orchestra or XCP-ng direct.
     * Respects profile.apiTypeOverride: "auto", "direct", "centralized"
     * Returns Pair(authenticated, isXenOrchestra)
     */
    private suspend fun autoDetectAndConnect(profile: HypervisorProfile): Pair<Boolean, Boolean> {
        // Check for manual override
        val override = profile.apiTypeOverride

        val credentials = HypervisorPasswordStore.resolveCredentials(this, profile)
        if (credentials.authType == "xo_api_token") {
            Logger.d(TAG, "XO API token selected; skipping direct XAPI authentication")
            return tryXenOrchestra(profile)?.let { Pair(it, true) } ?: Pair(false, true)
        }

        // If user forced centralized (Xen Orchestra only)
        if (override == "centralized") {
            Logger.d(TAG, "User override: Force Xen Orchestra")
            return tryXenOrchestra(profile)?.let { Pair(it, true) } ?: Pair(false, false)
        }

        // If user forced direct (XCP-ng only)
        if (override == "direct") {
            Logger.d(TAG, "User override: Force XCP-ng direct")
            return tryXCPngDirect(profile)?.let { Pair(it, false) } ?: Pair(false, false)
        }

        // Auto-detect: Try XO first, fallback to XCP-ng
        Logger.d(TAG, "Auto-detecting API type...")

        // Try Xen Orchestra REST API first
        tryXenOrchestra(profile)?.let { success ->
            if (success) return Pair(true, true)
        }

        // Fallback to XCP-ng XML-RPC
        tryXCPngDirect(profile)?.let { success ->
            if (success) return Pair(true, false)
        }

        // Both failed
        Logger.w(TAG, "All API attempts failed")
        return Pair(false, false)
    }

    /**
     * Persist [currentXoClient]'s captured TLS pin, if any, to [profile]'s
     * row and refresh the in-memory [hypervisors] list. Safe to call more
     * than once — a blank/unchanged capture is a no-op inside
     * [io.github.tabssh.crypto.storage.HypervisorPasswordStore.persistCapturedPinIfAny].
     */
    private suspend fun persistXoCapturedPin(profile: HypervisorProfile) {
        persistCapturedPinSha(profile, currentXoClient?.getCapturedCertSha256())
    }

    /**
     * Persist an already-captured SHA-256, if any, to [profile]'s row and
     * refresh the in-memory [hypervisors] list. Shared by [persistXoCapturedPin],
     * [persistXcpCapturedPin] (REST API clients) and the console-connect
     * `onPinCaptured` callbacks below — same no-op-if-blank-or-unchanged
     * safety via [io.github.tabssh.crypto.storage.HypervisorPasswordStore.persistCapturedPinIfAny].
     */
    private suspend fun persistCapturedPinSha(profile: HypervisorProfile, capturedSha: String?) {
        io.github.tabssh.crypto.storage.HypervisorPasswordStore
            .persistCapturedPinIfAny(this@XCPngManagerActivity, profile, capturedSha)
        if (!capturedSha.isNullOrBlank() && !capturedSha.equals(profile.pinnedCertSha256, ignoreCase = true)) {
            val idx = hypervisors.indexOfFirst { it.id == profile.id }
            if (idx >= 0) hypervisors[idx] = hypervisors[idx].copy(pinnedCertSha256 = capturedSha)
        }
    }

    /**
     * Persist [currentClient]'s captured TLS pin, if any, to [profile]'s
     * row and refresh the in-memory [hypervisors] list. Safe to call more
     * than once — a blank/unchanged capture is a no-op inside
     * [io.github.tabssh.crypto.storage.HypervisorPasswordStore.persistCapturedPinIfAny].
     */
    private suspend fun persistXcpCapturedPin(profile: HypervisorProfile) {
        persistCapturedPinSha(profile, currentClient?.getCapturedCertSha256())
    }

    private suspend fun tryXenOrchestra(profile: HypervisorProfile): Boolean? = try {
        Logger.d(TAG, "Trying Xen Orchestra REST API...")
        statusText.text = getString(R.string.xcpng_trying_xo)

        val creds = HypervisorPasswordStore.resolveCredentials(this, profile)
        currentClient = null
        currentXoClient = XenOrchestraApiClient(
            host = profile.host,
            port = profile.port,
            email = creds.username,
            password = creds.password,
            verifySsl = profile.verifySsl,
            pinnedCertSha256 = profile.pinnedCertSha256,
            uiTextResolver = app.uiTextResolver,
            // Persist the instant a pin is captured rather than only
            // after authenticate() (or a later shared-client call)
            // finishes without throwing — see OciManagerActivity for
            // the full rationale.
            onPinCaptured = {
                lifecycleScope.launch(Dispatchers.Main.immediate) {
                    try {
                        persistXoCapturedPin(profile)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(TAG, "Immediate pin persist failed: ${e.message}")
                    }
                }
            },
            authType = creds.authType
        )

        if (currentXoClient?.authenticate() == true) {
            Logger.i(TAG, "Xen Orchestra REST API authentication successful")
            persistXoCapturedPin(profile)
            true
        } else {
            false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.d(TAG, "Xen Orchestra API failed: ${safeText(e.message)}")
        null
    }

    private suspend fun tryXCPngDirect(profile: HypervisorProfile): Boolean? = try {
        Logger.d(TAG, "Trying XCP-ng XML-RPC API...")
        statusText.text = getString(R.string.xcpng_trying_direct)

        val creds = HypervisorPasswordStore.resolveCredentials(this, profile)
        currentXoClient = null
        currentClient = XCPngApiClient(
            host = profile.host,
            port = profile.port,
            username = creds.username,
            password = creds.password,
            verifySsl = profile.verifySsl,
            pinnedCertSha256 = profile.pinnedCertSha256,
            uiTextResolver = app.uiTextResolver,
            // Persist the instant a pin is captured rather than only
            // after authenticate() (or a later shared-client call)
            // finishes without throwing — see OciManagerActivity for
            // the full rationale.
            onPinCaptured = {
                lifecycleScope.launch(Dispatchers.Main.immediate) {
                    try {
                        persistXcpCapturedPin(profile)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(TAG, "Immediate pin persist failed: ${e.message}")
                    }
                }
            }
        )

        if (currentClient?.authenticate() == true) {
            Logger.i(TAG, "XCP-ng XML-RPC API authentication successful")
            persistXcpCapturedPin(profile)
            true
        } else {
            false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.d(TAG, "XCP-ng API failed: ${safeText(e.message)}")
        null
    }

    private fun refreshVMs() {
        lifecycleScope.launch {
            try {
                progressBar.visibility = View.VISIBLE
                statusText.text = getString(R.string.xcpng_loading_vms)

                val cacheDao = app.database.hypervisorInventorySnapshotDao()
                val cached = cacheDao.getForProfile(currentHypervisorId, HypervisorInventorySnapshotMapper.XCPNG)
                if (cached.isNotEmpty()) {
                    vmAdapter.replaceAllWithDiff(
                        items = vms,
                        newItems = HypervisorInventorySnapshotMapper.toXcpng(cached),
                        areItemsTheSame = { a, b -> a.uuid == b.uuid }
                    )
                }

                val vmList = if (isXenOrchestra) {
                    // Get VMs from Xen Orchestra REST API
                    currentXoClient?.listVMs()?.map { convertXoVMToXenVM(it) }
                        ?: throw IllegalStateException("Xen Orchestra client is unavailable")
                } else {
                    // Get VMs from XCP-ng XML-RPC API
                    currentClient?.getAllVMs()
                        ?: throw IllegalStateException("XCP-ng client is unavailable")
                }

                cacheDao.replaceForProfile(
                    currentHypervisorId,
                    HypervisorInventorySnapshotMapper.fromXcpng(currentHypervisorId, vmList)
                )
                val storedVms = HypervisorInventorySnapshotMapper.toXcpng(
                    cacheDao.getForProfile(currentHypervisorId, HypervisorInventorySnapshotMapper.XCPNG)
                )

                vmAdapter.replaceAllWithDiff(
                    items = vms,
                    newItems = storedVms,
                    areItemsTheSame = { a, b -> a.uuid == b.uuid }
                )

                statusText.text = getString(R.string.xcpng_found_vms_fmt, vms.size)
                progressBar.visibility = View.GONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to load VMs", e)
                statusText.text = getString(R.string.xcpng_error_loading_vms)
                progressBar.visibility = View.GONE
            }
        }
    }

    /**
     * Convert XenOrchestra XoVM to XCP-ng XenVM format
     */
    private fun convertXoVMToXenVM(xoVM: XenOrchestraApiClient.XoVM): XCPngApiClient.XenVM = XCPngApiClient.XenVM(
        uuid = xoVM.uuid,
        name = xoVM.name_label,
        powerState = xoVM.power_state,
        memory = xoVM.memory,
        vcpus = xoVM.vcpus,
        isTemplate = xoVM.type == "VM-template",
        ipAddress = xoVM.mainIpAddress
    )

    private fun handleVMAction(vm: XCPngApiClient.XenVM, action: String) {
        // The VM label comes from the hypervisor; clamp it before it is
        // interpolated into a confirmation title or body.
        val vmLabel = safeText(vm.name, 64)
        // Confirm before destructive hard-power operations
        if (action == "stop" || action == "reset") {
            val label = if (action == "stop") getString(R.string.xcpng_action_force_stop) else getString(R.string.xcpng_action_hard_reset)
            val msg = if (action == "stop") {
                getString(R.string.xcpng_force_stop_message_fmt, vmLabel)
            } else {
                getString(R.string.xcpng_hard_reset_message_fmt, vmLabel)
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.xcpng_confirm_action_title_fmt, label, vmLabel))
                .setMessage(msg)
                .setPositiveButton(label) { _, _ -> doVMAction(vm, action) }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
            return
        }
        doVMAction(vm, action)
    }

    private fun doVMAction(vm: XCPngApiClient.XenVM, action: String) {
        // Double-tap guard: the power buttons stay enabled while the request is
        // in flight, so a second tap used to issue a duplicate power operation.
        if (vmActionInFlight) return
        vmActionInFlight = true
        val vmLabel = safeText(vm.name, 64)
        lifecycleScope.launch {
            try {
                progressBar.visibility = View.VISIBLE

                when (action) {
                    "console" -> {
                        openVMConsole(vm)
                        progressBar.visibility = View.GONE
                        return@launch
                    }

                    "ssh" -> {
                        openSshToVm(vm)
                        progressBar.visibility = View.GONE
                        return@launch
                    }
                }

                val success = if (isXenOrchestra) {
                    // Use Xen Orchestra API
                    when (action) {
                        "start" -> currentXoClient?.startVM(vm.uuid) ?: false
                        "stop" -> currentXoClient?.stopVM(vm.uuid, force = true) ?: false
                        "shutdown" -> currentXoClient?.stopVM(vm.uuid, force = false) ?: false
                        "reboot" -> currentXoClient?.rebootVM(vm.uuid) ?: false
                        "reset" -> currentXoClient?.resetVM(vm.uuid) ?: false
                        else -> false
                    }
                } else {
                    // Use XCP-ng XML-RPC API
                    when (action) {
                        "start" -> currentClient?.startVM(vm.uuid) ?: false
                        "stop" -> currentClient?.hardShutdownVM(vm.uuid) ?: false
                        "shutdown" -> currentClient?.shutdownVM(vm.uuid) ?: false
                        "reboot" -> currentClient?.rebootVM(vm.uuid) ?: false
                        "reset" -> currentClient?.hardRebootVM(vm.uuid) ?: false
                        else -> false
                    }
                }

                if (success) {
                    showStatusSnackbar(getString(R.string.xcpng_vm_action_successful_fmt, io.github.tabssh.ui.utils.PowerActionLabels.label(this@XCPngManagerActivity, action)))
                    kotlinx.coroutines.delay(2000)
                    refreshVMs()
                } else {
                    progressBar.visibility = View.GONE
                    showErrorSnackbar(message = getString(R.string.xcpng_action_failed_for_fmt, io.github.tabssh.ui.utils.PowerActionLabels.label(this@XCPngManagerActivity, action), vmLabel))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "VM action failed")
                progressBar.visibility = View.GONE
                showErrorSnackbar(message = getString(R.string.proxmox_power_action_error_fmt, io.github.tabssh.ui.utils.PowerActionLabels.label(this@XCPngManagerActivity, action), mapped.message))
            } finally {
                vmActionInFlight = false
            }
        }
    }

    /**
     * VNC-tab-swipe integration step 6e: opens the VM's serial/graphical
     * console as a [io.github.tabssh.ui.tabs.Tab.Console] inside
     * [TabTerminalActivity] instead of launching the standalone
     * `VMConsoleActivity`. Same discipline as
     * [ProxmoxManagerActivity.openConsole]: the tab is created only *after*
     * the connect succeeds, mirroring [LibvirtManagerActivity.openConsole]'s
     * precedent, since `TabManager` has no by-id/by-reference tab-removal
     * API to clean up a half-created tab on connect failure.
     */
    private fun openVMConsole(vm: XCPngApiClient.XenVM) {
        // Get current hypervisor profile for credentials
        val position = serverSpinner.selectedItemPosition
        if (position < 0 || position >= hypervisors.size) {
            showErrorSnackbar(message = getString(R.string.xcpng_no_hypervisor_selected))
            return
        }
        val profile = hypervisors[position]
        val consoleType = if (isXenOrchestra) HypervisorConsoleType.XEN_ORCHESTRA else HypervisorConsoleType.XCPNG
        val vmLabel = safeText(vm.name, 64)

        // Resolve the password through the Keystore-backed store before
        // connecting. Same-process values are local — the security concern
        // was the on-disk DB column.
        lifecycleScope.launch {
            progressBar.visibility = View.VISIBLE
            statusText.text = getString(R.string.xcpng_connecting_to_vm_fmt, vmLabel)
            statusText.visibility = View.VISIBLE

            val creds = io.github.tabssh.crypto.storage.HypervisorPasswordStore
                .resolveCredentials(this@XCPngManagerActivity, profile)
            val manager = io.github.tabssh.hypervisor.console.HypervisorConsoleManager(app, app.uiTextResolver)

            // Captured after the tab is created below — onSwitchToGraphical
            // can only fire once the initial connect (which runs first, on
            // this same coroutine) has already returned, so the tab always
            // exists by the time this listener needs it.
            var consoleTab: io.github.tabssh.ui.tabs.ConsoleTab? = null
            // The console outlives this activity, so every callback body must
            // re-check that the activity is still alive before touching a view.
            val listener = object : io.github.tabssh.hypervisor.console.ConsoleEventListener {
                override fun onConnected(vmName: String) = Unit
                override fun onDisconnected(reason: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        consoleTab?.setConnectionState(io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED)
                    }
                }
                override fun onError(message: String) {
                    Logger.w(TAG, "Console error for $vmLabel: ${safeText(message)}")
                }
                override fun onStrategyAttempt(strategyName: String) {
                    // One spinner; its text updates as the chain falls through (PLAN 14)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        statusText.text = getString(
                            R.string.xcpng_connecting_strategy_fmt,
                            vmLabel,
                            io.github.tabssh.hypervisor.console.HypervisorConsoleManager.strategyLabel(strategyName, app.uiTextResolver)
                        )
                    }
                }
                override fun onSwitchToGraphical(
                    connection: io.github.tabssh.hypervisor.console.HypervisorConsoleManager.ConsoleConnection.Graphical
                ) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        consoleTab?.markGraphical(connection.rfbClient)
                    }
                }
            }

            try {
                val connection = if (isXenOrchestra) {
                    val xoClient = currentXoClient
                    if (xoClient == null) {
                        progressBar.visibility = View.GONE
                        showError(getString(R.string.xcpng_not_connected_xo))
                        return@launch
                    }
                    manager.connectXenOrchestraConsole(
                        client = xoClient,
                        vmId = vm.uuid,
                        vmName = vm.name,
                        verifySsl = profile.verifySsl,
                        pinnedCertSha256 = profile.pinnedCertSha256,
                        displayHost = profile.host,
                        displayPort = profile.port,
                        onPinCaptured = {
                            lifecycleScope.launch(Dispatchers.Main.immediate) {
                                try {
                                    persistCapturedPinSha(profile, manager.getCapturedCertSha256())
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logger.w(TAG, "Immediate console pin persist failed: ${e.message}")
                                }
                            }
                        },
                        listener = listener
                    )
                } else {
                    val xcpClient = currentClient
                    if (xcpClient == null) {
                        progressBar.visibility = View.GONE
                        showError(getString(R.string.xcpng_not_connected_direct))
                        return@launch
                    }
                    manager.connectXCPngConsole(
                        client = xcpClient,
                        vmRef = vm.uuid,
                        vmName = vm.name,
                        verifySsl = profile.verifySsl,
                        pinnedCertSha256 = profile.pinnedCertSha256,
                        displayHost = profile.host,
                        displayPort = profile.port,
                        onPinCaptured = {
                            lifecycleScope.launch(Dispatchers.Main.immediate) {
                                try {
                                    persistCapturedPinSha(profile, manager.getCapturedCertSha256())
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logger.w(TAG, "Immediate console pin persist failed: ${e.message}")
                                }
                            }
                        },
                        listener = listener
                    )
                }
                if (connection == null) {
                    // Do NOT show a second generic error here — every code
                    // path that returns null has already surfaced a specific
                    // message via listener.onError() (see VMConsoleActivity's
                    // connectToConsole() for the double-dialog race this
                    // avoids).
                    progressBar.visibility = View.GONE
                    statusText.visibility = View.GONE
                    return@launch
                }

                if (isFinishing || isDestroyed) {
                    manager.disconnect()
                    return@launch
                }

                val tab = app.tabManager.createConsoleTab(
                    io.github.tabssh.ui.tabs.ConsoleConnectParams(
                        type = consoleType,
                        host = profile.host,
                        port = profile.port,
                        username = creds.username,
                        password = creds.password,
                        verifySsl = profile.verifySsl,
                        pinnedCertSha256 = profile.pinnedCertSha256,
                        vmId = vm.uuid,
                        vmName = vm.name,
                        vmRef = vm.uuid
                    )
                )
                if (tab == null) {
                    manager.disconnect()
                    progressBar.visibility = View.GONE
                    statusText.visibility = View.GONE
                    showErrorSnackbar(message = getString(R.string.virt_viewer_max_tabs))
                    return@launch
                }
                consoleTab = tab
                tab.consoleManager = manager
                spawnedConsoleManagers.add(manager)

                when (connection) {
                    is io.github.tabssh.hypervisor.console.HypervisorConsoleManager.ConsoleConnection.Text -> {
                        val cursorStyle = app.preferencesManager.getCursorStyleInt()
                        val bridge = withContext(Dispatchers.IO) {
                            io.github.tabssh.terminal.TermuxBridge(
                                columns = 80,
                                rows = 24,
                                transcriptRows = 2000,
                                cursorStyle = cursorStyle
                            ).also { it.initialize() }
                        }
                        manager.wireToTerminal(connection, bridge)
                        bridge.onResizeCallback = { cols, rows -> manager.getWebSocketClient()?.sendResize(cols, rows) }
                        tab.termuxBridge = bridge
                        tab.setConnectionState(io.github.tabssh.ssh.connection.ConnectionState.CONNECTED)
                    }

                    is io.github.tabssh.hypervisor.console.HypervisorConsoleManager.ConsoleConnection.Graphical -> {
                        tab.markGraphical(connection.rfbClient)
                        tab.setConnectionState(io.github.tabssh.ssh.connection.ConnectionState.CONNECTED)
                    }

                    is io.github.tabssh.hypervisor.console.HypervisorConsoleManager.ConsoleConnection.Spice -> {
                        // XCP-ng / Xen Orchestra consoles never resolve to SPICE
                        // (XAPI only exposes rfb/vt100); branch kept for when-exhaustiveness.
                        Logger.w(TAG, "Unexpected SPICE console connection for $vmLabel")
                        manager.disconnect()
                        progressBar.visibility = View.GONE
                        statusText.visibility = View.GONE
                        return@launch
                    }
                }

                progressBar.visibility = View.GONE
                statusText.visibility = View.GONE
                startActivity(
                    android.content.Intent(this@XCPngManagerActivity, TabTerminalActivity::class.java).apply {
                        putExtra(TabTerminalActivity.EXTRA_TAB_ID, tab.tabId)
                    }
                )
                val consoleLabel = if (isXenOrchestra) "Xen Orchestra" else "XCP-ng"
                Logger.i(TAG, "Opened $consoleLabel console tab for VM: $vmLabel (uuid=${vm.uuid})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Console connection error for $vmLabel")
                progressBar.visibility = View.GONE
                showError(getString(R.string.xcpng_console_connect_failed_fmt, vmLabel, mapped.message), copyText = mapped.technicalDetail)
            }
        }
    }

    /**
     * Opens an SSH terminal to a running XCP-ng / XO VM using its stored IP address.
     * Creates a ConnectionProfile in the "VM Hosts" group if one does not yet exist.
     */
    private fun openSshToVm(vm: XCPngApiClient.XenVM) {
        val vmLabel = safeText(vm.name, 64)
        val ip = vm.ipAddress
        if (ip.isNullOrBlank()) {
            showErrorSnackbar(message = getString(R.string.xcpng_no_ip_fmt, vmLabel))
            return
        }
        // The address is reported by the guest agent, so it is server-controlled:
        // reject anything that is not a plain host/IP before it is persisted.
        if (!BulkImportParser.isValidHostValue(ip)) {
            Logger.w(TAG, "Rejecting malformed guest address for $vmLabel")
            showErrorSnackbar(message = getString(R.string.xcpng_invalid_ip_fmt, vmLabel))
            return
        }
        lifecycleScope.launch {
            try {
                val connectionName = "XCP-ng: $vmLabel"
                // Deterministic per-VM profile id keyed on the VM's UUID, so
                // renaming the profile in Hosts never breaks the mapping —
                // getByName remains only as a one-time legacy fallback for
                // rows created before the deterministic id existed.
                val profileId = "xcpng-vm:${vm.uuid}"
                var connection = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getConnectionById(profileId)
                        ?: app.database.connectionDao().getByName(connectionName)
                }
                if (connection == null) {
                    val groupId = withContext(Dispatchers.IO) {
                        SystemGroupHelper.getOrCreateSystemGroupId(
                            app.database,
                            "vm_hosts",
                            "VM Hosts",
                            "vm"
                        )
                    }
                    connection = ConnectionProfile(
                        id = profileId,
                        name = connectionName,
                        host = ip,
                        port = 22,
                        username = "root",
                        authType = AuthType.PASSWORD.name,
                        groupId = groupId,
                        createdAt = System.currentTimeMillis(),
                        modifiedAt = System.currentTimeMillis()
                    )
                    withContext(Dispatchers.IO) {
                        app.database.connectionDao().insertConnection(connection)
                    }
                } else {
                    connection = connection.copy(host = ip, modifiedAt = System.currentTimeMillis())
                    withContext(Dispatchers.IO) {
                        app.database.connectionDao().updateConnection(connection)
                    }
                }
                val intent = TabTerminalActivity.createIntent(this@XCPngManagerActivity, connection, autoConnect = false)
                startActivity(intent)
                Logger.i(TAG, "Launching SSH for $vmLabel")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Failed to open SSH for $vmLabel")
                if (!isFinishing && !isDestroyed) {
                    showErrorSnackbar(message = getString(R.string.hypervisor_ssh_open_failed_fmt, mapped.message))
                }
            }
        }
    }

    private fun showAddServerDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_add_hypervisor, null)
        val nameInput = dialogView.findViewById<EditText>(R.id.name_input)
        val hostInput = dialogView.findViewById<EditText>(R.id.host_input)
        val portInput = dialogView.findViewById<EditText>(R.id.port_input)
        val usernameInput = dialogView.findViewById<EditText>(R.id.username_input)
        val passwordInput = dialogView.findViewById<EditText>(R.id.password_input)
        val realmInput = dialogView.findViewById<EditText>(R.id.realm_input)
        val apiTypeLayout = dialogView.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.api_type_layout)
        val apiTypeDropdown = dialogView.findViewById<AutoCompleteTextView>(R.id.api_type_dropdown)
        val apiTypeHint = dialogView.findViewById<TextView>(R.id.api_type_hint)

        portInput.setText("443")
        // XCP-ng doesn't use realm
        realmInput.visibility = View.GONE

        // Show API type dropdown for XCP-ng
        apiTypeLayout?.visibility = View.VISIBLE
        apiTypeHint?.visibility = View.VISIBLE

        // Setup dropdown with XCP-ng specific options
        val apiTypes = resources.getStringArray(R.array.api_type_entries)
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, apiTypes)
        apiTypeDropdown?.setAdapter(adapter)
        // Default to auto-detect
        apiTypeDropdown?.setText(apiTypes[0], false)

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.xcpng_add_server_title))
            .setView(dialogView)
            .setPositiveButton(getString(R.string.xcpng_add_button)) { _, _ ->
                // Get API type override from dropdown
                val apiTypeEntries = resources.getStringArray(R.array.api_type_entries)
                val apiTypeValues = resources.getStringArray(R.array.api_type_values)
                val selectedApiType = apiTypeDropdown?.text?.toString() ?: apiTypeEntries[0]
                val apiTypeIndex = apiTypeEntries.indexOf(selectedApiType)
                val apiTypeOverride = if (apiTypeIndex >= 0) apiTypeValues[apiTypeIndex] else "auto"

                val plaintextPassword = passwordInput.text.toString()
                val serverName = nameInput.text.toString().trim()
                val serverHost = hostInput.text.toString().trim()
                val rawPort = portInput.text.toString().trim().toIntOrNull()
                if (serverName.isEmpty()) {
                    showErrorSnackbar(message = getString(R.string.xcpng_name_required))
                    return@setPositiveButton
                }
                if (!BulkImportParser.isValidHostValue(serverHost)) {
                    showErrorSnackbar(message = getString(R.string.xcpng_invalid_host))
                    return@setPositiveButton
                }
                if (rawPort == null || rawPort !in 1..65535) {
                    showErrorSnackbar(message = getString(R.string.conn_edit_port_out_of_range))
                    return@setPositiveButton
                }
                val profile = HypervisorProfile(
                    name = serverName,
                    type = HypervisorType.XCPNG,
                    host = serverHost,
                    port = rawPort,
                    username = usernameInput.text.toString().trim(),
                    verifySsl = false,
                    apiTypeOverride = apiTypeOverride,
                    modifiedAt = System.currentTimeMillis()
                )

                lifecycleScope.launch {
                    try {
                        val newId = app.database.hypervisorDao().insert(profile)
                        // A Keystore failure must not leave a profile whose password
                        // silently does not exist, so surface it instead of swallowing.
                        val stored = io.github.tabssh.crypto.storage.HypervisorPasswordStore.store(
                            this@XCPngManagerActivity,
                            newId,
                            plaintextPassword
                        )
                        if (!stored) {
                            Logger.w(TAG, "Credential store failed for new profile id=$newId")
                            if (!isFinishing && !isDestroyed) {
                                showErrorSnackbar(message = getString(R.string.xcpng_password_store_failed))
                            }
                        }
                        loadHypervisors()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Failed to save XCP-ng server")
                        if (!isFinishing && !isDestroyed) {
                            showErrorSnackbar(message = getString(R.string.xcpng_save_server_failed_fmt, mapped.message))
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // VM Adapter (using shared item_hypervisor_vm layout)

    private inner class VMAdapter(
        private val vms: List<XCPngApiClient.XenVM>,
        private val onAction: (XCPngApiClient.XenVM, String) -> Unit
    ) : RecyclerView.Adapter<VMAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.vm_name)
            val state: TextView = view.findViewById(R.id.vm_state)
            val info: TextView = view.findViewById(R.id.vm_info)
            val ip: TextView = view.findViewById(R.id.vm_ip)
            val statusDot: View = view.findViewById(R.id.view_status_dot)
            val rowConnect: android.widget.LinearLayout = view.findViewById(R.id.row_connect)
            val rowMain: android.widget.LinearLayout = view.findViewById(R.id.row_main)
            val rowSecondary: android.widget.LinearLayout = view.findViewById(R.id.row_secondary)
            val btnVnc: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_console)
            val btnSsh: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_ssh)
            val btnStart: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_start)
            val btnStop: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_stop)
            val btnReboot: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_reboot)
            val btnReset: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btn_reset)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_hypervisor_vm, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val vm = vms[position]

            holder.name.text = safeText(vm.name, 64)
            holder.state.text = stateLabel(vm.powerState)
            holder.info.text = getString(
                R.string.xcpng_vm_info_fmt,
                vm.vcpus,
                Format.size(this@XCPngManagerActivity, vm.memory)
            )
            holder.ip.visibility = View.GONE

            holder.state.setTextColor(stateColor(vm.powerState))
            holder.statusDot.backgroundTintList = android.content.res.ColorStateList.valueOf(stateColor(vm.powerState))

            // Show/hide buttons based on VM status
            when (vm.powerState.lowercase()) {
                "running" -> {
                    // XCP-ng supports both VNC console and SSH — show both
                    holder.btnVnc.visibility = View.VISIBLE
                    holder.btnSsh.visibility = View.VISIBLE
                    holder.btnStart.visibility = View.GONE
                    holder.btnStop.visibility = View.VISIBLE
                    holder.btnReboot.visibility = View.VISIBLE
                    holder.btnReset.visibility = View.VISIBLE
                }

                "halted", "stopped" -> {
                    holder.btnVnc.visibility = View.GONE
                    holder.btnSsh.visibility = View.GONE
                    holder.btnStart.visibility = View.VISIBLE
                    holder.btnStop.visibility = View.GONE
                    holder.btnReboot.visibility = View.GONE
                    holder.btnReset.visibility = View.GONE
                }

                else -> {
                    // Paused, suspended, transitional — show start/stop only
                    holder.btnVnc.visibility = View.GONE
                    holder.btnSsh.visibility = View.GONE
                    holder.btnStart.visibility = View.VISIBLE
                    holder.btnStop.visibility = View.VISIBLE
                    holder.btnReboot.visibility = View.GONE
                    holder.btnReset.visibility = View.GONE
                }
            }

            holder.rowConnect.visibility = if (holder.btnVnc.visibility == View.VISIBLE || holder.btnSsh.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            holder.rowMain.visibility = if (holder.btnStart.visibility == View.VISIBLE || holder.btnStop.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            holder.rowSecondary.visibility = if (holder.btnReboot.visibility == View.VISIBLE || holder.btnReset.visibility == View.VISIBLE) View.VISIBLE else View.GONE

            // Long-press opens snapshot dialog for Xen Orchestra connections
            holder.itemView.setOnLongClickListener {
                if (isXenOrchestra) {
                    showSnapshotDialog(vm)
                    true
                } else {
                    false
                }
            }

            holder.btnVnc.setOnClickListener { onAction(vm, "console") }
            holder.btnSsh.setOnClickListener { onAction(vm, "ssh") }
            holder.btnStart.setOnClickListener { onAction(vm, "start") }
            holder.btnStop.setOnClickListener { onAction(vm, "stop") }
            holder.btnReboot.setOnClickListener { onAction(vm, "reboot") }
            holder.btnReset.setOnClickListener { onAction(vm, "reset") }
        }

        override fun getItemCount() = vms.size

        private fun stateColor(state: String): Int = when (state.lowercase()) {
            "running" -> androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_success)
            "halted", "stopped" -> androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_error)
            else -> androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_warning)
        }

        private fun stateLabel(state: String): String = when (state.lowercase()) {
            "running" -> getString(R.string.vm_state_running)
            "halted", "stopped" -> getString(R.string.vm_state_stopped)
            "paused" -> getString(R.string.vm_state_paused)
            "suspended" -> getString(R.string.vm_state_suspended)
            else -> state.replaceFirstChar { it.uppercase() }
        }
    }

    // ======================== Snapshot Management Dialog ========================

    /**
     * Show snapshot management dialog for a VM
     */
    private fun showSnapshotDialog(vm: XCPngApiClient.XenVM) {
        val xoClient = currentXoClient ?: return

        val dialogView = layoutInflater.inflate(R.layout.dialog_vm_snapshots, null)
        val vmNameText = dialogView.findViewById<TextView>(R.id.vm_name_text)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progress_bar)
        val emptyStateText = dialogView.findViewById<TextView>(R.id.empty_state_text)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.snapshot_recycler_view)
        val createButton = dialogView.findViewById<Button>(R.id.create_snapshot_button)
        val closeButton = dialogView.findViewById<Button>(R.id.close_button)

        recyclerView.layoutManager = LinearLayoutManager(this)
        val vmLabel = safeText(vm.name, 64)
        vmNameText.text = getString(R.string.hypervisor_vm_label_fmt, vmLabel)

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .create()

        // Load snapshots
        lifecycleScope.launch {
            try {
                progressBar.visibility = View.VISIBLE
                val snapshots = xoClient.listSnapshots(vm.uuid)
                progressBar.visibility = View.GONE

                if (snapshots.isEmpty()) {
                    emptyStateText.setOnClickListener(null)
                    emptyStateText.visibility = View.VISIBLE
                    recyclerView.visibility = View.GONE
                } else {
                    emptyStateText.visibility = View.GONE
                    recyclerView.visibility = View.VISIBLE
                    recyclerView.adapter = SnapshotAdapter(snapshots) { snapshot, action ->
                        handleSnapshotAction(vm, snapshot, action, dialog)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to load snapshots", e)
                progressBar.visibility = View.GONE
                emptyStateText.text = getString(R.string.hypervisor_error_loading_snapshots_retry)
                emptyStateText.setOnClickListener { showSnapshotDialog(vm) }
                emptyStateText.visibility = View.VISIBLE
            }
        }

        createButton.setOnClickListener {
            showCreateSnapshotDialog(vm, dialog)
        }

        closeButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /**
     * Show create snapshot dialog
     */
    private fun showCreateSnapshotDialog(vm: XCPngApiClient.XenVM, parentDialog: androidx.appcompat.app.AlertDialog) {
        val form = DialogFields.form(this)
        val input = DialogFields.addText(
            form,
            hint = getString(R.string.xcpng_snapshot_name_hint),
            initial = "Snapshot ${System.currentTimeMillis()}",
            monospace = true
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.hypervisor_create_snapshot_title))
            .setMessage(getString(R.string.hypervisor_snapshot_name_prompt_fmt, safeText(vm.name, 64)))
            .setView(form.root)
            .setPositiveButton(getString(R.string.container_create)) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    showErrorSnackbar(message = getString(R.string.xcpng_snapshot_name_required))
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    try {
                        val success = currentXoClient?.createSnapshot(vm.uuid, name) ?: false
                        if (success) {
                            showStatusSnackbar(getString(R.string.hypervisor_snapshot_created))
                            parentDialog.dismiss()
                            // Refresh
                            showSnapshotDialog(vm)
                        } else {
                            showError(getString(R.string.xcpng_error_create_snapshot), getString(R.string.status_error))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Snapshot creation error")
                        showError(getString(R.string.hypervisor_error_prefix_fmt, mapped.message), getString(R.string.status_error), copyText = mapped.technicalDetail)
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /**
     * Handle snapshot actions (revert, delete)
     */
    private fun handleSnapshotAction(vm: XCPngApiClient.XenVM, snapshot: XenOrchestraApiClient.XoSnapshot, action: String, parentDialog: androidx.appcompat.app.AlertDialog) {
        // Both the VM name and the snapshot label are hypervisor-supplied, so clamp
        // them before they are interpolated into a dialog body or a log line.
        val vmLabel = safeText(vm.name, 64)
        val snapLabel = safeText(snapshot.name_label, 64)
        when (action) {
            "revert" -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.hypervisor_revert_snapshot_title))
                    .setMessage(getString(R.string.hypervisor_revert_snapshot_message_fmt, vmLabel, snapLabel))
                    .setPositiveButton(getString(R.string.hypervisor_revert_button)) { _, _ ->
                        lifecycleScope.launch {
                            try {
                                val success = currentXoClient?.revertSnapshot(vm.uuid, snapshot.id) ?: false
                                if (success) {
                                    showStatusSnackbar(getString(R.string.hypervisor_vm_reverted))
                                    parentDialog.dismiss()
                                } else {
                                    showError(getString(R.string.xcpng_error_revert), getString(R.string.status_error))
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Revert error")
                                showError(getString(R.string.hypervisor_error_prefix_fmt, mapped.message), getString(R.string.status_error), copyText = mapped.technicalDetail)
                            }
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }

            "delete" -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.hypervisor_delete_snapshot_title))
                    .setMessage(getString(R.string.hypervisor_delete_snapshot_message_fmt, snapLabel))
                    .setPositiveButton(getString(R.string.delete)) { _, _ ->
                        lifecycleScope.launch {
                            try {
                                val success = currentXoClient?.deleteSnapshot(vm.uuid, snapshot.id) ?: false
                                if (success) {
                                    showStatusSnackbar(getString(R.string.hypervisor_snapshot_deleted))
                                    parentDialog.dismiss()
                                    // Refresh
                                    showSnapshotDialog(vm)
                                } else {
                                    showError(getString(R.string.xcpng_error_delete_snapshot), getString(R.string.status_error))
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Snapshot delete error")
                                showError(getString(R.string.hypervisor_error_prefix_fmt, mapped.message), getString(R.string.status_error), copyText = mapped.technicalDetail)
                            }
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }
        }
    }

    /**
     * Snapshot adapter for RecyclerView
     */
    private inner class SnapshotAdapter(
        private val snapshots: List<XenOrchestraApiClient.XoSnapshot>,
        private val onAction: (XenOrchestraApiClient.XoSnapshot, String) -> Unit
    ) : RecyclerView.Adapter<SnapshotAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.snapshot_name)
            val time: TextView = view.findViewById(R.id.snapshot_time)
            val revertButton: Button = view.findViewById(R.id.revert_button)
            val deleteButton: Button = view.findViewById(R.id.delete_button)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_snapshot, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val snapshot = snapshots[position]

            holder.name.text = safeText(snapshot.name_label, 64)
            holder.time.text = getString(
                R.string.vmware_snapshot_created_time_fmt,
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(snapshot.snapshot_time))
            )

            holder.revertButton.setOnClickListener { onAction(snapshot, "revert") }
            holder.deleteButton.setOnClickListener { onAction(snapshot, "delete") }
        }

        override fun getItemCount() = snapshots.size
    }

    // ======================== Backup Job Management Dialog ========================

    /**
     * Show backup jobs management dialog
     */
    private fun showBackupJobsDialog() {
        val xoClient = currentXoClient ?: return

        val dialogView = layoutInflater.inflate(R.layout.dialog_backup_jobs, null)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progress_bar)
        val emptyStateText = dialogView.findViewById<TextView>(R.id.empty_state_text)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.backup_recycler_view)
        val refreshButton = dialogView.findViewById<Button>(R.id.refresh_button)
        val closeButton = dialogView.findViewById<Button>(R.id.close_button)

        recyclerView.layoutManager = LinearLayoutManager(this)

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .create()

        fun loadBackupJobs() {
            lifecycleScope.launch {
                try {
                    progressBar.visibility = View.VISIBLE
                    val jobs = xoClient.listBackupJobs()
                    progressBar.visibility = View.GONE

                    if (jobs.isEmpty()) {
                        emptyStateText.visibility = View.VISIBLE
                        recyclerView.visibility = View.GONE
                    } else {
                        emptyStateText.visibility = View.GONE
                        recyclerView.visibility = View.VISIBLE
                        recyclerView.adapter = BackupJobAdapter(jobs) { job, action ->
                            handleBackupJobAction(job, action, dialog)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Failed to load backup jobs", e)
                    progressBar.visibility = View.GONE
                    emptyStateText.text = getString(R.string.xcpng_error_loading_backup_jobs)
                    emptyStateText.visibility = View.VISIBLE
                }
            }
        }

        loadBackupJobs()

        refreshButton.setOnClickListener {
            loadBackupJobs()
        }

        closeButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /**
     * Handle backup job actions (trigger, view runs)
     */
    private fun handleBackupJobAction(job: XenOrchestraApiClient.XoBackupJob, action: String, parentDialog: androidx.appcompat.app.AlertDialog) {
        when (action) {
            "trigger" -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.xcpng_trigger_backup_title))
                    .setMessage(getString(R.string.xcpng_trigger_backup_message_fmt, safeText(job.name, 64)))
                    .setPositiveButton(getString(R.string.xcpng_trigger_button)) { _, _ ->
                        lifecycleScope.launch {
                            try {
                                val success = currentXoClient?.triggerBackup(job.id) ?: false
                                if (success) {
                                    showStatusSnackbar(getString(R.string.xcpng_backup_triggered))
                                } else {
                                    showError(getString(R.string.xcpng_error_trigger_backup), getString(R.string.status_error))
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Trigger backup error")
                                showError(getString(R.string.hypervisor_error_prefix_fmt, mapped.message), getString(R.string.status_error), copyText = mapped.technicalDetail)
                            }
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }

            "view_runs" -> {
                showBackupRunsDialog(job)
            }
        }
    }

    /**
     * Backup job adapter for RecyclerView
     */
    private inner class BackupJobAdapter(
        private val jobs: List<XenOrchestraApiClient.XoBackupJob>,
        private val onAction: (XenOrchestraApiClient.XoBackupJob, String) -> Unit
    ) : RecyclerView.Adapter<BackupJobAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.job_name)
            val mode: TextView = view.findViewById(R.id.job_mode)
            val status: TextView = view.findViewById(R.id.job_status)
            val schedule: TextView = view.findViewById(R.id.job_schedule)
            val vms: TextView = view.findViewById(R.id.job_vms)
            val triggerButton: Button = view.findViewById(R.id.trigger_button)
            val viewRunsButton: Button = view.findViewById(R.id.view_runs_button)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_backup_job, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val job = jobs[position]

            holder.name.text = safeText(job.name, 64)
            holder.mode.text = getString(R.string.xcpng_job_mode_fmt, safeText(job.mode, 32))
            holder.status.text = if (job.enabled) getString(R.string.xcpng_job_enabled) else getString(R.string.xcpng_job_disabled)
            holder.status.setTextColor(if (job.enabled) androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_success) else androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_warning))
            holder.schedule.text = getString(R.string.xcpng_job_schedule_fmt, job.schedule?.let { safeText(it, 48) } ?: getString(R.string.xcpng_schedule_manual))
            holder.vms.text = getString(R.string.xcpng_job_vms_fmt, job.vms.size)

            holder.triggerButton.setOnClickListener { onAction(job, "trigger") }
            holder.viewRunsButton.setOnClickListener { onAction(job, "view_runs") }
        }

        override fun getItemCount() = jobs.size
    }

    // ======================== Backup Runs Dialog ========================

    /**
     * Show backup runs dialog for a specific backup job
     */
    private fun showBackupRunsDialog(job: XenOrchestraApiClient.XoBackupJob) {
        val xoClient = currentXoClient ?: return

        val dialogView = layoutInflater.inflate(R.layout.dialog_backup_runs, null)
        val jobNameText = dialogView.findViewById<TextView>(R.id.job_name_text)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progress_bar)
        val emptyStateText = dialogView.findViewById<TextView>(R.id.empty_state_text)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.backup_runs_recycler_view)
        val refreshButton = dialogView.findViewById<Button>(R.id.refresh_button)
        val closeButton = dialogView.findViewById<Button>(R.id.close_button)

        recyclerView.layoutManager = LinearLayoutManager(this)
        jobNameText.text = getString(R.string.xcpng_backup_job_label_fmt, safeText(job.name, 64))

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .create()

        fun loadBackupRuns() {
            lifecycleScope.launch {
                try {
                    progressBar.visibility = View.VISIBLE
                    val runs = xoClient.getBackupRuns(job.id)
                    progressBar.visibility = View.GONE

                    if (runs.isEmpty()) {
                        emptyStateText.visibility = View.VISIBLE
                        recyclerView.visibility = View.GONE
                    } else {
                        emptyStateText.visibility = View.GONE
                        recyclerView.visibility = View.VISIBLE
                        recyclerView.adapter = BackupRunAdapter(runs)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Failed to load backup runs", e)
                    progressBar.visibility = View.GONE
                    emptyStateText.text = getString(R.string.xcpng_error_loading_backup_runs)
                    emptyStateText.visibility = View.VISIBLE
                }
            }
        }

        loadBackupRuns()

        refreshButton.setOnClickListener {
            loadBackupRuns()
        }

        closeButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /**
     * Backup run adapter for RecyclerView
     */
    private inner class BackupRunAdapter(
        private val runs: List<XenOrchestraApiClient.XoBackupRun>
    ) : RecyclerView.Adapter<BackupRunAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val status: TextView = view.findViewById(R.id.run_status)
            val date: TextView = view.findViewById(R.id.run_date)
            val duration: TextView = view.findViewById(R.id.run_duration)
            val result: TextView = view.findViewById(R.id.run_result)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_backup_run, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val run = runs[position]

            // Status with color
            when (run.status.lowercase()) {
                "success" -> {
                    holder.status.text = getString(R.string.xcpng_run_status_success)
                    holder.status.setTextColor(androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_success))
                }

                "failure", "error" -> {
                    holder.status.text = getString(R.string.xcpng_run_status_failed)
                    holder.status.setTextColor(androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_error))
                }

                "running", "in_progress" -> {
                    holder.status.text = getString(R.string.xcpng_run_status_running)
                    holder.status.setTextColor(androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_info))
                }

                else -> {
                    holder.status.text = getString(R.string.xcpng_run_status_other_fmt, safeText(run.status, 32))
                    holder.status.setTextColor(androidx.core.content.ContextCompat.getColor(this@XCPngManagerActivity, R.color.status_neutral))
                }
            }

            // Date
            val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            holder.date.text = dateFormat.format(java.util.Date(run.start))

            // Duration
            if (run.end != null && run.end > 0) {
                val durationMs = run.end - run.start
                val durationSec = durationMs / 1000
                val minutes = durationSec / 60
                val seconds = durationSec % 60
                holder.duration.text = getString(R.string.xcpng_duration_fmt, minutes, seconds)
            } else {
                holder.duration.text = getString(R.string.xcpng_duration_in_progress)
            }

            // Result
            // The result string is an unbounded server-side message, so cap it before display.
            holder.result.text = getString(R.string.xcpng_result_fmt, run.result?.let { safeText(it, 200) } ?: getString(R.string.xcpng_no_details))
        }

        override fun getItemCount() = runs.size
    }

    private fun showInfrastructureDialog() {
        lifecycleScope.launch {
            try {
                val xoClient = currentXoClient
                if (xoClient == null) {
                    showErrorSnackbar(message = getString(R.string.xcpng_not_connected_xo))
                    return@launch
                }

                // Fetch pools and hosts
                val pools = xoClient.listPools()
                val hosts = xoClient.listHosts()

                // Build infrastructure tree
                val message = buildString {
                    appendLine(getString(R.string.xcpng_infra_header))
                    appendLine()
                    appendLine(getString(R.string.xcpng_infra_pools_fmt, pools.size))
                    pools.forEach { pool ->
                        appendLine(getString(R.string.xcpng_infra_pool_name_fmt, safeText(pool.name_label, 64)))
                        appendLine(getString(R.string.xcpng_infra_pool_uuid_fmt, safeText(pool.uuid, 64)))
                    }
                    appendLine()
                    appendLine(getString(R.string.xcpng_infra_hosts_fmt, hosts.size))
                    hosts.forEach { host ->
                        val status = if (host.enabled) getString(R.string.xcpng_infra_host_status_enabled) else getString(R.string.xcpng_infra_host_status_disabled)
                        appendLine(getString(R.string.xcpng_infra_host_name_fmt, safeText(host.name_label, 64), status))
                        appendLine(getString(R.string.xcpng_infra_host_hostname_fmt, safeText(host.hostname, 64)))
                        val memGB = host.memory_total / (1024 * 1024 * 1024)
                        val memFreeGB = host.memory_free / (1024 * 1024 * 1024)
                        appendLine(getString(R.string.xcpng_infra_host_memory_fmt, memFreeGB, memGB))
                    }
                }

                if (isFinishing || isDestroyed) return@launch
                MaterialAlertDialogBuilder(this@XCPngManagerActivity)
                    .setTitle(getString(R.string.xcpng_infra_title))
                    .setMessage(message)
                    .setPositiveButton(getString(R.string.ok), null)
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@XCPngManagerActivity, TAG, e, "Failed to load infrastructure")
                if (!isFinishing && !isDestroyed) {
                    showErrorSnackbar(message = getString(R.string.hypervisor_error_prefix_fmt, mapped.message))
                }
            }
        }
    }

    private fun showStatusSnackbar(message: String) {
        val content = findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        // Cancel any in-flight HTTP calls so OkHttp does not retain Activity
        // references through callbacks past onDestroy.
        try {
            currentXoClient?.cancelAll()
        } catch (e: Exception) {
            Logger.w(TAG, "xo cancelAll: ${safeText(e.message)}")
        }
        try {
            currentClient?.cancelAll()
        } catch (e: Exception) {
            Logger.w(TAG, "xcp cancelAll: ${safeText(e.message)}")
        }
        // Drop the client references so a queued callback cannot resurrect a
        // connection through this destroyed activity.
        currentXoClient = null
        currentClient = null
        // Listeners are anonymous objects holding this Activity; the console
        // connections (owned by their tabs) outlive this screen.
        spawnedConsoleManagers.forEach { it.detachListener() }
        spawnedConsoleManagers.clear()
        super.onDestroy()
    }
}
