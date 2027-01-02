package io.github.tabssh.ui.activities

import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.backup.BackupManager
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.storage.database.entities.ConnectionSettingsResolver
import io.github.tabssh.ui.utils.showSecurely
import io.github.tabssh.utils.ThrowableMapper
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Import / Export screen.
 * All import/export logic previously in MainActivity lives here.
 * Launched from Settings → Import / Export preference.
 */
class ImportExportActivity : TabSSHActivity() {

    private lateinit var app: TabSSHApplication

    // Nullable so click handlers can detect "not yet ready" without crashing.
    // Initialized on Dispatchers.IO in onCreate because BackupManager's constructor
    // seeds BouncyCastle's DRBG which can block briefly on cold start.
    private var backupManager: BackupManager? = null

    // SAF launcher — restore from a ZIP backup
    private val importConnectionsLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { showRestoreModeDialog(it) }
    }

    // SAF launcher — write a ZIP backup
    private val exportConnectionsLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { exportBackupToUri(it) }
    }

    // SAF launcher — open an SSH config text file
    private val importSSHConfigLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { importSSHConfigFromUri(it) }
    }

    // SAF launcher — open a CSV/JSON/PuTTY .reg/Terraform file for bulk import
    private val bulkImportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { bulkImportFromUri(it) }
    }

    // SAF launcher — write an SSH config text file
    private val exportSshConfigLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        uri?.let { exportSshConfigToUri(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_import_export)

        app = tabSSHApp

        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        // BackupManager's constructor creates SyncEncryptor, which seeds BouncyCastle's
        // DRBG — a potentially blocking operation. Initialise on IO so onCreate returns
        // immediately; all usages are inside coroutines triggered by user actions.
        lifecycleScope.launch(Dispatchers.IO) {
            backupManager = BackupManager(this@ImportExportActivity)
        }

        // Wire card click listeners
        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_import_ssh)
            .setOnClickListener {
                io.github.tabssh.ui.dialogs.ImportExportChooserDialog.showImportSource(
                    this,
                    onFile = { importSSHConfigLauncher.launch(arrayOf("*/*")) },
                    onPaste = {
                        io.github.tabssh.ui.dialogs.TextImportDialog.show(
                            this,
                            getString(R.string.import_export_import_ssh_config_title)
                        ) { text -> importSSHConfigText(text) }
                    }
                )
            }

        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_export_ssh)
            .setOnClickListener {
                io.github.tabssh.ui.dialogs.ImportExportChooserDialog.showExportTarget(
                    this,
                    onFile = { exportSshConfigLauncher.launch("ssh_config_${System.currentTimeMillis() / 1000}.txt") },
                    onText = { showSshConfigExportText() }
                )
            }

        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_bulk_import)
            .setOnClickListener {
                io.github.tabssh.ui.dialogs.ImportExportChooserDialog.showImportSource(
                    this,
                    onFile = { bulkImportLauncher.launch(arrayOf("*/*")) },
                    onPaste = {
                        io.github.tabssh.ui.dialogs.TextImportDialog.show(
                            this,
                            getString(R.string.import_export_bulk_import_title)
                        ) { text -> bulkImportText(text) }
                    }
                )
            }

        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_pair_qr)
            .setOnClickListener {
                startActivity(Intent(this, ImportFromQrActivity::class.java))
            }

        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_import_backup)
            .setOnClickListener {
                importConnectionsLauncher.launch(arrayOf("application/zip", "application/json"))
            }

        findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_export_backup)
            .setOnClickListener {
                exportConnectionsLauncher.launch("tabssh_connections_${System.currentTimeMillis()}.zip")
            }
    }

    /**
     * Ask the user whether to merge the backup into the current data (default,
     * safe) or replace everything with an exact snapshot of the backup, then
     * continue the restore flow with that choice.
     */
    private fun showRestoreModeDialog(uri: android.net.Uri) {
        val radioGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.VERTICAL
            setPadding(64, 32, 64, 0)
        }
        val mergeOption = android.widget.RadioButton(this).apply {
            text = getString(R.string.restore_mode_merge)
            id = android.view.View.generateViewId()
            isChecked = true
        }
        val replaceOption = android.widget.RadioButton(this).apply {
            text = getString(R.string.restore_mode_replace)
            id = android.view.View.generateViewId()
        }
        radioGroup.addView(mergeOption)
        radioGroup.addView(replaceOption)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.restore_mode_title)
            .setView(radioGroup)
            .setPositiveButton(R.string.restore_mode_continue) { _, _ ->
                val replaceMode = radioGroup.checkedRadioButtonId == replaceOption.id
                importBackupFromUri(uri, replaceMode)
            }
            .setNegativeButton(io.github.tabssh.R.string.cancel, null)
            .show()
    }

    /**
     * Attempt to restore a backup from [uri] without a password first.
     * Falls back to the password dialog when the backup appears to be encrypted.
     */
    private fun importBackupFromUri(uri: android.net.Uri, replaceMode: Boolean) {
        lifecycleScope.launch {
            try {
                val bm = backupManager ?: run {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_backup_initialising), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                    return@launch
                }
                val result = bm.restoreBackup(uri, password = null, overwriteExisting = false, replaceMode = replaceMode)

                if (result.success) {
                    showImportSuccessDialog(result)
                    Logger.i("ImportExportActivity", "Imported backup successfully")
                } else if (result.needsPassword) {
                    showImportPasswordDialog(uri, replaceMode)
                } else {
                    throw Exception(result.message)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing || isDestroyed) return@launch
                val mapped = ThrowableMapper.map(
                    this@ImportExportActivity,
                    "ImportExportActivity",
                    e,
                    "Failed to import backup"
                )
                io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
                    this@ImportExportActivity,
                    getString(R.string.identity_import_failed_title),
                    getString(R.string.import_export_import_failed_message, mapped.message),
                    copyText = mapped.technicalDetail
                )
            }
        }
    }

    /**
     * Show a password input dialog when the selected backup is encrypted.
     */
    private fun showImportPasswordDialog(uri: android.net.Uri, replaceMode: Boolean) {
        val passwordInput = com.google.android.material.textfield.TextInputEditText(this).apply {
            hint = getString(R.string.import_export_backup_password_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
            addView(io.github.tabssh.ui.dialogs.DialogFields.clearableLayout(passwordInput))
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_export_encrypted_backup_title)
            .setMessage(R.string.import_export_encrypted_backup_message)
            .setView(layout)
            .setPositiveButton(R.string.menu_import) { _, _ ->
                val password = passwordInput.text.toString()
                if (password.isNotBlank()) {
                    importBackupWithPassword(uri, password, replaceMode)
                } else {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), R.string.virt_viewer_password_title, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showSecurely()
    }

    /**
     * Retry the backup restore with the supplied [password].
     */
    private fun importBackupWithPassword(uri: android.net.Uri, password: String, replaceMode: Boolean) {
        lifecycleScope.launch {
            try {
                val bm = backupManager ?: run {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_backup_initialising), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                    return@launch
                }
                val result = bm.restoreBackup(uri, password, overwriteExisting = false, replaceMode = replaceMode)

                if (result.success) {
                    showImportSuccessDialog(result)
                    Logger.i("ImportExportActivity", "Imported encrypted backup successfully")
                } else {
                    throw Exception(result.message)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing || isDestroyed) return@launch
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "Failed to import backup with password")
                io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
                    this@ImportExportActivity,
                    getString(R.string.identity_import_failed_title),
                    getString(R.string.import_export_import_failed_message, mapped.message),
                    copyText = mapped.technicalDetail
                )
            }
        }
    }

    /** The name shown for one of the importer's table keys. */
    private fun restoreTypeLabel(type: String): String = when (type) {
        "preferences" -> R.string.restore_type_preferences
        "dashboard_config" -> R.string.restore_type_dashboard_config
        "prefs_tabssh" -> R.string.restore_type_prefs_tabssh
        "prefs_cluster_commands" -> R.string.restore_type_prefs_cluster_commands
        "prefs_snippet_var_recall" -> R.string.restore_type_prefs_snippet_var_recall
        "secrets" -> R.string.restore_type_secrets
        "connections" -> R.string.restore_type_connections
        "keys" -> R.string.restore_type_keys
        "themes" -> R.string.restore_type_themes
        "certificates" -> R.string.restore_type_certificates
        "host_keys" -> R.string.restore_type_host_keys
        "identities" -> R.string.restore_type_identities
        "connection_groups" -> R.string.restore_type_connection_groups
        "snippets" -> R.string.restore_type_snippets
        "hypervisors" -> R.string.restore_type_hypervisors
        "hypervisor_accounts" -> R.string.restore_type_hypervisor_accounts
        "workspaces" -> R.string.restore_type_workspaces
        "cloud_accounts" -> R.string.restore_type_cloud_accounts
        "macros" -> R.string.restore_type_macros
        "monitor_slots" -> R.string.restore_type_monitor_slots
        "vnc_hosts" -> R.string.restore_type_vnc_hosts
        "vnc_identities" -> R.string.restore_type_vnc_identities
        "telnet_hosts" -> R.string.restore_type_telnet_hosts
        "port_forwards" -> R.string.restore_type_port_forwards
        "network_routes" -> R.string.restore_type_network_routes
        "pane_groups" -> R.string.restore_type_pane_groups
        "domains" -> R.string.restore_type_domains
        "vps_hosts" -> R.string.restore_type_vps_hosts
        "container_hosts" -> R.string.restore_type_container_hosts
        "registry_credentials" -> R.string.restore_type_registry_credentials
        "compose_stacks" -> R.string.restore_type_compose_stacks
        "single_container_configs" -> R.string.restore_type_single_container_configs
        "container_auto_update_policies" -> R.string.restore_type_container_auto_update_policies
        "tab_sessions" -> R.string.restore_type_tab_sessions
        "audit_log" -> R.string.restore_type_audit_log
        else -> null
    }?.let { getString(it) } ?: type

    /**
     * Show a summary dialog listing what was restored from a successful import.
     */
    private fun showImportSuccessDialog(result: BackupManager.RestoreResult) {
        val message = buildString {
            append(getString(R.string.import_export_import_success_header))
            result.restoredItems.forEach { (type, count) ->
                if (count > 0) {
                    append(getString(R.string.import_export_item_count_line, count, restoreTypeLabel(type)))
                }
            }
            // A restore with failed items must never look like a clean success.
            if (result.errors.isNotEmpty()) {
                append(getString(R.string.import_export_import_partial_header, result.errors.size))
                result.errors.forEach { error ->
                    append(getString(R.string.import_export_import_error_line, error))
                }
            }
        }

        MaterialAlertDialogBuilder(this@ImportExportActivity)
            .setTitle(R.string.import_export_backup_imported_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    /**
     * Export all current connections to an OpenSSH config text file at [uri].
     * Passwords are never written — they live in the Android Keystore.
     */
    private fun exportSshConfigToUri(uri: android.net.Uri) {
        lifecycleScope.launch {
            try {
                val connections = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getAllConnectionsList()
                }
                val groups = withContext(Dispatchers.IO) {
                    try {
                        app.database.connectionGroupDao().getAllGroups().first()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                val defaults = ConnectionSettingsResolver.defaults(app.preferencesManager)
                val effectiveConnections = connections.map { ConnectionSettingsResolver.resolve(it, defaults) }
                val text = io.github.tabssh.ssh.config.SSHConfigExporter.export(effectiveConnections, groups)
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw java.io.IOException(getString(R.string.import_export_could_not_open_output))
                }
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_exported_connections, connections.size), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "SSH config export failed")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.identity_export_failed_fmt, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Build the OpenSSH config export and show it as a themed, copyable text
     * block instead of a file. Passwords are never written — they live in
     * the Android Keystore.
     */
    private fun showSshConfigExportText() {
        lifecycleScope.launch {
            try {
                val connections = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getAllConnectionsList()
                }
                val groups = withContext(Dispatchers.IO) {
                    try {
                        app.database.connectionGroupDao().getAllGroups().first()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                val defaults = ConnectionSettingsResolver.defaults(app.preferencesManager)
                val effectiveConnections = connections.map { ConnectionSettingsResolver.resolve(it, defaults) }
                val text = io.github.tabssh.ssh.config.SSHConfigExporter.export(effectiveConnections, groups)
                io.github.tabssh.ui.dialogs.TextExportDialog.show(
                    this@ImportExportActivity,
                    getString(R.string.import_export_export_ssh_config_title),
                    text
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "SSH config export (text) failed")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.identity_export_failed_fmt, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Parse a bulk import file (CSV / JSON / PuTTY .reg / Terraform) and show
     * a preview/confirm dialog before inserting into the database.
     */
    private fun bulkImportFromUri(uri: android.net.Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use {
                        io.github.tabssh.utils.BoundedTextReader.readUtf8(
                            it,
                            io.github.tabssh.utils.BoundedTextReader.MAX_TEXT_IMPORT_BYTES
                        )
                    }
                } catch (e: Exception) {
                    Logger.e("ImportExportActivity", "Bulk import read failed", e)
                    null
                }
            }
            if (text == null) {
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_bulk_import_failed, getString(R.string.fileopen_open_failed)), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                return@launch
            }
            bulkImportText(text)
        }
    }

    /** Parse bulk-import [text] (CSV / JSON / PuTTY .reg / Terraform), from a file or pasted directly. */
    private fun bulkImportText(text: String) {
        lifecycleScope.launch {
            try {
                val result = io.github.tabssh.ssh.config.BulkImportParser.parse(this@ImportExportActivity, text)

                if (result.hosts.isEmpty()) {
                    val msg = buildString {
                        append(getString(R.string.import_export_no_connections_detected, result.format.name))
                        if (result.warnings.isNotEmpty()) {
                            append("\n\n")
                            append(result.warnings.joinToString("\n"))
                        }
                    }
                    MaterialAlertDialogBuilder(this@ImportExportActivity)
                        .setTitle(R.string.import_export_bulk_import_title)
                        .setMessage(msg)
                        .setPositiveButton(io.github.tabssh.R.string.ok, null)
                        .show()
                    return@launch
                }
                showBulkImportPreviewDialog(result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "Bulk import failed")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_bulk_import_failed, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun showBulkImportPreviewDialog(result: io.github.tabssh.ssh.config.BulkImportParser.ParseResult) {
        val sample = result.hosts.take(20).joinToString("\n") { p ->
            val auth = p.authType?.let { getString(R.string.import_export_bulk_auth_suffix, it) }.orEmpty()
            val grp = p.groupName?.let { getString(R.string.import_export_bulk_group_suffix, it) }.orEmpty()
            getString(
                R.string.import_export_bulk_preview_line,
                p.name,
                p.username ?: "?",
                p.host,
                p.port,
                auth,
                grp
            )
        }
        val more = if (result.hosts.size > 20) {
            getString(R.string.import_export_bulk_more_hosts, result.hosts.size - 20)
        } else {
            ""
        }
        val warn = if (result.warnings.isNotEmpty()) {
            getString(R.string.import_export_bulk_warnings_header) +
                result.warnings.take(8).joinToString("\n") { getString(R.string.import_export_bulk_warning_line, it) }
        } else {
            ""
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.import_export_bulk_import_format_title, result.format.name))
            .setMessage(getString(R.string.import_export_bulk_found_connections, result.hosts.size, sample, more, warn))
            .setPositiveButton(R.string.menu_import) { _, _ ->
                val profiles = result.hosts.map { it.toConnectionProfile() }
                importSSHConfigProfiles(profiles)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Read an OpenSSH config file from [uri] and show a summary/confirm dialog.
     */
    private fun importSSHConfigFromUri(uri: android.net.Uri) {
        lifecycleScope.launch {
            val configContent = withContext(Dispatchers.IO) {
                // Chain `?.bufferedReader()?.use {}` so the underlying SAF
                // ParcelFileDescriptor closes even if the reader exhausts
                // the stream — assigning to a `val` first leaked the fd.
                try {
                    contentResolver.openInputStream(uri)?.use {
                        io.github.tabssh.utils.BoundedTextReader.readUtf8(
                            it,
                            io.github.tabssh.utils.BoundedTextReader.MAX_TEXT_IMPORT_BYTES
                        )
                    }
                } catch (e: Exception) {
                    Logger.e("ImportExportActivity", "SSH config read failed", e)
                    null
                }
            }
            if (configContent == null) {
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_ssh_config_import_failed, getString(R.string.fileopen_open_failed)), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                return@launch
            }
            importSSHConfigText(configContent)
        }
    }

    /** Parse OpenSSH config [configContent] (from a file or pasted directly) and show a summary/confirm dialog. */
    private fun importSSHConfigText(configContent: String) {
        lifecycleScope.launch {
            try {
                val profiles = withContext(Dispatchers.IO) {
                    val raw = io.github.tabssh.ssh.config.SSHConfigParser().parseConfig(configContent)

                    // Attempt to resolve each profile's IdentityFile path to a
                    // stored key by matching the path's basename against the
                    // key's alias (e.g. `~/.ssh/id_ed25519` → alias `id_ed25519`).
                    // Falls back to matching by display name. If a match is found
                    // the keyId is populated and auth works immediately after import.
                    raw.map { profile ->
                        if (profile.keyId != null) return@map profile
                        if (profile.authType != AuthType.PUBLIC_KEY.name) return@map profile
                        val identityPath = profile.advancedSettings?.let { raw ->
                            try {
                                org.json.JSONObject(raw).optString("identityFileStr")
                                    .takeIf { it.isNotBlank() }
                            } catch (_: Exception) {
                                null
                            }
                        } ?: return@map profile

                        // Strip directory and ~ expansion; match on bare filename.
                        val basename = identityPath
                            .substringAfterLast('/')
                            .substringAfterLast('\\')
                            .removeSuffix(".pub")

                        val resolvedKey = app.database.keyDao().getKeyByAlias(basename)
                            ?: app.database.keyDao().getKeyByName(basename)

                        if (resolvedKey != null) {
                            Logger.i(
                                "ImportExportActivity",
                                "Resolved IdentityFile '$basename' → key ${resolvedKey.keyId}"
                            )
                            profile.copy(keyId = resolvedKey.keyId)
                        } else {
                            profile
                        }
                    }
                }

                showSSHConfigImportDialog(profiles)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "Failed to import SSH config")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_ssh_config_import_failed, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Show a confirmation dialog listing detected hosts and groups before inserting.
     * Also warns when any host uses an IdentityFile that can't be resolved to a stored
     * key — the user must import the key manually after import.
     */
    private fun showSSHConfigImportDialog(profiles: List<io.github.tabssh.storage.database.entities.ConnectionProfile>) {
        val groups = profiles.mapNotNull { it.groupId }.filter { it.isNotBlank() }.toSet()

        // Detect profiles where IdentityFile was parsed but no key is stored yet.
        // These will have authType=PUBLIC_KEY and keyId=null; at connect time key
        // auth is silently skipped and falls back to keyboard-interactive, which
        // fails on key-only servers with a confusing error message.
        val unresolvedKeyProfiles = profiles.filter { p ->
            p.keyId == null &&
                p.authType == AuthType.PUBLIC_KEY.name &&
                p.advancedSettings?.let { raw ->
                    try {
                        org.json.JSONObject(raw).optString("identityFileStr").isNotBlank()
                    } catch (_: Exception) {
                        false
                    }
                } == true
        }
        val unresolvedKeyPaths: Set<String> = unresolvedKeyProfiles.mapNotNull { p ->
            p.advancedSettings?.let { raw ->
                try {
                    org.json.JSONObject(raw).optString("identityFileStr").takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
            }
        }.toSet()

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_export_import_ssh_config_title)
            .setMessage(
                buildString {
                    append(getString(R.string.import_export_found_hosts, profiles.size))
                    if (groups.isNotEmpty()) {
                        append(getString(R.string.import_export_in_groups, groups.size))
                    }
                    append("\n\n")

                    if (groups.isNotEmpty()) {
                        append(getString(R.string.import_export_groups_to_create))
                        groups.sorted().forEach { group ->
                            val count = profiles.count { it.groupId == group }
                            append(getString(R.string.import_export_group_count_line, group, count))
                        }
                        append("\n")
                    }

                    if (profiles.isNotEmpty()) {
                        append(getString(R.string.import_export_hosts_header))
                        val grouped = profiles.groupBy { it.groupId ?: getString(R.string.import_export_ungrouped) }
                        var shown = 0
                        grouped.forEach { (group, groupProfiles) ->
                            if (shown < 15) {
                                append(getString(R.string.import_export_group_header_line, group))
                                groupProfiles.take(5).forEach { profile ->
                                    append(getString(R.string.import_export_host_line, profile.name))
                                    shown++
                                }
                                if (groupProfiles.size > 5) {
                                    append(getString(R.string.import_export_more_in_group, groupProfiles.size - 5))
                                }
                            }
                        }
                        if (profiles.size > 15) {
                            append(getString(R.string.import_export_more_hosts))
                        }
                    }

                    // Identity file warning — must be last so it stands out
                    if (unresolvedKeyProfiles.isNotEmpty()) {
                        append(getString(R.string.import_export_unresolved_keys_warning, unresolvedKeyProfiles.size))
                        unresolvedKeyPaths.forEach { path -> append(getString(R.string.import_export_unresolved_key_path, path)) }
                        append(getString(R.string.import_export_unresolved_keys_hint))
                    }
                }
            )
            .setPositiveButton(R.string.menu_import) { _, _ ->
                importSSHConfigProfiles(profiles, unresolvedKeyProfiles.isNotEmpty())
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()
    }

    /**
     * Insert parsed connection profiles into the database, creating groups as needed.
     *
     * Matches existing connections by (host, username) — the host address is the
     * stable identity of "this machine," same reasoning as the VPS/Domain tracker's
     * IPv4-keyed import — rather than port, which changes far more often (e.g. a
     * box moved off a custom port back to 22) and previously caused a re-import to
     * create a stale duplicate instead of updating the existing row in place. Since
     * hypervisor/container/monitoring features reference a connection by its
     * database id, updating in place (not delete+reinsert) is what keeps those
     * links intact across re-imports.
     *
     * [hasUnresolvedKeys] — true when at least one profile's IdentityFile couldn't
     * be resolved to a stored key. A persistent Snackbar prompts the user to navigate
     * to the Identities tab after the import completes.
     */
    private fun importSSHConfigProfiles(
        profiles: List<io.github.tabssh.storage.database.entities.ConnectionProfile>,
        hasUnresolvedKeys: Boolean = false
    ) {
        lifecycleScope.launch {
            try {
                val groupDao = app.database.connectionGroupDao()

                val groupNames = profiles.mapNotNull { it.groupId }.filter { it.isNotBlank() }.toSet()
                Logger.d("ImportExportActivity", "Found ${groupNames.size} unique groups: $groupNames")

                val groupNameToId = mutableMapOf<String, String>()
                var groupsCreated = 0

                for (groupName in groupNames) {
                    val existingGroup = groupDao.getGroupByName(groupName)
                    if (existingGroup != null) {
                        groupNameToId[groupName] = existingGroup.id
                        Logger.d("ImportExportActivity", "Group '$groupName' already exists with ID: ${existingGroup.id}")
                    } else {
                        val newGroup = io.github.tabssh.storage.database.entities.ConnectionGroup(
                            name = groupName,
                            icon = "folder",
                            sortOrder = groupsCreated
                        )
                        groupDao.insertGroup(newGroup)
                        groupNameToId[groupName] = newGroup.id
                        groupsCreated++
                        Logger.d("ImportExportActivity", "Created new group '$groupName' with ID: ${newGroup.id}")
                    }
                }

                val existing = app.database.connectionDao().getAllConnectionsList()

                // (host, username) is the merge key — host address is unlikely to
                // change and username distinguishes multiple accounts on the same
                // box; port is deliberately excluded (see doc comment above).
                fun matchKey(host: String, username: String) = host.lowercase() to username
                val existingByKey = existing.associateBy { matchKey(it.host, it.username) }.toMutableMap()
                var connectionsImported = 0
                var connectionsUpdated = 0
                profiles.forEach { profile ->
                    val updatedProfile = if (profile.groupId != null && groupNameToId.containsKey(profile.groupId)) {
                        profile.copy(groupId = groupNameToId[profile.groupId])
                    } else {
                        profile
                    }
                    val key = matchKey(updatedProfile.host, updatedProfile.username)
                    val match = existingByKey[key]
                    if (match != null) {
                        // Overwrite the ssh_config-derived fields, but keep every
                        // app-managed/runtime field the config file knows nothing
                        // about — same "preserve what the source can't express"
                        // rule as the VPS/Domain tracker's import merge.
                        val merged = updatedProfile.copy(
                            id = match.id,
                            createdAt = match.createdAt,
                            sortOrder = match.sortOrder,
                            colorTag = match.colorTag,
                            lastConnected = match.lastConnected,
                            connectionCount = match.connectionCount,
                            notifSoundMode = match.notifSoundMode,
                            notifVibrateMode = match.notifVibrateMode,
                            lastSyncedAt = match.lastSyncedAt,
                            syncVersion = match.syncVersion,
                            syncDeviceId = match.syncDeviceId,
                            ociInstanceId = match.ociInstanceId,
                            routeId = match.routeId,
                            vpsLink = match.vpsLink,
                            modifiedAt = System.currentTimeMillis()
                        )
                        app.database.connectionDao().updateConnection(merged)
                        existingByKey[key] = merged
                        connectionsUpdated++
                    } else {
                        app.database.connectionDao().insertConnection(updatedProfile)
                        // Catch in-batch duplicates too
                        existingByKey[key] = updatedProfile
                        connectionsImported++
                    }
                }

                val message = buildString {
                    append(getString(R.string.import_export_imported_connections, connectionsImported))
                    if (connectionsUpdated > 0) {
                        append(getString(R.string.import_export_updated_connections, connectionsUpdated))
                    }
                    if (groupsCreated > 0) {
                        append(getString(R.string.import_export_created_groups, groupsCreated))
                    }
                }
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()

                // When IdentityFile entries were present but unresolvable, prompt
                // the user to go import their key now. Snackbar is indefinite so
                // they can act on it rather than race a timer.
                if (hasUnresolvedKeys) {
                    val rootView = window.decorView.findViewById<android.view.View>(android.R.id.content)
                    Snackbar.make(
                        rootView,
                        getString(R.string.import_export_need_key_snackbar),
                        Snackbar.LENGTH_INDEFINITE
                    ).setAction(R.string.import_export_identities_action) {
                        // Navigate to MainActivity and open the Auth tab's Keys sub-tab.
                        val intent = Intent(this@ImportExportActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            putExtra("start_tab", io.github.tabssh.ui.adapters.MainTab.AUTH)
                            putExtra("start_sub_tab", io.github.tabssh.ui.adapters.AuthTab.KEYS)
                        }
                        startActivity(intent)
                    }.show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "Failed to save imported connections")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_save_connections_failed, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Show the export options dialog (encrypted vs. unencrypted) before writing to [uri].
     */
    private fun exportBackupToUri(uri: android.net.Uri) {
        showExportOptionsDialog(uri)
    }

    /**
     * Let the user choose between an unencrypted and password-protected export.
     */
    private fun showExportOptionsDialog(uri: android.net.Uri) {
        val options = arrayOf(
            getString(R.string.import_export_option_unencrypted),
            getString(R.string.import_export_option_encrypted)
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_export_options_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showUnencryptedExportWarning(uri)
                    1 -> showExportPasswordDialog(uri)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Confirm an unencrypted export. Secrets are only ever written encrypted
     * under a backup password, so an unencrypted archive contains no
     * credentials at all — the dialog states exactly that before exporting.
     */
    private fun showUnencryptedExportWarning(uri: android.net.Uri) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_export_unencrypted_warning_title)
            .setMessage(R.string.import_export_unencrypted_warning_message)
            .setPositiveButton(R.string.menu_export) { _, _ ->
                performExport(uri, password = null)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Collect a password (with confirmation) before kicking off an encrypted export.
     */
    private fun showExportPasswordDialog(uri: android.net.Uri) {
        val passwordInput = com.google.android.material.textfield.TextInputEditText(this).apply {
            hint = getString(R.string.import_export_password_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val confirmInput = com.google.android.material.textfield.TextInputEditText(this).apply {
            hint = getString(R.string.import_export_confirm_password_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val confirmLayout = io.github.tabssh.ui.dialogs.DialogFields.clearableLayout(confirmInput).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
        }

        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
            addView(io.github.tabssh.ui.dialogs.DialogFields.clearableLayout(passwordInput))
            addView(confirmLayout)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_export_encrypt_backup_title)
            .setMessage(R.string.import_export_encrypt_backup_message)
            .setView(layout)
            .setPositiveButton(R.string.menu_export) { _, _ ->
                val password = passwordInput.text.toString()
                val confirm = confirmInput.text.toString()

                when {
                    password.isBlank() -> {
                        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), R.string.virt_viewer_password_title, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }

                    password != confirm -> {
                        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), R.string.sync_password_mismatch, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }

                    password.length < 4 -> {
                        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), R.string.import_export_password_too_short, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }

                    else -> {
                        performExport(uri, password)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showSecurely()
    }

    /**
     * Write the backup to [uri]. A non-null [password] includes credentials as
     * an encrypted secrets entry; a null password exports without credentials.
     */
    private fun performExport(uri: android.net.Uri, password: String?) {
        lifecycleScope.launch {
            try {
                val bm = backupManager ?: run {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_backup_initialising), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                    return@launch
                }
                val result = bm.createBackup(outputUri = uri, password = password)

                if (result.success) {
                    val encryptedLabel = if (password != null) {
                        getString(R.string.import_export_label_encrypted)
                    } else {
                        getString(R.string.import_export_label_unencrypted)
                    }
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_backup_exported_toast, encryptedLabel), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()

                    val message = buildString {
                        append(getString(R.string.import_export_export_verified))
                        if (password != null) {
                            append(getString(R.string.import_export_encrypted_with_password))
                        } else {
                            append(getString(R.string.import_export_unencrypted_no_protection))
                        }
                        result.metadata?.itemCounts?.let { items ->
                            if (items.isNotEmpty()) {
                                append(getString(R.string.import_export_exported_header))
                                items.forEach { (type, count) ->
                                    if (count > 0) {
                                        append(getString(R.string.import_export_item_count_line, count, restoreTypeLabel(type)))
                                    }
                                }
                            }
                        }
                    }

                    MaterialAlertDialogBuilder(this@ImportExportActivity)
                        .setTitle(R.string.import_export_export_complete_title)
                        .setMessage(message)
                        .setPositiveButton(R.string.ok, null)
                        .show()

                    Logger.i("ImportExportActivity", "Exported backup successfully")
                } else {
                    val errorMessage = result.message
                    com.google.android.material.snackbar.Snackbar.make(
                        findViewById(android.R.id.content),
                        errorMessage,
                        com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                    ).show()
                    io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
                        this@ImportExportActivity,
                        getString(R.string.import_export_export_failed_title),
                        getString(R.string.import_export_export_failed_message, errorMessage)
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing || isDestroyed) return@launch
                val mapped = ThrowableMapper.map(this@ImportExportActivity, "ImportExportActivity", e, "Failed to export backup")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.import_export_backup_export_failed, mapped.message), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
                    this@ImportExportActivity,
                    getString(R.string.import_export_export_failed_title),
                    getString(R.string.import_export_export_failed_message, mapped.message),
                    copyText = mapped.technicalDetail
                )
            }
        }
    }
}
