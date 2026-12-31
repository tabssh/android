package io.github.tabssh.ui.activities

import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.crypto.storage.HypervisorPasswordStore
import io.github.tabssh.hypervisor.proxmox.ProxmoxApiClient
import io.github.tabssh.hypervisor.vmware.VMwareApiClient
import io.github.tabssh.hypervisor.xcpng.XCPngApiClient
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import io.github.tabssh.ui.dialogs.promptProxmoxSecondFactor
import io.github.tabssh.ui.dialogs.promptSshKeyboardInteractive
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HypervisorEditActivity : TabSSHActivity() {

    // Edit screens use an up arrow instead of the hamburger, routed
    // through the same OnBackPressedDispatcher as system Back.
    override val navigationAffordance: NavigationAffordance = NavigationAffordance.UP

    private lateinit var app: TabSSHApplication
    private lateinit var toolbar: MaterialToolbar
    private lateinit var editName: TextInputEditText
    private lateinit var layoutName: com.google.android.material.textfield.TextInputLayout
    private lateinit var spinnerType: Spinner

    // Position of the type whose port the form currently holds; -1 until the first type is shown
    private var shownTypePosition = -1

    private lateinit var editHost: TextInputEditText
    private lateinit var editPort: TextInputEditText
    private lateinit var editUsername: TextInputEditText
    private lateinit var editPassword: TextInputEditText
    private lateinit var editRealm: TextInputEditText
    private lateinit var layoutRealm: LinearLayout
    private lateinit var layoutUsername: com.google.android.material.textfield.TextInputLayout
    private lateinit var layoutPassword: com.google.android.material.textfield.TextInputLayout
    private lateinit var layoutHost: com.google.android.material.textfield.TextInputLayout
    private lateinit var layoutPort: com.google.android.material.textfield.TextInputLayout
    private lateinit var layoutOci: LinearLayout
    private lateinit var buttonConfigureOci: MaterialButton
    private lateinit var switchVerifySsl: SwitchMaterial
    private lateinit var layoutApiType: com.google.android.material.textfield.TextInputLayout
    private lateinit var dropdownApiType: AutoCompleteTextView
    private lateinit var textApiTypeHint: TextView
    private lateinit var editNotes: TextInputEditText
    private lateinit var buttonTestConnection: MaterialButton
    private lateinit var buttonSave: MaterialButton
    private lateinit var buttonCancel: MaterialButton
    private lateinit var buttonImportHost: MaterialButton

    // Reusable account dropdown (added 2026-05-02). When set, the
    // host pulls username + password (+ optional realm) from the
    // account; the inline username/password/realm fields hide.
    private lateinit var dropdownAccount: AutoCompleteTextView
    private lateinit var layoutAccount: com.google.android.material.textfield.TextInputLayout
    private lateinit var dropdownAuthType: AutoCompleteTextView
    private lateinit var layoutAuthType: com.google.android.material.textfield.TextInputLayout
    private lateinit var layoutVmwareOauth: LinearLayout
    private lateinit var editOauthIssuer: TextInputEditText
    private lateinit var editOauthClientId: TextInputEditText
    private lateinit var editOauthAudience: TextInputEditText
    private lateinit var textAuthTypeHint: TextView
    private var selectedAuthType: String = "password"
    private val vmwareOAuthTestLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token = result.data?.getStringExtra(VMwareOAuthActivity.EXTRA_ACCESS_TOKEN)
        val host = editHost.text?.toString().orEmpty()
        val verifySsl = switchVerifySsl.isChecked
        val port = editPort.text?.toString()?.toIntOrNull() ?: 443
        lifecycleScope.launch {
            try {
                val ok = result.resultCode == RESULT_OK && !token.isNullOrBlank() && withContext(Dispatchers.IO) {
                    VMwareApiClient(
                        host = host,
                        username = "",
                        password = "",
                        verifySsl = verifySsl,
                        bearerToken = token,
                        port = port,
                        uiTextResolver = tabSSHApp.uiTextResolver
                    ).authenticate()
                }
                if (ok) {
                    showStatusSnackbar(getString(R.string.hypervisor_edit_test_successful))
                } else {
                    showErrorSnackbar(message = getString(R.string.hypervisor_edit_test_failed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("HypervisorEditActivity", "OAuth test connection failed: ${e.javaClass.simpleName}")
                if (!isFinishing && !isDestroyed) {
                    showErrorSnackbar(message = getString(R.string.hypervisor_edit_test_failed))
                }
            } finally {
                if (!isFinishing && !isDestroyed) {
                    buttonTestConnection.isEnabled = true
                    buttonTestConnection.text = getString(R.string.hypervisor_edit_test_connection_button)
                }
            }
        }
    }
    private var availableAccounts: List<io.github.tabssh.storage.database.entities.HypervisorAccount> = emptyList()
    private var selectedAccountId: Long? = null

    // SSH identity picker — visible only for LIBVIRT type. Maps display
    // label to StoredKey.keyId; "(none)" entry maps to null.
    private lateinit var dropdownSshIdentity: AutoCompleteTextView
    private lateinit var layoutSshIdentity: com.google.android.material.textfield.TextInputLayout
    private var availableSshKeys: List<io.github.tabssh.storage.database.entities.StoredKey> = emptyList()
    private var selectedSshIdentityId: String? = null

    private var hypervisorId: Long? = null
    private var editingHypervisor: HypervisorProfile? = null
    private var linkedConnectionId: String? = null

    // Captured from onCreate's savedInstanceState and applied once
    // loadHypervisor's async DB read finishes populating fields — applying
    // it any earlier would just be overwritten by the freshly loaded
    // record. Null on a fresh launch, or once consumed.
    private var pendingFormState: Bundle? = null

    /** Single-flight latch for [saveHypervisor] — blocks duplicate-row double taps. */
    private var isSaving = false

    /**
     * The types available in the spinner. OCI is intentionally omitted — new OCI
     * hypervisor connections should be managed via Cloud Accounts. HypervisorType.OCI
     * stays in the enum to preserve existing DB ordinals; we just hide it in the UI.
     */
    private val hypervisorTypes = listOf(
        HypervisorType.PROXMOX,
        HypervisorType.XCPNG,
        HypervisorType.VMWARE,
        HypervisorType.LIBVIRT
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_hypervisor_edit)
        pendingFormState = savedInstanceState

        app = tabSSHApp

        // Resolve the edit target BEFORE setupToolbar() — it picks the screen
        // title from hypervisorId, and reading it afterwards left every edit
        // session titled "Add Hypervisor".
        hypervisorId = intent.getLongExtra("hypervisor_id", -1).takeIf { it != -1L }

        setupViews()
        setupToolbar()
        setupSpinner()
        setupApiTypeDropdown()
        setupAccountDropdown()
        setupSshIdentityDropdown()
        setupClickListeners()
        setupUnsavedChangesGuard()

        val id = hypervisorId
        if (id != null) {
            loadHypervisor(id)
        } else {
            // New hypervisor — no async DB load to hang the restore off of
            // (unlike loadHypervisor's population), so apply any
            // rotation-carried form state right here.
            finishPopulatingFields()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        saveFormState(outState, findViewById(android.R.id.content))
        outState.putBoolean(KEY_HAS_UNSAVED_CHANGES, hasUnsavedChanges)
    }

    /**
     * Clears the dirty flag set while [loadHypervisor] programmatically
     * fills the form, then applies any rotation-carried [pendingFormState]
     * on top so in-progress edits win over the freshly
     * loaded record.
     */
    private fun finishPopulatingFields() {
        hasUnsavedChanges = false
        pendingFormState?.let { saved ->
            restoreFormState(saved, findViewById(android.R.id.content))
            hasUnsavedChanges = saved.getBoolean(KEY_HAS_UNSAVED_CHANGES, false)
            // The restored port belongs to the restored type
            shownTypePosition = spinnerType.selectedItemPosition
        }
        pendingFormState = null
    }

    /**
     * Wires every primary form field to flip [hasUnsavedChanges] and opts
     * this screen into the shared discard-confirmation guard
     * — system Back, the up arrow and the Cancel button all prompt the same
     * way once the user has actually changed something.
     */
    private fun setupUnsavedChangesGuard() {
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                hasUnsavedChanges = true
            }
        }
        editName.addTextChangedListener(watcher)
        editHost.addTextChangedListener(watcher)
        editPort.addTextChangedListener(watcher)
        editUsername.addTextChangedListener(watcher)
        editPassword.addTextChangedListener(watcher)
        editRealm.addTextChangedListener(watcher)
        editNotes.addTextChangedListener(watcher)
        dropdownApiType.addTextChangedListener(watcher)
        dropdownAccount.addTextChangedListener(watcher)
        dropdownAuthType.addTextChangedListener(watcher)
        editOauthIssuer.addTextChangedListener(watcher)
        editOauthClientId.addTextChangedListener(watcher)
        editOauthAudience.addTextChangedListener(watcher)
        dropdownSshIdentity.addTextChangedListener(watcher)
        switchVerifySsl.setOnCheckedChangeListener { _, checked ->
            hasUnsavedChanges = true
        }
        // This is the only listener on the type spinner: a second one set here used to replace the one that
        // adapts the form, so changing the type never changed the port, the sign-in choices or the fields.
        spinnerType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val typeChanged = position != shownTypePosition
                updateUIForType(position)
                if (typeChanged) hasUnsavedChanges = true
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        enableUnsavedChangesGuard()
    }

    /**
     * Populate the account dropdown with `(none — use inline credentials)`
     * + every saved `HypervisorAccount`. Selecting a real account hides
     * the inline username/password/realm rows; selecting "(none)" shows
     * them. The user can still pop into Hypervisor Accounts to add a
     * new one — they re-enter this screen and the new account appears.
     */
    private fun setupAccountDropdown() {
        lifecycleScope.launch {
            // app.database access triggers getDatabase() → Room.databaseBuilder().build()
            // which can open the SQLite connection synchronously. Force to IO so the
            // Main thread is never blocked by database initialization or migrations.
            availableAccounts = withContext(Dispatchers.IO) {
                try {
                    app.database.hypervisorAccountDao().getAllAccountsList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("HypervisorEditActivity", "Failed to load accounts", e)
                    emptyList()
                }
            }
            // Rebuild through the single adapter/listener owner. Publishing an
            // unfiltered adapter here raced setupSpinner()'s synchronous
            // refreshAccountDropdownForType(): whichever landed last won, so the
            // oci_api_key filter was silently defeated and the click listener
            // could index a different list than the one on screen.
            refreshAccountDropdown()
        }
    }

    /**
     * Load stored SSH keys and populate the identity dropdown. Only called for
     * LIBVIRT connections; the layout row starts hidden and is revealed by
     * [updateUIForType].
     */
    private fun setupSshIdentityDropdown() {
        lifecycleScope.launch {
            availableSshKeys = withContext(Dispatchers.IO) {
                try {
                    app.database.keyDao().getAllKeysList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("HypervisorEditActivity", "Failed to load SSH keys", e)
                    emptyList()
                }
            }
            val labels = mutableListOf(getString(R.string.hypervisor_edit_ssh_identity_none))
            labels += availableSshKeys.map { it.getDisplayName() }
            dropdownSshIdentity.setAdapter(
                ArrayAdapter(
                    this@HypervisorEditActivity,
                    android.R.layout.simple_dropdown_item_1line,
                    labels
                )
            )
            if (dropdownSshIdentity.text.isNullOrEmpty()) {
                dropdownSshIdentity.setText(labels.first(), false)
                selectedSshIdentityId = null
            }
            dropdownSshIdentity.setOnItemClickListener { _, _, position, _ ->
                selectedSshIdentityId = if (position == 0) {
                    null
                } else {
                    availableSshKeys.getOrNull(position - 1)?.keyId
                }
                // Hide password field when a key is selected; reveal it when reverting to none.
                // Only applies when no account is chosen (account selection owns layoutPassword too).
                if (selectedAccountId == null) {
                    layoutPassword.visibility = if (position > 0) View.GONE else View.VISIBLE
                }
            }
        }
    }

    /**
     * Hide/show the inline username/password/realm rows based on whether
     * an account is currently selected. Doesn't TOUCH the field values
     * — they remain as fallback if the user toggles back to "(none)".
     * `selectedAccountId` is the source of truth for save.
     */
    private fun applyAccountSelection(accountId: Long?) {
        selectedAccountId = accountId
        val accountChosen = accountId != null
        layoutUsername.visibility = if (accountChosen) View.GONE else View.VISIBLE
        layoutPassword.visibility = if (accountChosen) View.GONE else View.VISIBLE
        // Realm row visibility is driven by the selected hypervisor type (Proxmox-only).
        // When an account is chosen, realm is always hidden (the account row owns it).
        // When no account is chosen, restore type-driven visibility directly — do NOT
        // call updateUIForType() here: that calls refreshAccountDropdownForType() which
        // calls applyAccountSelection(null) again → infinite recursion → ANR.
        if (accountChosen) {
            layoutRealm.visibility = View.GONE
            selectedAuthType = availableAccounts.firstOrNull { it.id == accountId }?.authType ?: "password"
        } else {
            val isProxmox = hypervisorTypes.getOrNull(spinnerType.selectedItemPosition) == HypervisorType.PROXMOX
            layoutRealm.visibility = if (isProxmox) View.VISIBLE else View.GONE
            refreshAuthTypeDropdown(hypervisorTypes.getOrNull(spinnerType.selectedItemPosition) ?: HypervisorType.PROXMOX)
        }
        if (::layoutVmwareOauth.isInitialized) applyAuthTypeUi()
    }

    private fun setupViews() {
        toolbar = findViewById(R.id.toolbar)
        editName = findViewById(R.id.edit_name)
        layoutName = findViewById(R.id.layout_name)
        spinnerType = findViewById(R.id.spinner_type)
        editHost = findViewById(R.id.edit_host)
        editPort = findViewById(R.id.edit_port)
        editUsername = findViewById(R.id.edit_username)
        editPassword = findViewById(R.id.edit_password)
        editRealm = findViewById(R.id.edit_realm)
        layoutRealm = findViewById(R.id.layout_realm)
        layoutUsername = findViewById(R.id.layout_username)
        layoutPassword = findViewById(R.id.layout_password)
        layoutHost = findViewById(R.id.layout_host)
        layoutPort = findViewById(R.id.layout_port)
        layoutOci = findViewById(R.id.layout_oci)
        buttonConfigureOci = findViewById(R.id.button_configure_oci)
        switchVerifySsl = findViewById(R.id.switch_verify_ssl)
        layoutApiType = findViewById(R.id.layout_api_type)
        dropdownApiType = findViewById(R.id.dropdown_api_type)
        textApiTypeHint = findViewById(R.id.text_api_type_hint)
        editNotes = findViewById(R.id.edit_notes)
        buttonTestConnection = findViewById(R.id.button_test)
        buttonSave = findViewById(R.id.button_save)
        buttonCancel = findViewById(R.id.button_cancel)
        buttonImportHost = findViewById(R.id.button_import_host)
        dropdownAccount = findViewById(R.id.dropdown_account)
        layoutAccount = findViewById(R.id.layout_account)
        dropdownAuthType = findViewById(R.id.dropdown_auth_type)
        layoutAuthType = findViewById(R.id.layout_auth_type)
        layoutVmwareOauth = findViewById(R.id.layout_vmware_oauth)
        editOauthIssuer = findViewById(R.id.edit_oauth_issuer)
        editOauthClientId = findViewById(R.id.edit_oauth_client_id)
        editOauthAudience = findViewById(R.id.edit_oauth_audience)
        textAuthTypeHint = findViewById(R.id.text_auth_type_hint)
        dropdownSshIdentity = findViewById(R.id.dropdown_ssh_identity)
        layoutSshIdentity = findViewById(R.id.layout_ssh_identity)
    }

    private fun setupToolbar() {
        setSupportActionBar(toolbar)
        supportActionBar?.setTitle(
            if (hypervisorId != null) {
                R.string.activity_label_edit_hypervisor
            } else {
                R.string.hypervisor_edit_title_new
            }
        )
    }

    private fun setupSpinner() {
        // Build labels from the explicit hypervisorTypes list (OCI excluded).
        // Spinner positions map to hypervisorTypes indices, not raw enum ordinals.
        val labels = hypervisorTypes.map { type ->
            when (type) {
                HypervisorType.PROXMOX -> "Proxmox"
                HypervisorType.XCPNG -> "XCP-ng"
                HypervisorType.VMWARE -> "VMware"
                HypervisorType.LIBVIRT -> "QEMU/libvirt"
                else -> type.name
            }
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerType.adapter = adapter

        spinnerType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateUIForType(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        updateUIForType(0)
    }

    private fun setupApiTypeDropdown() {
        // Setup API type dropdown with values from arrays.xml
        val apiTypes = resources.getStringArray(R.array.api_type_entries)
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, apiTypes)
        dropdownApiType.setAdapter(adapter)

        // Set default to auto-detect
        dropdownApiType.setText(apiTypes[0], false)
    }

    private fun setupClickListeners() {
        buttonTestConnection.setOnClickListener {
            testConnection()
        }

        buttonSave.setOnClickListener {
            saveHypervisor()
        }

        buttonCancel.setOnClickListener {
            confirmDiscardIfNeeded { finish() }
        }

        buttonImportHost.setOnClickListener {
            showImportFromExistingHostDialog()
        }

        buttonConfigureOci.setOnClickListener {
            // Take the user to the Auth tab's VMs sub-tab in MainActivity
            // to create or edit an OCI virtualization identity.
            val intent = android.content.Intent(this, MainActivity::class.java)
            intent.putExtra("start_tab", io.github.tabssh.ui.adapters.MainTab.AUTH)
            intent.putExtra("start_sub_tab", io.github.tabssh.ui.adapters.AuthTab.VMS)
            intent.flags = android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            startActivity(intent)
        }
    }

    /**
     * Show dialog to import from an existing SSH connection
     */
    private fun showImportFromExistingHostDialog() {
        lifecycleScope.launch {
            try {
                // app.database access can trigger lazy init — run on IO.
                // Connections already added as a hypervisor (linked, or the same host) are not
                // offered again; the hypervisor being edited does not count against itself.
                val (connections, allCount) = withContext(Dispatchers.IO) {
                    val all = app.database.connectionDao().getAllConnectionsList()
                    val others = app.database.hypervisorDao().getAllList().filter { it.id != hypervisorId }
                    val linkedIds = others.mapNotNull { it.linkedConnectionId }.toSet()
                    val usedHosts = others.map { it.host.lowercase() }.toSet()
                    all.filter { it.id !in linkedIds && it.host.lowercase() !in usedHosts } to all.size
                }

                if (connections.isEmpty()) {
                    showStatusSnackbar(
                        getString(
                            if (allCount == 0) {
                                R.string.hypervisor_edit_no_connections_found
                            } else {
                                R.string.hypervisor_edit_all_connections_added
                            }
                        )
                    )
                    return@launch
                }

                // Build display list
                val connectionNames = connections.map { conn: io.github.tabssh.storage.database.entities.ConnectionProfile ->
                    getString(R.string.hypervisor_edit_connection_list_item, conn.getDisplayName(), conn.host)
                }.toTypedArray()

                MaterialAlertDialogBuilder(this@HypervisorEditActivity)
                    .setTitle(R.string.hypervisor_edit_import_title)
                    .setItems(connectionNames) { _: android.content.DialogInterface, which: Int ->
                        val selectedConnection = connections[which]
                        importFromConnection(selectedConnection)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("HypervisorEditActivity", "Failed to load connections for import", e)
                if (!isFinishing && !isDestroyed) {
                    showErrorSnackbar(
                        retry = { showImportFromExistingHostDialog() },
                        message = getString(R.string.hypervisor_edit_load_connections_error)
                    )
                }
            }
        }
    }

    /**
     * Import host details from an existing SSH connection
     */
    private fun importFromConnection(connection: io.github.tabssh.storage.database.entities.ConnectionProfile) {
        // Set linked connection ID
        linkedConnectionId = connection.id

        // Pre-fill fields from the connection
        editName.setText(connection.getDisplayName())
        editHost.setText(connection.host)
        editUsername.setText(connection.username)

        // Try to get password from secure storage (Keystore AES-GCM — must run on IO)
        lifecycleScope.launch {
            val password = withContext(Dispatchers.IO) {
                try {
                    app.securePasswordManager.retrievePassword(connection.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Never log the exception body — a Keystore/cipher failure can
                    // echo the plaintext it was handling. Presence only.
                    Logger.w(
                        "HypervisorEditActivity",
                        "Keystore password retrieval failed for imported connection: ${e.javaClass.simpleName}"
                    )
                    null
                }
            }
            // The awaited IO hop can land after the user has left the screen.
            if (isFinishing || isDestroyed) return@launch
            if (password != null) editPassword.setText(password)
        }

        // Update port based on hypervisor type
        when (hypervisorTypes.getOrNull(spinnerType.selectedItemPosition)) {
            HypervisorType.PROXMOX -> {
                editPort.setText("8006")
                editRealm.setText("pam")
            }

            HypervisorType.XCPNG -> editPort.setText("443")

            HypervisorType.VMWARE -> editPort.setText("443")

            HypervisorType.LIBVIRT -> editPort.setText(connection.port.toString())

            else -> {}
        }

        // Show confirmation
        showStatusSnackbar(getString(R.string.hypervisor_edit_imported_from, connection.host))
    }

    private fun updateUIForType(typePosition: Int) {
        val selectedType = hypervisorTypes.getOrNull(typePosition) ?: return
        HypervisorFormDefaults.portAfterSelection(shownTypePosition, typePosition, selectedType, editPort.text.toString())
            ?.let { editPort.setText(it) }
        shownTypePosition = typePosition
        val isLibvirt = selectedType == HypervisorType.LIBVIRT
        // SSH identity picker is LIBVIRT-only
        layoutSshIdentity.visibility = if (isLibvirt) View.VISIBLE else View.GONE
        // OCI panel is not exposed via this spinner; hide it always
        layoutOci.visibility = View.GONE
        layoutHost.visibility = View.VISIBLE
        layoutPort.visibility = View.VISIBLE
        layoutUsername.visibility = View.VISIBLE
        layoutPassword.visibility = View.VISIBLE
        // SSL verify does not apply to SSH-backed libvirt connections
        switchVerifySsl.visibility = if (isLibvirt) View.GONE else View.VISIBLE
        layoutAccount.visibility = View.VISIBLE

        refreshAccountDropdown()
        refreshAuthTypeDropdown(selectedType)

        when (selectedType) {
            HypervisorType.PROXMOX -> {
                layoutRealm.visibility = View.VISIBLE
                if (editRealm.text.toString().isEmpty()) editRealm.setText("pam")
                layoutApiType.visibility = View.GONE
                textApiTypeHint.visibility = View.GONE
            }

            HypervisorType.XCPNG -> {
                layoutRealm.visibility = View.GONE
                layoutApiType.visibility = View.VISIBLE
                textApiTypeHint.visibility = View.VISIBLE
                textApiTypeHint.text = getString(R.string.hypervisor_edit_api_hint_xcpng)
            }

            HypervisorType.VMWARE -> {
                layoutRealm.visibility = View.GONE
                layoutApiType.visibility = View.VISIBLE
                textApiTypeHint.visibility = View.VISIBLE
                textApiTypeHint.text = getString(R.string.hypervisor_edit_api_hint_vmware)
            }

            HypervisorType.LIBVIRT -> {
                layoutRealm.visibility = View.GONE
                layoutApiType.visibility = View.GONE
                textApiTypeHint.visibility = View.GONE
            }

            else -> {
                layoutRealm.visibility = View.GONE
                layoutApiType.visibility = View.GONE
                textApiTypeHint.visibility = View.GONE
            }
        }
    }

    private fun showStatusSnackbar(message: String) {
        val content = findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
    }

    private fun finishAfterSaveSnackbar(message: String) {
        val content = findViewById<View>(android.R.id.content)
        if (content == null || isFinishing || isDestroyed) {
            finish()
            return
        }
        Snackbar.make(content, message, Snackbar.LENGTH_SHORT)
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    finish()
                }
            })
            .show()
    }

    private fun refreshAuthTypeDropdown(type: HypervisorType) {
        val values = when (type) {
            HypervisorType.PROXMOX -> listOf(
                "password" to getString(R.string.hypervisor_auth_password),
                "proxmox_api_token" to getString(R.string.hypervisor_auth_proxmox_token)
            )

            HypervisorType.XCPNG -> listOf(
                "password" to getString(R.string.hypervisor_auth_password),
                "xo_api_token" to getString(R.string.hypervisor_auth_xo_token)
            )

            HypervisorType.VMWARE -> listOf(
                "password" to getString(R.string.hypervisor_auth_password),
                "vmware_oauth" to getString(R.string.hypervisor_auth_vmware_oauth)
            )

            else -> listOf("password" to getString(R.string.hypervisor_auth_password))
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, values.map { it.second })
        dropdownAuthType.setAdapter(adapter)
        val index = values.indexOfFirst { it.first == selectedAuthType }.takeIf { it >= 0 } ?: 0
        selectedAuthType = values[index].first
        dropdownAuthType.setText(values[index].second, false)
        dropdownAuthType.setOnItemClickListener { _, _, position, _ ->
            val nextAuthType = values.getOrNull(position)?.first ?: "password"
            if (nextAuthType != selectedAuthType) editPassword.setText("")
            selectedAuthType = nextAuthType
            applyAuthTypeUi()
        }
        val hasAccount = selectedAccountId != null
        layoutAuthType.visibility = if (hasAccount) View.GONE else View.VISIBLE
        if (hasAccount) {
            // Keep the current type while the accounts are still loading; resetting to password
            // here is what turned a saved token host back into a password host.
            val account = availableAccounts.firstOrNull { it.id == selectedAccountId }
            if (account != null) selectedAuthType = account.authType
        }
        applyAuthTypeUi()
    }

    private fun applyAuthTypeUi() {
        val isOAuth = selectedAuthType == "vmware_oauth"
        layoutVmwareOauth.visibility = if (isOAuth && selectedAccountId == null) View.VISIBLE else View.GONE
        val selectedType = hypervisorTypes.getOrNull(spinnerType.selectedItemPosition)
        textAuthTypeHint.text = if (selectedType == HypervisorType.PROXMOX && selectedAuthType == "proxmox_api_token") {
            getString(R.string.hypervisor_auth_proxmox_token_console_note)
        } else if (selectedType == HypervisorType.XCPNG && selectedAuthType == "xo_api_token") {
            getString(R.string.hypervisor_auth_xo_token_note)
        } else if (selectedType == HypervisorType.VMWARE && isOAuth) {
            getString(R.string.hypervisor_auth_vmware_oauth_note)
        } else {
            ""
        }
        textAuthTypeHint.visibility = if (textAuthTypeHint.text.isNotBlank()) View.VISIBLE else View.GONE
        if (selectedAccountId == null) {
            layoutUsername.visibility = if (isOAuth) View.GONE else View.VISIBLE
            layoutPassword.visibility = if (isOAuth) View.GONE else View.VISIBLE
        }
        val tokenMode = selectedAuthType != "password"
        layoutUsername.hint = getString(
            if (selectedAuthType == "proxmox_api_token") {
                R.string.hypervisor_auth_proxmox_token_user_hint
            } else {
                R.string.username_hint
            }
        )
        layoutPassword.hint = getString(
            if (tokenMode && !isOAuth) R.string.hypervisor_auth_token_secret_hint else R.string.password_hint
        )
    }

    /**
     * Sole owner of the account dropdown's adapter AND its item-click listener —
     * the two must always be built from the same filtered list or a tap resolves
     * to the wrong account. OCI accounts are never selectable from this screen.
     *
     * Re-selects the current [selectedAccountId] if it is still in the filtered
     * list; otherwise clears to "(none)".
     */
    private fun refreshAccountDropdown() {
        val selectedType = hypervisorTypes.getOrNull(spinnerType.selectedItemPosition)
        val compatibleTypes = when (selectedType) {
            HypervisorType.PROXMOX -> setOf("password", "proxmox_api_token")
            HypervisorType.XCPNG -> setOf("password", "xo_api_token")
            else -> setOf("password")
        }
        val filtered = availableAccounts.filter { acc -> acc.authType in compatibleTypes }
        val labels = mutableListOf(getString(R.string.hypervisor_edit_account_none))
        labels += filtered.map { it.getDisplayName() }
        dropdownAccount.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels)
        )
        val currentId = selectedAccountId
        val matchIdx = if (currentId != null) {
            filtered.indexOfFirst { it.id == currentId }
                .takeIf { it >= 0 }?.plus(1) ?: 0
        } else {
            0
        }
        dropdownAccount.setText(labels[matchIdx], false)
        applyAccountSelection(if (matchIdx == 0) null else filtered[matchIdx - 1].id)

        dropdownAccount.setOnItemClickListener { _, _, position, _ ->
            val acc = if (position == 0) null else filtered.getOrNull(position - 1)
            applyAccountSelection(acc?.id)
        }
    }

    private fun loadHypervisor(id: Long) {
        lifecycleScope.launch {
            try {
                // DB access triggers app.database lazy init — run on IO to avoid
                // blocking the main thread (ANR). HypervisorPasswordStore.retrieve()
                // has its own withContext(Dispatchers.IO) so it is safe here too.
                val hypervisor = withContext(Dispatchers.IO) {
                    app.database.hypervisorDao().getById(id)
                }
                if (hypervisor != null) {
                    // OCI profiles are no longer editable here; direct users to Cloud Accounts.
                    if (hypervisor.type == HypervisorType.OCI) {
                        com.google.android.material.snackbar.Snackbar.make(
                            findViewById(android.R.id.content),
                            getString(R.string.hypervisor_edit_oci_moved_message),
                            com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                        ).show()
                        finish()
                        return@launch
                    }

                    editingHypervisor = hypervisor
                    linkedConnectionId = hypervisor.linkedConnectionId

                    editName.setText(hypervisor.name)
                    val typeIdx = hypervisorTypes.indexOf(hypervisor.type).takeIf { it >= 0 } ?: 0
                    // Set before the spinner callback can rebuild the auth dropdown from it.
                    selectedAuthType = hypervisor.authType
                    shownTypePosition = typeIdx
                    spinnerType.setSelection(typeIdx)
                    editHost.setText(hypervisor.host)
                    editPort.setText(hypervisor.port.toString())
                    editUsername.setText(hypervisor.username)
                    // P1 fix: hypervisor passwords now live in the
                    // Keystore-backed SecurePasswordManager. The DB
                    // column is empty for migrated rows; legacy rows
                    // are auto-migrated on first read by the helper.
                    editPassword.setText(
                        HypervisorPasswordStore.retrieve(this@HypervisorEditActivity, hypervisor)
                    )
                    editRealm.setText(hypervisor.realm ?: "pam")
                    editOauthIssuer.setText(hypervisor.oauthIssuerUrl.orEmpty())
                    editOauthClientId.setText(hypervisor.oauthClientId.orEmpty())
                    editOauthAudience.setText(hypervisor.oauthAudience.orEmpty())
                    switchVerifySsl.isChecked = hypervisor.verifySsl

                    // Account dropdown — re-fetch on IO for the same reason, then
                    // hand off to the single adapter/listener owner so the saved
                    // account is re-selected against the same filtered list the
                    // click listener indexes into.
                    availableAccounts = withContext(Dispatchers.IO) {
                        try {
                            app.database.hypervisorAccountDao().getAllAccountsList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    selectedAccountId = hypervisor.accountId
                    refreshAccountDropdown()
                    refreshAuthTypeDropdown(hypervisor.type)

                    // Load API type override
                    val apiTypeEntries = resources.getStringArray(R.array.api_type_entries)
                    val apiTypeValues = resources.getStringArray(R.array.api_type_values)
                    val apiTypeIndex = apiTypeValues.indexOf(hypervisor.apiTypeOverride)
                    if (apiTypeIndex >= 0) {
                        dropdownApiType.setText(apiTypeEntries[apiTypeIndex], false)
                    }

                    editNotes.setText(hypervisor.notes ?: "")

                    // SSH identity dropdown — re-load keys on IO and pre-select the
                    // saved identity when editing an existing LIBVIRT profile.
                    if (hypervisor.type == HypervisorType.LIBVIRT) {
                        val keys = withContext(Dispatchers.IO) {
                            try {
                                app.database.keyDao().getAllKeysList()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        availableSshKeys = keys
                        val keyLabels = mutableListOf(getString(R.string.hypervisor_edit_ssh_identity_none))
                        keyLabels += keys.map { it.getDisplayName() }
                        dropdownSshIdentity.setAdapter(
                            ArrayAdapter(
                                this@HypervisorEditActivity,
                                android.R.layout.simple_dropdown_item_1line,
                                keyLabels
                            )
                        )
                        val keyIdx = if (hypervisor.sshIdentityId != null) {
                            keys.indexOfFirst { it.keyId == hypervisor.sshIdentityId }
                                .takeIf { it >= 0 }?.plus(1) ?: 0
                        } else {
                            0
                        }
                        dropdownSshIdentity.setText(keyLabels[keyIdx], false)
                        selectedSshIdentityId = if (keyIdx == 0) null else keys[keyIdx - 1].keyId
                        // Reflect key selection in password field visibility immediately on load.
                        if (selectedSshIdentityId != null && selectedAccountId == null) {
                            layoutPassword.visibility = View.GONE
                        }
                    }
                    // Fields above fired TextWatchers as they were populated —
                    // clear the dirty flag now, then apply any rotation-carried
                    // edits on top.
                    finishPopulatingFields()
                }
            } catch (e: CancellationException) {
                // Activity scope cancelled — not a load failure; never finish() here.
                throw e
            } catch (e: Exception) {
                Logger.e("HypervisorEditActivity", "Failed to load hypervisor", e)
                showError(getString(R.string.hypervisor_edit_load_failed), getString(R.string.status_error))
                finish()
            }
        }
    }

    private fun testConnection() {
        if (!validateFields()) return

        val selectedType = hypervisorTypes[spinnerType.selectedItemPosition]
        if (selectedType == HypervisorType.VMWARE && selectedAuthType == "vmware_oauth") {
            testVmwareOAuthConnection()
            return
        }

        buttonTestConnection.isEnabled = false
        buttonTestConnection.text = getString(R.string.conn_edit_testing_ellipsis)

        lifecycleScope.launch {
            try {
                val type = hypervisorTypes[spinnerType.selectedItemPosition]
                val host = editHost.text.toString()
                val port = editPort.text.toString().toInt()
                val verifySsl = switchVerifySsl.isChecked

                // Resolve credentials: account row takes precedence over inline fields.
                val accountId = selectedAccountId
                val account = accountId?.let { id ->
                    withContext(Dispatchers.IO) {
                        try {
                            app.database.hypervisorAccountDao().getById(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                var username = account?.username ?: editUsername.text.toString()
                var password = if (account != null) {
                    withContext(Dispatchers.IO) {
                        HypervisorPasswordStore.retrieveAccountPassword(
                            app,
                            account.id
                        )
                    } ?: ""
                } else {
                    editPassword.text.toString()
                }
                val realm = account?.realm ?: editRealm.text.toString()
                val authType = account?.authType ?: selectedAuthType
                if (account == null && authType == "proxmox_api_token") {
                    io.github.tabssh.hypervisor.proxmox.ProxmoxTokenParser.normalise(username, password)
                        .let { (u, pw) ->
                            username = u
                            password = pw
                        }
                }

                var success = false
                when (type) {
                    HypervisorType.PROXMOX -> {
                        val client = ProxmoxApiClient(
                            host,
                            port,
                            username,
                            password,
                            realm,
                            verifySsl = verifySsl,
                            authType = authType,
                            uiTextResolver = app.uiTextResolver
                        )
                        success = client.authenticate {
                            withContext(Dispatchers.Main) { promptProxmoxSecondFactor() }
                        }
                    }

                    HypervisorType.XCPNG -> {
                        if (authType == "xo_api_token") {
                            val client = io.github.tabssh.hypervisor.xcpng.XenOrchestraApiClient(
                                host = host,
                                port = port,
                                email = username,
                                password = password,
                                verifySsl = verifySsl,
                                authType = authType,
                                uiTextResolver = app.uiTextResolver
                            )
                            success = client.authenticate()
                        } else {
                            val client = XCPngApiClient(host, port, username, password, verifySsl, uiTextResolver = app.uiTextResolver)
                            success = client.authenticate()
                        }
                    }

                    HypervisorType.VMWARE -> {
                        val client = VMwareApiClient(host, username, password, verifySsl, uiTextResolver = app.uiTextResolver)
                        success = client.authenticate()
                    }

                    HypervisorType.LIBVIRT -> {
                        // SSH-based; just do a quick connect/disconnect
                        val client = io.github.tabssh.hypervisor.libvirt.LibvirtApiClient(
                            app,
                            io.github.tabssh.storage.database.entities.HypervisorProfile(
                                name = "",
                                type = HypervisorType.LIBVIRT,
                                host = host,
                                port = port,
                                username = username,
                                verifySsl = verifySsl,
                                sshIdentityId = selectedSshIdentityId
                            ),
                            passwordOverride = password,
                            keyboardInteractivePrompt = { prompts, echo, cachedPassword ->
                                promptSshKeyboardInteractive(prompts, echo, cachedPassword)
                            },
                            uiTextResolver = app.uiTextResolver
                        )
                        client.connect()
                        client.disconnect()
                        success = true
                    }

                    else -> {
                        showErrorSnackbar(message = getString(R.string.hypervisor_edit_test_not_supported))
                    }
                }

                if (success) {
                    showStatusSnackbar(getString(R.string.hypervisor_edit_test_successful))
                } else {
                    showError(getString(R.string.hypervisor_edit_test_failed), getString(R.string.status_error))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: io.github.tabssh.hypervisor.proxmox.PasskeyNotSupportedException) {
                showError(getString(R.string.proxmox_connect_passkey_unsupported), getString(R.string.status_error))
            } catch (e: Exception) {
                Logger.w("HypervisorEditActivity", "Test connection failed: ${e.javaClass.simpleName}")
                showError(getString(R.string.hypervisor_edit_test_failed), getString(R.string.status_error))
            } finally {
                if (!isFinishing && !isDestroyed) {
                    buttonTestConnection.isEnabled = true
                    buttonTestConnection.text = getString(R.string.hypervisor_edit_test_connection_button)
                }
            }
        }
    }

    private fun testVmwareOAuthConnection() {
        val issuer = editOauthIssuer.text?.toString()?.trim().orEmpty()
        val clientId = editOauthClientId.text?.toString()?.trim().orEmpty()
        if (issuer.isBlank() || clientId.isBlank()) {
            showError(getString(R.string.vmware_oauth_config_required), getString(R.string.status_error))
            return
        }
        buttonTestConnection.isEnabled = false
        buttonTestConnection.text = getString(R.string.conn_edit_testing_ellipsis)
        vmwareOAuthTestLauncher.launch(
            android.content.Intent(this, VMwareOAuthActivity::class.java)
                .putExtra(VMwareOAuthActivity.EXTRA_ISSUER, issuer)
                .putExtra(VMwareOAuthActivity.EXTRA_CLIENT_ID, clientId)
                .putExtra(VMwareOAuthActivity.EXTRA_AUDIENCE, editOauthAudience.text?.toString()?.trim())
                .putExtra(VMwareOAuthActivity.EXTRA_HOST, editHost.text.toString().trim())
                .putExtra(VMwareOAuthActivity.EXTRA_PORT, editPort.text.toString().toInt())
                .putExtra(VMwareOAuthActivity.EXTRA_VERIFY_SSL, switchVerifySsl.isChecked)
        )
    }

    private fun saveHypervisor() {
        if (!validateFields()) return
        // A second tap while the first save coroutine is still in flight used to
        // run the whole insert path again and create a duplicate hypervisor row.
        if (isSaving) return
        isSaving = true
        buttonSave.isEnabled = false

        lifecycleScope.launch {
            try {
                val type = hypervisorTypes[spinnerType.selectedItemPosition]

                // Get API type override value
                val apiTypeEntries = resources.getStringArray(R.array.api_type_entries)
                val apiTypeValues = resources.getStringArray(R.array.api_type_values)
                val selectedApiType = dropdownApiType.text.toString()
                val apiTypeIndex = apiTypeEntries.indexOf(selectedApiType)
                val apiTypeOverride = if (apiTypeIndex >= 0) apiTypeValues[apiTypeIndex] else "auto"

                // The entity has no password column (schema v14) — the secret
                // is routed through the Keystore-backed HypervisorPasswordStore
                // below.
                //
                // Account-aware: if the user picked a reusable
                // HypervisorAccount from the dropdown, we store the
                // accountId on the row, and skip writing inline username
                // / password / realm (those resolve from the account at
                // connect time via HypervisorPasswordStore.resolveCredentials).
                val accountId = selectedAccountId
                val effectiveAuthType = if (accountId != null) {
                    availableAccounts.firstOrNull { it.id == accountId }?.authType ?: "password"
                } else {
                    selectedAuthType
                }
                val rawPassword = editPassword.text.toString()
                val rawUsername = editUsername.text.toString()
                val (tokenUsername, plaintextPassword) = if (accountId == null && effectiveAuthType == "proxmox_api_token") {
                    io.github.tabssh.hypervisor.proxmox.ProxmoxTokenParser.normalise(rawUsername, rawPassword)
                } else {
                    rawUsername to rawPassword
                }
                val hypervisor = HypervisorProfile(
                    id = hypervisorId ?: 0,
                    name = editName.text.toString(),
                    type = type,
                    host = editHost.text.toString(),
                    port = editPort.text.toString().toInt(),
                    username = if (accountId != null) "" else tokenUsername,
                    realm = if (accountId != null) {
                        // Account is the realm source-of-truth when set.
                        // Per-host realm override stays a future option.
                        null
                    } else if (type == HypervisorType.PROXMOX) {
                        editRealm.text.toString()
                    } else {
                        null
                    },
                    verifySsl = switchVerifySsl.isChecked,
                    pinnedCertSha256 = editingHypervisor?.pinnedCertSha256,
                    apiTypeOverride = apiTypeOverride,
                    linkedConnectionId = linkedConnectionId,
                    accountId = accountId,
                    authType = effectiveAuthType,
                    oauthIssuerUrl = editOauthIssuer.text?.toString()?.trim()?.takeIf { it.isNotBlank() },
                    oauthClientId = editOauthClientId.text?.toString()?.trim()?.takeIf { it.isNotBlank() },
                    oauthAudience = editOauthAudience.text?.toString()?.trim()?.takeIf { it.isNotBlank() },
                    notes = editNotes.text.toString().takeIf { it.isNotBlank() },
                    lastConnected = editingHypervisor?.lastConnected ?: 0,
                    connectionCount = editingHypervisor?.connectionCount ?: 0,
                    createdAt = editingHypervisor?.createdAt ?: System.currentTimeMillis(),
                    sshIdentityId = if (type == HypervisorType.LIBVIRT) selectedSshIdentityId else null,
                    modifiedAt = System.currentTimeMillis()
                )

                val existingId = hypervisorId
                val savedId = if (existingId != null) {
                    app.database.hypervisorDao().update(hypervisor)
                    existingId
                } else {
                    val newId = app.database.hypervisorDao().insert(hypervisor)
                    newId
                }

                // The DB row is committed at this point. Cancelling here (user
                // backs out, activity destroyed) would leave a saved hypervisor
                // whose Keystore secret was never written, or an account-linked
                // row still carrying a stale inline password. NonCancellable
                // keeps the credential state consistent with the row.
                val storeOk = withContext(NonCancellable) {
                    if (accountId == null) {
                        if (effectiveAuthType == "vmware_oauth") {
                            HypervisorPasswordStore.clear(this@HypervisorEditActivity, savedId)
                            true
                        } else if (plaintextPassword.isNotBlank()) {
                            // Inline-credential path: persist the per-host password.
                            HypervisorPasswordStore.store(
                                this@HypervisorEditActivity,
                                savedId,
                                plaintextPassword
                            )
                        } else {
                            // Blank password (LIBVIRT + SSH key only) leaves any existing
                            // Keystore entry intact — the user may want it as a fallback.
                            true
                        }
                    } else {
                        // Account-linked: drop any per-host password we may
                        // have left over from a previous inline configuration
                        // so a future account-detach doesn't surface a stale
                        // ghost credential. clear() is suspend + dispatches to IO internally.
                        HypervisorPasswordStore.clear(this@HypervisorEditActivity, savedId)
                        true
                    }
                }
                // Save succeeded — clear the dirty flag so a stray Back/Cancel
                // press during teardown doesn't prompt for discard.
                hasUnsavedChanges = false
                val savedMessage = getString(
                    if (existingId != null) R.string.hypervisor_edit_updated_toast else R.string.hypervisor_edit_added_toast,
                    hypervisor.name
                )
                if (storeOk) {
                    finishAfterSaveSnackbar(savedMessage)
                } else {
                    MaterialAlertDialogBuilder(this@HypervisorEditActivity)
                        .setTitle(R.string.status_error)
                        .setMessage(R.string.hypervisor_edit_password_insecure_warning)
                        .setPositiveButton(R.string.ok) { _, _ -> finishAfterSaveSnackbar(savedMessage) }
                        .show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("HypervisorEditActivity", "Failed to save hypervisor: ${e.javaClass.simpleName}")
                showError(
                    getString(R.string.main_quick_connect_save_failed, getString(R.string.error_mapper_generic)),
                    getString(R.string.status_error)
                )
            } finally {
                isSaving = false
                if (!isFinishing && !isDestroyed) buttonSave.isEnabled = true
            }
        }
    }

    private fun validateFields(): Boolean {
        clearFieldErrors()
        if (editName.text.toString().isBlank()) {
            layoutName.error = getString(R.string.xcpng_name_required)
            return false
        }
        val host = editHost.text.toString().trim()
        if (host.isBlank()) {
            layoutHost.error = getString(R.string.vnc_host_edit_host_required)
            return false
        }
        // The host is concatenated into the https:// base URL of the Proxmox /
        // XCP-ng / VMware clients and passed to JSch for libvirt. Whitespace,
        // CR/LF, a scheme, or an embedded path/credential there is either a
        // request-splitting primitive or silently redirects the connection.
        if (!isValidHostValue(host)) {
            layoutHost.error = getString(R.string.hypervisor_edit_invalid_host)
            return false
        }
        if (editPort.text.toString().isBlank()) {
            layoutPort.error = getString(R.string.conn_edit_port_required)
            return false
        }
        // Skip inline credential checks when a reusable account is selected;
        // those fields are hidden and credentials resolve from the account.
        if (selectedAccountId == null) {
            val selectedType = hypervisorTypes.getOrNull(spinnerType.selectedItemPosition)
            // A full Proxmox token (user@realm!id:secret) pasted into either field fills both.
            if (selectedType == HypervisorType.PROXMOX && selectedAuthType == "proxmox_api_token") {
                val (tokenUser, tokenSecret) = io.github.tabssh.hypervisor.proxmox.ProxmoxTokenParser
                    .normalise(editUsername.text.toString(), editPassword.text.toString())
                if (tokenUser != editUsername.text.toString()) editUsername.setText(tokenUser)
                if (tokenSecret != editPassword.text.toString()) editPassword.setText(tokenSecret)
            }
            val isOAuth = selectedType == HypervisorType.VMWARE && selectedAuthType == "vmware_oauth"
            val usernameOptional = selectedType == HypervisorType.XCPNG && selectedAuthType == "xo_api_token"
            if (isOAuth) {
                if (editOauthIssuer.text.toString().isBlank() || editOauthClientId.text.toString().isBlank()) {
                    showError(getString(R.string.vmware_oauth_config_required), getString(R.string.status_error))
                    return false
                }
            } else if (!usernameOptional && editUsername.text.toString().isBlank()) {
                layoutUsername.error = getString(R.string.identity_username_required)
                return false
            }
            // Password is optional for LIBVIRT when an SSH key identity is
            // selected — the key alone is sufficient for pubkey auth.
            val isLibvirtWithKey = hypervisorTypes.getOrNull(spinnerType.selectedItemPosition) == HypervisorType.LIBVIRT &&
                selectedSshIdentityId != null
            if (!isOAuth && !isLibvirtWithKey && editPassword.text.toString().isBlank()) {
                layoutPassword.error = getString(R.string.hypervisor_edit_password_required)
                return false
            }
        }

        val port = editPort.text.toString().toIntOrNull()
        if (port == null || port !in 1..65535) {
            layoutPort.error = getString(R.string.hypervisor_edit_invalid_port)
            return false
        }

        return true
    }

    /** Clears every field's TextInputLayout error before a fresh validation pass. */
    private fun clearFieldErrors() {
        layoutName.error = null
        layoutHost.error = null
        layoutPort.error = null
        layoutUsername.error = null
        layoutPassword.error = null
    }

    // Companion-scoped and internal so the pure validation/redaction logic is
    // unit-testable without inflating the activity.
    internal companion object {
        /** Upper bound on an error detail surfaced in a dialog. */
        private const val MAX_DETAIL_LENGTH = 300

        // Bundle key for the dirty flag saved/restored across rotation.
        private const val KEY_HAS_UNSAVED_CHANGES = "has_unsaved_changes"

        /**
         * True when [host] is usable as a bare hostname / IPv4 / bracketed-IPv6
         * authority. Rejects anything carrying a scheme, userinfo, port, path,
         * query, whitespace or control character — all of which either redirect
         * the connection somewhere else or split the constructed request.
         */
        internal fun isValidHostValue(host: String): Boolean {
            if (host.isBlank() || host.length > 255) return false
            if (host.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
            if (host.contains("://") || host.contains('/') || host.contains('@') ||
                host.contains('?') || host.contains('#') || host.contains('\\')
            ) {
                return false
            }
            // Bracketed IPv6 literal: [::1], [fe80::1%eth0]
            if (host.startsWith("[")) {
                return host.endsWith("]") &&
                    host.length > 2 &&
                    host.drop(1).dropLast(1).all { it.isLetterOrDigit() || it == ':' || it == '%' || it == '.' }
            }
            // A bare colon means a port was typed into the host field; the port
            // has its own validated input and must not be smuggled in here.
            if (host.contains(':')) return false
            return host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
        }

        /**
         * Make a server-supplied or exception-supplied detail safe to put in a
         * dialog: strip control characters (log/UI forging) and bound the
         * length so a multi-kilobyte error body cannot fill the screen.
         */
        internal fun safeDetail(detail: String?): String {
            val cleaned = detail.orEmpty().filterNot { ch ->
                val code = ch.code
                code < 0x20 || code in 0x7F..0x9F ||
                    code in 0x202A..0x202E || code in 0x2066..0x2069
            }.trim().take(MAX_DETAIL_LENGTH)
            return cleaned.ifBlank { "unknown error" }
        }
    }
}
