package io.github.tabssh.ui.dialogs

import android.view.LayoutInflater
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.containers.transport.failureSummary
import io.github.tabssh.crypto.storage.RegistryCredentialStore
import io.github.tabssh.storage.database.entities.RegistryCredential
import io.github.tabssh.ui.utils.secureWindow
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Registry credential editor/menu: add, edit, and delete credentials for
 * private registries. The embedded list itself lives in
 * `AuthRegistriesFragment` (Auth > Registries sub-tab); this object supplies
 * the shared editor dialog, item menu, and delete confirmation it calls into.
 * The editor explains what the credentials are for: the auto-update
 * checker's on-device HEAD /v2 manifest digest checks. The secret never
 * touches Room — it goes straight to RegistryCredentialStore
 * (Keystore-encrypted) keyed by the credential row id.
 */
object RegistryCredentialDialog {

    // Wire values for RegistryCredential.authType, in dropdown order.
    private val AUTH_TYPES = listOf("basic", "token", "anonymous")

    // Display-label resource per wire value, same order as AUTH_TYPES.
    private val AUTH_TYPE_LABELS = listOf(
        R.string.container_registry_auth_basic,
        R.string.container_registry_auth_token,
        R.string.container_registry_auth_anonymous
    )

    /**
     * True when [host] is a bare registry host, optionally with a `:port`
     * suffix: ASCII label characters only, no scheme, no path, no credentials,
     * no whitespace, and a port in range when present.
     */
    internal fun isPlausibleRegistryHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 255) return false
        val colonCount = host.count { it == ':' }
        if (colonCount > 1) return false
        val name = host.substringBefore(':')
        if (colonCount == 1) {
            val port = host.substringAfter(':').toIntOrNull() ?: return false
            if (port !in 1..65535) return false
        }
        if (name.isEmpty() || name.startsWith('.') || name.endsWith('.')) return false
        return name.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-'
        }
    }

    /** Second list-row line: username when present, else the auth-type label. */
    internal fun listItemDetail(
        activity: AppCompatActivity,
        credential: RegistryCredential
    ): String {
        if (credential.username.isNotEmpty()) return credential.username
        val index = AUTH_TYPES.indexOf(credential.authType)
        return activity.getString(
            if (index >= 0) AUTH_TYPE_LABELS[index] else AUTH_TYPE_LABELS[0]
        )
    }

    /** Tap-target menu (edit/delete) for a credential row in the Registries sub-tab. */
    internal fun showItemMenu(
        activity: AppCompatActivity,
        app: TabSSHApplication,
        credential: RegistryCredential
    ) {
        val options = arrayOf(
            activity.getString(R.string.edit),
            activity.getString(R.string.container_registry_verify),
            activity.getString(R.string.delete)
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(credential.registryHost)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showEditor(activity, app, credential)
                    1 -> verify(activity, credential.registryHost, credential.authType, credential.username, null, credential.id)
                    2 -> confirmDelete(activity, app, credential)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Add/edit editor dialog for a registry credential, from the Registries sub-tab. */
    internal fun showEditor(
        activity: AppCompatActivity,
        app: TabSSHApplication,
        existing: RegistryCredential?
    ) {
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_registry_credential, null)
        val tilHost = view.findViewById<TextInputLayout>(R.id.til_host)
        val editHost = view.findViewById<TextInputEditText>(R.id.edit_host)
        val tilUsername = view.findViewById<TextInputLayout>(R.id.til_username)
        val editUsername = view.findViewById<TextInputEditText>(R.id.edit_username)
        val tilSecret = view.findViewById<TextInputLayout>(R.id.til_secret)
        val editSecret = view.findViewById<TextInputEditText>(R.id.edit_secret)
        val dropdownAuthType =
            view.findViewById<MaterialAutoCompleteTextView>(R.id.dropdown_auth_type)

        val labels = AUTH_TYPE_LABELS.map { activity.getString(it) }
        dropdownAuthType.setSimpleItems(labels.toTypedArray())

        // Anonymous needs neither field; bearer tokens need no username.
        fun applyAuthTypeState(wireType: String) {
            val anonymous = wireType == "anonymous"
            tilUsername.isEnabled = wireType == "basic"
            tilSecret.isEnabled = !anonymous
        }

        var selectedIndex = existing?.let { AUTH_TYPES.indexOf(it.authType) }
            ?.takeIf { it >= 0 } ?: 0
        dropdownAuthType.setText(labels[selectedIndex], false)
        applyAuthTypeState(AUTH_TYPES[selectedIndex])
        dropdownAuthType.setOnItemClickListener { _, _, position, _ ->
            selectedIndex = position
            applyAuthTypeState(AUTH_TYPES[position])
        }

        if (existing != null) {
            editHost.setText(existing.registryHost)
            editUsername.setText(existing.username)
            tilSecret.helperText =
                activity.getString(R.string.container_registry_secret_keep_helper)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(
                if (existing == null) {
                    R.string.container_registry_add
                } else {
                    R.string.container_registry_edit_title
                }
            )
            .setView(view)
            .setPositiveButton(R.string.save, null)
            .setNeutralButton(R.string.container_registry_verify, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        // Registry secret (token/password) field — blocks screenshots unless the user opted out of
        // "Block screenshots on secret screens".
        dialog.secureWindow()

        // Verify with what is typed; a blank secret on an existing entry uses the stored one.
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener {
                val host = editHost.text?.toString()?.trim().orEmpty()
                if (host.isEmpty() || !isPlausibleRegistryHost(host)) {
                    tilHost.error = activity.getString(R.string.container_registry_error_host_format)
                    return@setOnClickListener
                }
                tilHost.error = null
                verify(
                    activity,
                    host,
                    AUTH_TYPES[selectedIndex],
                    editUsername.text?.toString()?.trim().orEmpty(),
                    editSecret.text?.toString()?.takeIf { it.isNotEmpty() },
                    existing?.id
                )
            }

        // Validate on the button so a bad host keeps the dialog (and input) open.
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener {
                val host = editHost.text?.toString()?.trim().orEmpty()
                if (host.isEmpty()) {
                    tilHost.error = activity.getString(R.string.container_registry_error_host)
                    return@setOnClickListener
                }
                // The host is later concatenated into an https:// URL for the
                // registry manifest probe — reject anything that is not a bare
                // host[:port] before it can smuggle in a scheme, path or query.
                if (!isPlausibleRegistryHost(host)) {
                    tilHost.error =
                        activity.getString(R.string.container_registry_error_host_format)
                    return@setOnClickListener
                }
                tilHost.error = null
                save(
                    activity,
                    app,
                    dialog,
                    existing,
                    host,
                    editUsername.text?.toString()?.trim().orEmpty(),
                    editSecret.text?.toString().orEmpty(),
                    AUTH_TYPES[selectedIndex]
                )
            }
    }

    /** Check the credential against the registry and report the outcome in the activity. */
    private fun verify(
        activity: AppCompatActivity,
        host: String,
        authType: String,
        username: String,
        typedSecret: String?,
        storedId: Long?
    ) {
        val appContext = activity.applicationContext
        val progress = com.google.android.material.snackbar.Snackbar.make(
            activity.findViewById(android.R.id.content),
            R.string.container_registry_verifying,
            com.google.android.material.snackbar.Snackbar.LENGTH_LONG
        ).also { it.show() }
        activity.lifecycleScope.launch {
            val secret = typedSecret ?: storedId?.let {
                withContext(Dispatchers.IO) { RegistryCredentialStore.retrieve(appContext, it) }
            }
            val result = io.github.tabssh.containers.registry.RegistryClient(
                (activity.application as TabSSHApplication).uiTextResolver
            ).verify(host, authType, username, secret)
            progress.dismiss()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val message = when (result) {
                is io.github.tabssh.containers.transport.ContainerResult.Success ->
                    activity.getString(R.string.container_registry_verify_ok_fmt, host, result.value)

                is io.github.tabssh.containers.transport.ContainerResult.PermissionDenied ->
                    activity.getString(R.string.container_registry_verify_rejected_fmt, host, result.message)

                else -> activity.getString(R.string.container_registry_verify_failed_fmt, host, result.failureSummary())
            }
            if (result is io.github.tabssh.containers.transport.ContainerResult.Success) {
                com.google.android.material.snackbar.Snackbar.make(
                    activity.findViewById(android.R.id.content),
                    message,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            } else {
                Logger.w("RegistryCredentialDialog", "Registry verification failed for $host")
                com.google.android.material.snackbar.Snackbar.make(
                    activity.findViewById(android.R.id.content),
                    activity.getString(R.string.container_registry_verify_failed_fmt, host, activity.getString(R.string.error_mapper_generic)),
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun save(
        activity: AppCompatActivity,
        app: TabSSHApplication,
        dialog: androidx.appcompat.app.AlertDialog,
        existing: RegistryCredential?,
        host: String,
        username: String,
        secret: String,
        authType: String
    ) {
        // Captured before any suspension — the Keystore write must not hold a
        // reference to an activity that may already be destroyed.
        val appContext = activity.applicationContext
        activity.lifecycleScope.launch {
            try {
                val dao = app.database.registryCredentialDao()
                val id = if (existing == null) {
                    dao.insert(
                        RegistryCredential(
                            registryHost = host,
                            username = username,
                            authType = authType,
                            modifiedAt = System.currentTimeMillis()
                        )
                    )
                } else {
                    dao.update(
                        existing.copy(
                            registryHost = host,
                            username = username,
                            authType = authType,
                            modifiedAt = System.currentTimeMillis()
                        )
                    )
                    existing.id
                }
                // Secret goes to the Keystore-backed store only; blank keeps the
                // old one. Anonymous auth stores nothing and drops any prior
                // secret so switching the type actually revokes it.
                if (authType == "anonymous") {
                    withContext(Dispatchers.IO) {
                        RegistryCredentialStore.clear(appContext, id)
                    }
                } else if (secret.isNotEmpty()) {
                    val stored = withContext(Dispatchers.IO) {
                        RegistryCredentialStore.store(appContext, id, secret)
                    }
                    if (!stored) {
                        // Roll the row back so no credential exists whose
                        // secret never reached the Keystore, then keep the
                        // dialog open so the user can retry.
                        if (existing == null) {
                            dao.deleteById(id)
                        } else {
                            dao.update(existing)
                        }
                        if (activity.isFinishing || activity.isDestroyed) return@launch
                        Logger.e("RegistryCredentialDialog", "Registry secret could not be stored")
                        com.google.android.material.snackbar.Snackbar.make(
                            activity.findViewById(android.R.id.content),
                            R.string.container_registry_save_failed,
                            com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                dialog.dismiss()
                com.google.android.material.snackbar.Snackbar.make(
                    activity.findViewById(android.R.id.content),
                    R.string.container_registry_saved,
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("RegistryCredentialDialog", "Registry credential save failed", e)
                if (activity.isFinishing || activity.isDestroyed) return@launch
                // Never surface the exception text — a Keystore/cipher failure
                // message can echo the value it was handed.
                com.google.android.material.snackbar.Snackbar.make(
                    activity.findViewById(android.R.id.content),
                    R.string.container_registry_save_failed,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmDelete(
        activity: AppCompatActivity,
        app: TabSSHApplication,
        credential: RegistryCredential
    ) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(credential.registryHost)
            .setMessage(
                activity.getString(
                    R.string.container_registry_delete_message,
                    credential.registryHost
                )
            )
            .setPositiveButton(R.string.delete) { _, _ ->
                // Captured on the main thread before the IO switch below.
                val appContext = activity.applicationContext
                activity.lifecycleScope.launch {
                    try {
                        // clear() does Keystore work and TombstoneRecorder does
                        // file/DB IO; neither switches dispatcher on its own, so
                        // both must run off the main thread (PART 0 rule 7).
                        withContext(Dispatchers.IO) {
                            RegistryCredentialStore.clear(appContext, credential.id)
                        }
                        app.database.containerAutoUpdatePolicyDao()
                            .clearRegistryCredentialId(credential.id)
                        app.database.registryCredentialDao().delete(credential)
                        withContext(Dispatchers.IO) {
                            io.github.tabssh.sync.tombstone.TombstoneRecorder.record(
                                appContext,
                                io.github.tabssh.sync.tombstone.TombstoneRecorder.REGISTRY_CREDENTIAL,
                                io.github.tabssh.sync.tombstone.TombstoneRecorder.naturalKey(credential)
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e("RegistryCredentialDialog", "Registry credential delete failed", e)
                        if (activity.isFinishing || activity.isDestroyed) return@launch
                        com.google.android.material.snackbar.Snackbar.make(
                            activity.findViewById(android.R.id.content),
                            R.string.container_registry_delete_failed,
                            com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
