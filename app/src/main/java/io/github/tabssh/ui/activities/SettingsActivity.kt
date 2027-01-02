package io.github.tabssh.ui.activities

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.preferences.PreferenceRegistry
import io.github.tabssh.storage.preferences.bindPreferencesToWrapper
import io.github.tabssh.ui.utils.AppUpdatePrompt
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity :
    TabSSHActivity(),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setTitle(R.string.settings_title)

        // System back pops the preference back stack on its own; this listener
        // only restores the root title once the stack is empty again.
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount == 0) {
                supportActionBar?.setTitle(R.string.settings_title)
            }
        }

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, SettingsMainFragment())
                .apply { if (isTwoPane()) replace(R.id.settings_detail_container, GeneralSettingsFragment()) }
                .commit()
        }

        Logger.d("SettingsActivity", "onCreate completed")
    }

    /** True when the layout for the expanded width is in use: the category list and the page are two panes. */
    private fun isTwoPane(): Boolean = findViewById<android.view.View>(R.id.settings_detail_container) != null

    /**
     * gh #3 fix — instantiate and navigate to the preference's
     * `android:fragment="..."` target. Without this callback, AndroidX
     * Preference throws when the user taps any list entry that uses the
     * `fragment` attribute, which is what made every settings tap crash
     * back to the main screen.
     */
    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference
    ): Boolean {
        val fragmentName = pref.fragment ?: return false
        if (isTwoPane()) {
            // From the expanded width the page opens beside the category list, not on top of it
            val page = supportFragmentManager.fragmentFactory.instantiate(classLoader, fragmentName).apply {
                arguments = pref.extras
            }
            supportFragmentManager.beginTransaction().replace(R.id.settings_detail_container, page).commit()
            return true
        }
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader,
            fragmentName
        ).apply {
            arguments = pref.extras
        }
        supportFragmentManager
            .beginTransaction()
            .replace(R.id.settings_container, fragment)
            .addToBackStack(null)
            .commit()
        supportActionBar?.title = pref.title
        return true
    }
}

abstract class SettingsPreferenceFragment : PreferenceFragmentCompat() {
    private var defaultControlsInstalled = false
    private val resetActionsByKey = linkedMapOf<String, Preference>()
    private var observedPreferences: SharedPreferences? = null
    private var overrideStateListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (defaultControlsInstalled) return
        defaultControlsInstalled = true

        val sectionPreferences = registryBackedPreferences()
        if (sectionPreferences.isEmpty()) return

        val wrapper = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
        sectionPreferences.forEach { (key, preference, parent) ->
            installOverrideStatusSummary(preference, { wrapper.isUserOverride(key) }, requireContext())
            val resetAction = Preference(requireContext()).apply {
                this.key = "$RESET_PREFERENCE_PREFIX$key"
                title = getString(R.string.settings_reset_preference_title_fmt, preference.title)
                summary = getString(R.string.settings_reset_preference_summary)
                order = preference.order + 1
                isPersistent = false
                installOverrideResetAction(this, { wrapper.isUserOverride(key) }) {
                    PreferenceRegistry.defaults[key]?.let(preference::callChangeListener)
                    wrapper.resetToDefault(key)
                    activity?.recreate()
                }
            }
            resetActionsByKey[key] = resetAction
            parent.addPreference(resetAction)
        }

        preferenceScreen.addPreference(
            Preference(requireContext()).apply {
                key = RESET_SECTION_KEY
                title = getString(R.string.settings_reset_section_title)
                summary = getString(R.string.settings_reset_section_summary)
                order = Int.MAX_VALUE
                isPersistent = false
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.settings_reset_section_confirm_title)
                        .setMessage(R.string.settings_reset_section_confirm_message)
                        .setPositiveButton(R.string.settings_reset_action) { _, _ ->
                            sectionPreferences.forEach { (key, setting, _) ->
                                PreferenceRegistry.defaults[key]?.let(setting::callChangeListener)
                                wrapper.resetToDefault(key)
                            }
                            activity?.recreate()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    true
                }
            }
        )
    }

    override fun onResume() {
        super.onResume()
        if (resetActionsByKey.isEmpty()) return

        val preferences = io.github.tabssh.storage.preferences.NamedPreferences.settings(requireContext())
        val wrapper = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == null || changedKey !in resetActionsByKey) {
                activity?.runOnUiThread {
                    updateOverrideResetActions(resetActionsByKey, null, wrapper::isUserOverride)
                }
            } else {
                activity?.runOnUiThread {
                    updateOverrideResetActions(resetActionsByKey, changedKey, wrapper::isUserOverride)
                }
            }
        }
        observedPreferences = preferences
        overrideStateListener = listener
        preferences.registerOnSharedPreferenceChangeListener(listener)
        updateOverrideResetActions(resetActionsByKey, null, wrapper::isUserOverride)
    }

    override fun onPause() {
        overrideStateListener?.let { listener ->
            observedPreferences?.unregisterOnSharedPreferenceChangeListener(listener)
        }
        overrideStateListener = null
        observedPreferences = null
        super.onPause()
    }

    private fun registryBackedPreferences(): List<RegistryPreference> {
        val screen = preferenceScreen ?: return emptyList()
        val found = linkedMapOf<String, RegistryPreference>()

        fun visit(preference: Preference, parent: PreferenceGroup) {
            preference.key?.takeIf(PreferenceRegistry::contains)?.let {
                found[it] = RegistryPreference(it, preference, parent)
            }
            if (preference is PreferenceGroup) {
                for (index in 0 until preference.preferenceCount) {
                    visit(preference.getPreference(index), preference)
                }
            }
        }

        visit(screen, screen)
        return found.values.toList()
    }

    private companion object {
        const val RESET_SECTION_KEY = "settings.reset_section"
        const val RESET_PREFERENCE_PREFIX = "settings.reset_preference."
    }

    private data class RegistryPreference(
        val key: String,
        val preference: Preference,
        val parent: PreferenceGroup
    )
}

internal fun installOverrideStatusSummary(
    preference: Preference,
    isCustom: () -> Boolean,
    context: android.content.Context
) {
    val previousProvider = preference.summaryProvider
    preference.summaryProvider = Preference.SummaryProvider<Preference> { current ->
        val baseSummary = previousProvider?.provideSummary(current) ?: current.summary
        val stateResource = if (isCustom()) {
            R.string.settings_preference_state_custom
        } else {
            R.string.settings_preference_state_default
        }
        val stateSummary = context.getString(stateResource)
        if (baseSummary.isNullOrBlank()) stateSummary else "$baseSummary\n$stateSummary"
    }
}

internal fun installOverrideResetAction(
    preference: Preference,
    isCustom: () -> Boolean,
    reset: () -> Unit
) {
    preference.isVisible = isCustom()
    preference.setOnPreferenceClickListener {
        if (isCustom()) reset()
        true
    }
}

internal fun updateOverrideResetActions(
    resetActions: Map<String, Preference>,
    changedKey: String?,
    isCustom: (String) -> Boolean
) {
    val keys = changedKey?.let(::setOf) ?: resetActions.keys
    keys.forEach { key ->
        resetActions[key]?.isVisible = isCustom(key)
    }
}

class SettingsMainFragment : SettingsPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_main, rootKey)

        findPreference<Preference>("sync_settings")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), SyncSettingsActivity::class.java))
            true
        }

        findPreference<Preference>("import_export")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), ImportExportActivity::class.java))
            true
        }

        findPreference<Preference>("about_version")?.apply {
            try {
                val versionName = io.github.tabssh.BuildConfig.VERSION_NAME
                val versionCode = io.github.tabssh.BuildConfig.VERSION_CODE
                val version = getString(R.string.settings_summary_version, versionName, versionCode)
                summary = version + "\n" + getString(R.string.update_check_hint)
            } catch (e: Exception) {
                Logger.e("SettingsMainFragment", "Failed to load version info", e)
                summary = getString(R.string.settings_summary_version_unavailable)
            }
        }

        findPreference<Preference>("about_version")?.setOnPreferenceClickListener {
            (activity as? AppCompatActivity)?.let { host -> AppUpdatePrompt.start(host) }
            true
        }

        findPreference<Preference>("about_build")?.apply {
            try {
                val commitId = io.github.tabssh.BuildConfig.GIT_COMMIT_ID
                val buildDate = io.github.tabssh.BuildConfig.BUILD_DATE
                val buildType = io.github.tabssh.BuildConfig.BUILD_TYPE
                summary = getString(
                    R.string.settings_summary_build_info,
                    commitId,
                    buildDate,
                    buildType
                )
            } catch (e: Exception) {
                Logger.e("SettingsMainFragment", "Failed to load build info", e)
                summary = getString(R.string.settings_summary_build_unavailable)
            }
        }
    }
}

// Dedicated recording/transcript settings screen — the preference keys here
// moved verbatim from preferences_terminal.xml and remain stable.
class RecordingSettingsFragment : SettingsPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_recording, rootKey)

        findPreference<Preference>("open_recordings")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), RecordingsActivity::class.java))
            true
        }
    }
}

class GeneralSettingsFragment : SettingsPreferenceFragment() {
    private var notificationSettingsReturnPending = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
                .setNotificationsEnabled(true)
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.isChecked = true
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.summary =
                getString(R.string.prefs_notifications_enabled_summary)
        } else {
            io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
                .setNotificationsEnabled(false)
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.isChecked = false
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.summary =
                getString(R.string.prefs_notifications_permission_needed)
            showErrorSnackbar(message = getString(R.string.settings_notifications_permission_denied))
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_general, rootKey)
        val preferences = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())

        findPreference<SwitchPreferenceCompat>("notif.enabled")?.apply {
            isPersistent = false
            val preferences = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
            isChecked = preferences.areNotificationsEnabled() && hasNotificationPermission()
            summary = if (hasNotificationPermission()) {
                getString(R.string.prefs_notifications_enabled_summary)
            } else {
                getString(R.string.prefs_notifications_permission_needed)
            }
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != true) {
                    preferences.setNotificationsEnabled(false)
                    return@setOnPreferenceChangeListener true
                }
                if (hasNotificationPermission()) {
                    preferences.setNotificationsEnabled(true)
                    return@setOnPreferenceChangeListener true
                }
                requestNotificationPermissionInContext()
                false
            }
        }

        // The F-Droid flavor gets its updates from the F-Droid client, so the switch is not offered there
        findPreference<Preference>("update.check_enabled")?.apply {
            isVisible = io.github.tabssh.update.AppUpdateWorker.isCheckAllowed()
            setOnPreferenceChangeListener { _, newValue ->
                val ctx = requireContext().applicationContext
                io.github.tabssh.storage.preferences.PreferenceManager.of(ctx).setAppUpdateCheckEnabled(newValue as Boolean)
                io.github.tabssh.update.AppUpdateWorker.schedule(ctx)
                true
            }
        }

        findPreference<Preference>("ui.language")?.setOnPreferenceChangeListener { _, newValue ->
            val lang = newValue as String
            val localeList = if (lang.isBlank() || lang == "system") {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(lang)
            }
            AppCompatDelegate.setApplicationLocales(localeList)
            true
        }

        findPreference<Preference>("ui.theme")?.setOnPreferenceChangeListener { _, newValue ->
            val theme = newValue as String
            when (theme) {
                "dark" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                "light" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                "system" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
            true
        }

        // Open system notification settings
        findPreference<Preference>("open_system_notification_settings")?.setOnPreferenceClickListener {
            openSystemNotificationSettings()
            true
        }

        // Max open tabs bounds: 1..200. Anything above ~200 risks OOM on
        // low-end devices because every tab holds a Termux session buffer.
        findPreference<Preference>("ui.max_tabs")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val n = raw.toIntOrNull()
            if (n == null || n < 1 || n > 200) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_max_tabs_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            true
        }

        findPreference<Preference>("cluster.max_concurrent")?.apply {
            summary = getString(R.string.prefs_cluster_max_concurrent_value, preferences.getClusterMaxConcurrent())
            setOnPreferenceClickListener {
                showClusterLimitEditor(
                    title = R.string.prefs_cluster_max_concurrent_title,
                    currentValue = preferences.getClusterMaxConcurrent(),
                    onSave = preferences::setClusterMaxConcurrent
                )
                true
            }
        }
        findPreference<Preference>("cluster.timeout")?.apply {
            summary = getString(R.string.prefs_cluster_timeout_value, preferences.getClusterTimeoutMs() / 1000)
            setOnPreferenceClickListener {
                showClusterLimitEditor(
                    title = R.string.prefs_cluster_timeout_title,
                    currentValue = (preferences.getClusterTimeoutMs() / 1000).toInt(),
                    onSave = { seconds -> preferences.setClusterTimeoutMs(seconds.toLong() * 1000L) }
                )
                true
            }
        }
    }

    private fun showClusterLimitEditor(title: Int, currentValue: Int, onSave: (Int) -> Unit) {
        val input = com.google.android.material.textfield.TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(currentValue.toString())
            setSelection(text?.length ?: 0)
        }
        val inputLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
            setPadding(
                resources.getDimensionPixelSize(R.dimen.space_md),
                resources.getDimensionPixelSize(R.dimen.space_sm),
                resources.getDimensionPixelSize(R.dimen.space_md),
                resources.getDimensionPixelSize(R.dimen.space_sm)
            )
            addView(input)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setView(inputLayout)
            .setPositiveButton(R.string.save) { _, _ ->
                val value = input.text?.toString()?.toIntOrNull()
                if (value == null || value < 1) {
                    showErrorSnackbar(message = getString(R.string.prefs_cluster_value_invalid))
                    return@setPositiveButton
                }
                onSave(value)
                activity?.recreate()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (notificationSettingsReturnPending) {
            notificationSettingsReturnPending = false
            val granted = hasNotificationPermission()
            io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
                .setNotificationsEnabled(granted)
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.isChecked = granted
            findPreference<SwitchPreferenceCompat>("notif.enabled")?.summary = getString(
                if (granted) {
                    R.string.prefs_notifications_enabled_summary
                } else {
                    R.string.prefs_notifications_permission_needed
                }
            )
        }
    }

    private fun hasNotificationPermission(): Boolean = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
        requireContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermissionInContext() {
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        val context = requireContext()
        val preferences = io.github.tabssh.storage.preferences.PreferenceManager.of(context)
        when (
            io.github.tabssh.utils.PermissionRequestPolicy.action(
                shouldShowRequestPermissionRationale(permission),
                preferences.wasNotificationPermissionRequested()
            )
        ) {
            io.github.tabssh.utils.PermissionRequestAction.SHOW_RATIONALE -> {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.settings_notifications_permission_title)
                    .setMessage(R.string.settings_notifications_permission_rationale)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.settings_notifications_permission_continue) { _, _ ->
                        launchNotificationPermission(permission, preferences)
                    }
                    .show()
            }

            io.github.tabssh.utils.PermissionRequestAction.OPEN_SETTINGS -> {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.settings_notifications_permission_title)
                    .setMessage(R.string.settings_notifications_permission_settings)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.prefs_open_system_notification_settings_title) { _, _ ->
                        notificationSettingsReturnPending = true
                        openSystemNotificationSettings()
                    }
                    .show()
            }

            io.github.tabssh.utils.PermissionRequestAction.REQUEST -> launchNotificationPermission(permission, preferences)
        }
    }

    private fun launchNotificationPermission(
        permission: String,
        preferences: io.github.tabssh.storage.preferences.PreferenceManager
    ) {
        preferences.setNotificationPermissionRequested(true)
        notificationPermissionLauncher.launch(permission)
    }

    private fun openSystemNotificationSettings() {
        try {
            val intent = Intent().apply {
                when {
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O -> {
                        action = android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
                        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, requireContext().packageName)
                    }

                    else -> {
                        action = "android.settings.APP_NOTIFICATION_SETTINGS"
                        putExtra("app_package", requireContext().packageName)
                        putExtra("app_uid", requireContext().applicationInfo.uid)
                    }
                }
            }
            startActivity(intent)
        } catch (e: Exception) {
            // Fallback to app details settings
            try {
                val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:${requireContext().packageName}")
                }
                startActivity(intent)
            } catch (e2: Exception) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_notification_settings_unavailable), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            }
        }
    }
}

class SecuritySettingsFragment : SettingsPreferenceFragment() {

    /** App Security is blocked at every level that has a block setting; the rest of Settings follows the level. */
    override fun onResume() {
        super.onResume()
        io.github.tabssh.ui.utils.ScreenshotPolicy.apply(
            requireActivity().window,
            io.github.tabssh.ui.utils.ScreenshotPolicy.MODE_LIMITED,
            io.github.tabssh.ui.utils.ScreenshotPolicy.Screen.APP_SECURITY
        )
    }

    override fun onPause() {
        super.onPause()
        val mode = (requireActivity().application as TabSSHApplication).preferencesManager.getScreenshotMode()
        io.github.tabssh.ui.utils.ScreenshotPolicy.apply(
            requireActivity().window,
            mode,
            io.github.tabssh.ui.utils.ScreenshotPolicy.Screen.NORMAL
        )
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_security, rootKey)

        // Show the effective level (a switch-era install has no saved level yet) and re-apply it at once.
        findPreference<androidx.preference.ListPreference>("security.screenshots")?.let { pref ->
            val prefs = (requireActivity().application as TabSSHApplication).preferencesManager
            pref.value = prefs.getScreenshotMode()
        }

        findPreference<Preference>("view_known_hosts")?.setOnPreferenceClickListener {
            startActivity(android.content.Intent(requireContext(), KnownHostsActivity::class.java))
            true
        }

        // Clear known hosts functionality
        findPreference<Preference>("clear_known_hosts")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_dialog_clear_known_hosts_title)
                .setMessage(R.string.settings_dialog_clear_known_hosts_message)
                .setPositiveButton(R.string.action_clear) { _, _ ->
                    clearKnownHosts()
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
            true
        }

        // Security lock - enable/disable biometric based on lock state
        findPreference<SwitchPreferenceCompat>("security.lock")?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            val message = if (enabled) {
                R.string.settings_toast_security_lock_enabled
            } else {
                R.string.settings_toast_security_lock_disabled
            }
            com.google.android.material.snackbar.Snackbar.make(requireView(), getString(message), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            true
        }

        // Biometric authentication
        findPreference<SwitchPreferenceCompat>("security.biometric")?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            if (enabled) {
                // Check if biometric is available
                val biometricManager = androidx.biometric.BiometricManager.from(requireContext())
                when (biometricManager.canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
                    androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS -> {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_enabled), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        true
                    }

                    androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_no_hardware), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        false
                    }

                    androidx.biometric.BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_hw_unavailable), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        false
                    }

                    androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_none_enrolled), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                        false
                    }

                    else -> {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_unavailable), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        false
                    }
                }
            } else {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_biometric_disabled), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                true
            }
        }

        // Lock timeout
        findPreference<Preference>("security.lock_timeout")?.setOnPreferenceChangeListener { _, newValue ->
            val timeout = newValue as String
            val minutes = timeout.toInt() / 60
            val message = resources.getQuantityString(
                R.plurals.settings_toast_lock_timeout_minutes,
                minutes,
                minutes
            )
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            true
        }

        // Wave 3.2 — PIN lock setup / change / disable
        findPreference<Preference>("app_lock_pin_setup")?.setOnPreferenceClickListener {
            val app = tabSSHApp
            val enabled = app.preferencesManager.isAppLockEnabled()
            val ctx = requireContext()
            val items = if (enabled) {
                arrayOf(
                    getString(R.string.settings_item_change_pin),
                    getString(R.string.settings_item_disable_pin)
                )
            } else {
                arrayOf(getString(R.string.settings_item_set_pin))
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.settings_dialog_app_lock_pin_title)
                // Dispatch on the item index, never on the label — the labels are
                // localized, so a string comparison would stop matching in every
                // language but English. Index 1 exists only while a PIN is set and
                // is always "Disable PIN lock"; index 0 always opens PIN setup.
                .setItems(items) { _, which ->
                    if (enabled && which == 1) {
                        app.preferencesManager.setAppLockEnabled(false)
                        app.preferencesManager.clearAppLockPinHash()
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_pin_lock_disabled), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    } else {
                        startActivity(io.github.tabssh.ui.activities.PinLockActivity.setupIntent(ctx))
                    }
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun clearKnownHosts() {
        try {
            val app = requireActivity().application as? TabSSHApplication
            if (app == null) {
                Logger.e("Settings", "Failed to get TabSSHApplication instance")
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_app_unavailable), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return
            }

            // Clear host keys from database
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        app.database.hostKeyDao().deleteAllHostKeys()
                    }
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_known_hosts_cleared), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    Logger.i("Settings", "Cleared all known hosts")
                } catch (e: Exception) {
                    Logger.e("Settings", "Database error while clearing known hosts", e)
                    val message = getString(
                        R.string.settings_toast_known_hosts_clear_error_detail,
                        getString(R.string.error_mapper_generic)
                    )
                    showErrorSnackbar(message = message)
                }
            }
        } catch (e: Exception) {
            Logger.e("Settings", "Failed to clear known hosts", e)
            showErrorSnackbar(message = getString(R.string.settings_toast_known_hosts_clear_error))
        }
    }
}

class TerminalSettingsFragment : SettingsPreferenceFragment() {

    // Strong reference to the SharedPreferences listener — Android holds it
    // via WeakReference, so without this field it would be garbage-collected
    // and the Default Multiplexer summary would stop refreshing.
    private var multiplexerPrefsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val themeImportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { importThemeFromUri(it) }
    }

    private val themeExportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { exportThemeToUri(it) }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_terminal, rootKey)

        // Terminal theme change listener
        findPreference<Preference>("terminal.theme")?.setOnPreferenceChangeListener { _, newValue ->
            val themeName = newValue as String
            val message = getString(R.string.settings_toast_terminal_theme_changed, themeName)
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Terminal theme changed to: $themeName")
            true
        }

        // Open Theme Editor
        findPreference<Preference>("open_theme_editor")?.setOnPreferenceClickListener {
            startActivity(ThemeEditorActivity.createIntent(requireContext()))
            true
        }

        // Terminal font change listener
        findPreference<Preference>("terminal.font")?.setOnPreferenceChangeListener { _, newValue ->
            val fontName = newValue as String
            val message = getString(R.string.settings_toast_terminal_font_changed, fontName)
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Terminal font changed to: $fontName")
            true
        }

        // Font size change listener
        findPreference<Preference>("terminal.font_size")?.setOnPreferenceChangeListener { _, newValue ->
            val size = newValue as Int
            val message = getString(R.string.settings_toast_font_size, size)
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Terminal font size changed to: $size")
            true
        }

        // Cursor style change listener
        findPreference<Preference>("terminal.cursor_style")?.setOnPreferenceChangeListener { _, newValue ->
            val style = newValue as String
            val message = getString(R.string.settings_toast_cursor_style, style)
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Cursor style changed to: $style")
            true
        }

        // Scrollback summary — the simple summary provider showed the raw
        // stored value, so the default read as a bare "-1" with no meaning.
        findPreference<androidx.preference.EditTextPreference>("terminal.scrollback")?.summaryProvider =
            androidx.preference.Preference.SummaryProvider<androidx.preference.EditTextPreference> { pref ->
                when (val lines = pref.text?.toIntOrNull() ?: SCROLLBACK_UNLIMITED) {
                    SCROLLBACK_UNLIMITED -> getString(
                        R.string.settings_summary_scrollback_unlimited,
                        io.github.tabssh.utils.Format.count(SCROLLBACK_MAX_LINES)
                    )

                    else -> resources.getQuantityString(
                        R.plurals.settings_summary_scrollback_lines,
                        lines,
                        io.github.tabssh.utils.Format.count(lines)
                    )
                }
            }

        // Scrollback buffer change listener
        findPreference<Preference>("terminal.scrollback")?.setOnPreferenceChangeListener { _, newValue ->
            val lines = newValue as String
            try {
                val numLines = lines.toInt()
                // -1 = unlimited, minimum 250 lines
                if (numLines != SCROLLBACK_UNLIMITED && numLines < SCROLLBACK_MIN_LINES) {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_scrollback_min), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    return@setOnPreferenceChangeListener false
                }
                if (numLines > SCROLLBACK_MAX_LINES && numLines != SCROLLBACK_UNLIMITED) {
                    val limit = getString(
                        R.string.settings_toast_scrollback_max,
                        io.github.tabssh.utils.Format.count(SCROLLBACK_MAX_LINES)
                    )
                    com.google.android.material.snackbar.Snackbar.make(requireView(), limit, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    return@setOnPreferenceChangeListener false
                }
                val message = if (numLines == SCROLLBACK_UNLIMITED) {
                    getString(R.string.settings_toast_scrollback_unlimited)
                } else {
                    resources.getQuantityString(
                        R.plurals.settings_toast_scrollback_lines,
                        numLines,
                        io.github.tabssh.utils.Format.count(numLines)
                    )
                }
                com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                Logger.i("Settings", "Scrollback buffer changed to: $numLines")
                true
            } catch (e: NumberFormatException) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_invalid_number), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                false
            }
        }

        val app = tabSSHApp

        // Import custom theme click listener
        findPreference<Preference>("import_custom_theme")?.setOnPreferenceClickListener {
            themeImportLauncher.launch("application/json")
            true
        }

        // Export current theme click listener
        findPreference<Preference>("export_current_theme")?.setOnPreferenceClickListener {
            val themeName = app.preferencesManager.getTheme()
            themeExportLauncher.launch("$themeName.json")
            true
        }

        // Keyboard customization click listener
        findPreference<Preference>("customize_keyboard_layout")?.setOnPreferenceClickListener {
            val intent = android.content.Intent(requireContext(), KeyboardCustomizationActivity::class.java)
            startActivity(intent)
            true
        }

        // Reset keyboard layout — wipes the saved JSON so the next
        // terminal launch falls back to the built-in default. Confirm
        // first since it's destructive (user could have spent time
        // arranging keys).
        findPreference<Preference>("reset_keyboard_layout")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_dialog_reset_keyboard_title)
                .setMessage(R.string.settings_dialog_reset_keyboard_message)
                .setPositiveButton(R.string.settings_action_reset) { _, _ ->
                    app.preferencesManager.setKeyboardLayoutJson(null)
                    // Clear the customised flag so future default-layout updates
                    // propagate automatically — the user chose the default layout.
                    app.preferencesManager.setKeyboardLayoutCustomized(false)
                    app.preferencesManager.setKeyboardLayoutVersion(
                        io.github.tabssh.ui.keyboard.MultiRowKeyboardView.CURRENT_DEFAULT_LAYOUT_VERSION
                    )
                    updateKeyboardLayoutState()
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_keyboard_layout_reset), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    Logger.i("Settings", "Keyboard layout reset to default")
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
            true
        }

        wireMultiplexerPrefixSummary()
        updateKeyboardLayoutState()
    }

    override fun onResume() {
        super.onResume()
        updateKeyboardLayoutState()
    }

    private fun updateKeyboardLayoutState() {
        val preference = findPreference<Preference>("reset_keyboard_layout") ?: return
        val isCustom = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext())
            .isKeyboardLayoutCustomized()
        preference.isVisible = isCustom
        preference.summary = buildString {
            append(getString(R.string.prefs_reset_keyboard_layout_summary))
            append("\n")
            append(getString(if (isCustom) R.string.settings_preference_state_custom else R.string.settings_preference_state_default))
        }
    }

    /**
     * Default Multiplexer summary: show the *live* custom prefix
     * (e.g. "tmux (C-Space)") instead of a hardcoded "(Ctrl+B)" — the
     * displayed prefix must reflect what each multiplexer is actually
     * configured to send, not the upstream default.
     */
    private fun wireMultiplexerPrefixSummary() {
        val multiplexerTypePref = findPreference<androidx.preference.ListPreference>("mux.type")
        val prefixKeyFor: (String?) -> String = { type ->
            when (type) {
                "screen" -> "mux.prefix_screen"
                "zellij" -> "mux.prefix_zellij"
                "herdr" -> "mux.prefix_herdr"
                else -> "mux.prefix_tmux"
            }
        }
        val defaultPrefixFor: (String?) -> String = { type ->
            when (type) {
                "screen" -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_SCREEN
                "zellij" -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_ZELLIJ
                "herdr" -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_HERDR
                else -> io.github.tabssh.storage.preferences.PreferenceManager.DEFAULT_PREFIX_TMUX
            }
        }
        // SummaryProvider re-runs on every bind, so the displayed prefix
        // always reflects the live custom value rather than the upstream
        // default of the chosen multiplexer. The label comes from the entries
        // array so the visible text is the localized name, not the raw value.
        multiplexerTypePref?.summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.ListPreference> { pref ->
            val type = pref.value ?: "tmux"
            val effective = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext()).getMultiplexerPrefix(type).trim()
            val label = pref.entry?.toString() ?: type
            getString(R.string.settings_summary_multiplexer_type, label, effective)
        }
        // When the type changes OR any of the three custom prefixes change,
        // re-bind the type pref so its SummaryProvider runs again. SetSummary
        // is ignored while a SummaryProvider is attached (the provider takes
        // precedence in Preference#getSummary), so we force re-evaluation by
        // detaching and re-attaching the provider. SharedPreferences listener
        // fires AFTER the value has been committed — onPreferenceChange fires
        // before, so we'd read stale values from it.
        val sharedPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "mux.type" ||
                key == "mux.prefix_tmux" ||
                key == "mux.prefix_screen" ||
                key == "mux.prefix_zellij" ||
                key == "mux.prefix_herdr"
            ) {
                multiplexerTypePref?.let { p ->
                    val sp = p.summaryProvider
                    p.summaryProvider = null
                    p.summaryProvider = sp
                }
            }
        }
        io.github.tabssh.storage.preferences.NamedPreferences.settings(requireContext())
            .registerOnSharedPreferenceChangeListener(sharedPrefsListener)
        multiplexerPrefsListener = sharedPrefsListener
    }

    override fun onDestroy() {
        multiplexerPrefsListener?.let {
            io.github.tabssh.storage.preferences.NamedPreferences.settings(requireContext())
                .unregisterOnSharedPreferenceChangeListener(it)
        }
        multiplexerPrefsListener = null
        super.onDestroy()
    }

    private fun importThemeFromUri(uri: android.net.Uri) {
        val app = tabSSHApp
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val json = requireContext().contentResolver
                    .openInputStream(uri)?.use {
                        io.github.tabssh.utils.BoundedTextReader.readUtf8(
                            it,
                            io.github.tabssh.utils.BoundedTextReader.MAX_TEXT_IMPORT_BYTES
                        )
                    }
                if (json.isNullOrBlank()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_theme_file_empty), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val result = app.themeManager.importTheme(json)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    when (result) {
                        is io.github.tabssh.themes.definitions.ImportThemeResult.Success ->
                            com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_theme_imported, result.theme.name), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()

                        is io.github.tabssh.themes.definitions.ImportThemeResult.Error ->
                            showErrorSnackbar(
                                message = getString(
                                    R.string.import_qr_import_failed_fmt,
                                    getString(R.string.error_mapper_generic)
                                )
                            )
                    }
                }
            } catch (e: Exception) {
                Logger.e("Settings", "Theme import failed", e)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    showErrorSnackbar(
                        message = getString(
                            R.string.import_qr_import_failed_fmt,
                            getString(R.string.error_mapper_generic)
                        )
                    )
                }
            }
        }
    }

    private fun exportThemeToUri(uri: android.net.Uri) {
        val app = tabSSHApp
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val themeId = app.preferencesManager.getTheme()
                val json = app.themeManager.exportTheme(themeId)
                if (json == null) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_theme_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                requireContext().contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                    it.write(json)
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_theme_exported), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Logger.e("Settings", "Theme export failed", e)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    showErrorSnackbar(
                        message = getString(
                            R.string.identity_export_failed_fmt,
                            getString(R.string.error_mapper_generic)
                        )
                    )
                }
            }
        }
    }

    companion object {
        // Sentinel stored in `terminal_scrollback` meaning "keep everything the
        // per-tab cap allows".
        private const val SCROLLBACK_UNLIMITED = -1

        // Below this the buffer is too short to scroll back through a single
        // `ls -la` on a busy directory.
        private const val SCROLLBACK_MIN_LINES = 250

        // Hard per-tab cap — every retained line holds a Termux row buffer, so
        // more than this risks OOM on low-end devices.
        private const val SCROLLBACK_MAX_LINES = 50_000
    }
}

class ConnectionSettingsFragment : SettingsPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_connection, rootKey)

        // Default username change listener
        findPreference<Preference>("ssh.default_username")?.setOnPreferenceChangeListener { _, newValue ->
            val username = newValue as String
            if (username.isBlank()) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_username_empty), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            val message = getString(R.string.settings_toast_default_username, username)
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Default username changed to: $username")
            true
        }

        // Default port change listener
        findPreference<Preference>("ssh.default_port")?.setOnPreferenceChangeListener { _, newValue ->
            val port = newValue as String
            try {
                val portNum = port.toInt()
                if (portNum < 1 || portNum > 65535) {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_port_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    return@setOnPreferenceChangeListener false
                }
                val message = getString(R.string.settings_toast_default_port, portNum)
                com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                Logger.i("Settings", "Default port changed to: $portNum")
                true
            } catch (e: NumberFormatException) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.conn_edit_port_invalid), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                false
            }
        }

        // Connection timeout change listener.
        // Bounds: 1..600 seconds. A 0 timeout would make connect() return
        // immediately; >600s blocks the UI for ten minutes on a dead host.
        findPreference<Preference>("ssh.connect_timeout")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val seconds = raw.toIntOrNull()
            if (seconds == null || seconds < 1 || seconds > 600) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_connect_timeout_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            val message = resources.getQuantityString(
                R.plurals.settings_toast_connect_timeout_seconds,
                seconds,
                seconds
            )
            com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            Logger.i("Settings", "Connection timeout changed to: $seconds")
            true
        }

        // Server alive interval bounds: 0 disables keepalive, max 3600s (1h).
        // Negative values would be coerced to Int and rejected by JSch.
        findPreference<Preference>("ssh.server_alive_interval")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val seconds = raw.toIntOrNull()
            if (seconds == null || seconds < 0 || seconds > 3600) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_keepalive_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            Logger.i("Settings", "Server alive interval changed to: $seconds")
            true
        }

        // File open size limit bounds: 1..2000 MB. RemoteFileOpener reads
        // this via PreferenceManager.getFileOpenSizeLimitMb() before every
        // file:// / SFTP "Open" download.
        findPreference<Preference>("sftp.open_size_limit_mb")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val mb = raw.toIntOrNull()
            if (mb == null || mb < 1 || mb > 2000) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_file_size_limit_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            true
        }

        // Keep-alive listener removed — the toggle and interval preferences
        // are gone from preferences_connection.xml. SSH-layer keepalive is
        // unconditionally on at the mobile-default 10s interval (see
        // SSHConnection.configureSession).
    }
}

/**
 * Audit Log Settings Fragment
 */
class AuditSettingsFragment : SettingsPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_audit, rootKey)

        val app = tabSSHApp

        // MDM status banner — show and lock the toggle when an EMM policy is active.
        if (app.auditLogManager.isMdmManaged()) {
            findPreference<Preference>("audit_mdm_status")?.isVisible = true
            findPreference<androidx.preference.SwitchPreferenceCompat>("audit.enabled")?.apply {
                isEnabled = false
                // Reflect the MDM-forced value so the toggle shows the right state.
                isChecked = app.auditLogManager.isEnabled()
            }
        }

        // Bounds for audit log size: 1..10000 MB. Below 1MB would truncate
        // within seconds on a chatty session; above 10GB exhausts storage.
        findPreference<Preference>("audit.max_size_mb")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val n = raw.toIntOrNull()
            if (n == null || n < 1 || n > 10_000) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_audit_max_size_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            true
        }

        // Bounds for retention: 1..3650 days (~10 years). Zero would prune
        // entries before they could be read; >10y is effectively unlimited.
        findPreference<Preference>("audit.max_age_days")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val n = raw.toIntOrNull()
            if (n == null || n < 1 || n > 3650) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_audit_retention_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            true
        }

        // View logs button
        findPreference<Preference>("audit_log_viewer")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), AuditLogViewerActivity::class.java))
            true
        }

        // Export logs button
        findPreference<Preference>("audit_log_export")?.setOnPreferenceClickListener {
            exportAuditLogs()
            true
        }

        // Clear logs button
        findPreference<Preference>("audit_log_clear")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_dialog_clear_audit_logs_title)
                .setMessage(R.string.settings_dialog_clear_audit_logs_message)
                .setPositiveButton(R.string.action_clear) { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            app.auditLogManager.deleteAllLogs()
                        }
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_audit_logs_cleared), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
            true
        }

        Logger.d("AuditSettingsFragment", "Settings view created")
    }

    private fun exportAuditLogs() {
        lifecycleScope.launch {
            try {
                val app = tabSSHApp
                val logs = withContext(Dispatchers.IO) {
                    // Get last 1000 logs
                    app.database.auditLogDao().getRecent(1000)
                }

                val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val filename = "audit_logs_$timestamp.csv"

                // RFC 4180: double embedded quotes and quote any field holding
                // a comma, quote, or line break — commands/output routinely do.
                fun csvField(value: String): String = if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                    "\"" + value.replace("\"", "\"\"") + "\""
                } else {
                    value
                }
                val file = java.io.File(requireContext().getExternalFilesDir(null), filename)
                withContext(Dispatchers.IO) {
                    file.writeText(
                        buildString {
                            append("Timestamp,Connection,Session,EventType,Command,Output\n")
                            logs.forEach { log ->
                                append("${log.timestamp},${csvField(log.connectionId)},${csvField(log.sessionId)},")
                                append("${csvField(log.eventType)},${csvField(log.command ?: "")},")
                                append("${csvField(log.output ?: "")}\n")
                            }
                        }
                    )
                }

                com.google.android.material.snackbar.Snackbar.make(
                    requireView(),
                    resources.getQuantityString(
                        R.plurals.settings_toast_audit_logs_exported,
                        logs.size,
                        io.github.tabssh.utils.Format.count(logs.size),
                        filename
                    ),
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Logger.e("Settings", "Settings export failed", e)
                showErrorSnackbar(
                    message = getString(
                        R.string.settings_toast_export_failed,
                        getString(R.string.error_mapper_generic)
                    )
                )
            }
        }
    }
}

class TaskerSettingsFragment : SettingsPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_tasker, rootKey)

        // Actions help
        findPreference<Preference>("tasker_actions_help")?.setOnPreferenceClickListener {
            showActionsHelp()
            true
        }

        // Events help
        findPreference<Preference>("tasker_events_help")?.setOnPreferenceClickListener {
            showEventsHelp()
            true
        }

        // Command timeout bounds: 100ms..1h (3_600_000ms). Below 100ms the
        // shell barely starts; above 1h Tasker tasks block forever.
        findPreference<Preference>("tasker.command_timeout")?.setOnPreferenceChangeListener { _, newValue ->
            val raw = (newValue as? String).orEmpty().trim()
            val n = raw.toLongOrNull()
            if (n == null || n < 100 || n > 3_600_000) {
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_tasker_timeout_range), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            true
        }

        // Load connection list for allowed connections
        val app = tabSSHApp
        lifecycleScope.launch {
            app.database.connectionDao().getAllConnections()
                .flowOn(Dispatchers.IO)
                .collect { connections ->
                    val entries = connections.map { it.name }.toTypedArray()
                    val values = connections.map { it.id }.toTypedArray()

                    findPreference<androidx.preference.MultiSelectListPreference>("tasker.allowed_connections")?.apply {
                        this.entries = entries
                        this.entryValues = values
                    }
                }
        }
    }

    private fun showActionsHelp() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_dialog_tasker_actions_title)
            .setMessage(R.string.settings_dialog_tasker_actions_message)
            .setPositiveButton(io.github.tabssh.R.string.ok, null)
            .show()
    }

    private fun showEventsHelp() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_dialog_tasker_events_title)
            .setMessage(R.string.settings_dialog_tasker_events_message)
            .setPositiveButton(io.github.tabssh.R.string.ok, null)
            .show()
    }
}

/**
 * Logging settings fragment
 */
class LoggingSettingsFragment : SettingsPreferenceFragment() {

    /**
     * Shows only the server settings that apply to the chosen paste service (the Pastebin API key
     * sits with the Pastebin server), so the screen is not a wall of twelve URLs.
     */
    private fun setupPasteServerVisibility() {
        val serviceKeys = mapOf(
            "auto" to listOf("paste.auto_url"),
            "cairnbin" to listOf("paste.cairnbin_url"),
            "microbin" to listOf("paste.microbin_url"),
            "lenpaste" to listOf("paste.lenpaste_url"),
            "stikked" to listOf("paste.stikked_url"),
            "pastebin" to listOf("paste.pastebin_url", "paste.pastebin_api_key"),
            "hastebin" to listOf("paste.hastebin_url"),
            "dpaste" to listOf("paste.dpaste_url"),
            "nullpointer" to listOf("paste.nullpointer_url"),
            "termbin" to listOf("paste.termbin_url")
        )
        fun apply(service: String) {
            val shown = serviceKeys[service].orEmpty()
            serviceKeys.values.flatten().forEach { key ->
                findPreference<androidx.preference.Preference>(key)?.isVisible = key in shown
            }
        }
        val list = findPreference<androidx.preference.ListPreference>("paste.service") ?: return
        apply(list.value ?: "auto")
        list.setOnPreferenceChangeListener { _, newValue ->
            apply(newValue as String)
            true
        }
    }

    private fun showPasteTokenDialog() {
        val ctx = requireContext()
        val prefs = (requireActivity().application as io.github.tabssh.TabSSHApplication).preferencesManager
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val serverLayout = com.google.android.material.textfield.TextInputLayout(ctx).apply {
            hint = getString(R.string.paste_token_server_hint)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
        }
        val serverEdit = com.google.android.material.textfield.TextInputEditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getPasteFallbackUrl() ?: io.github.tabssh.utils.paste.PasteServices.defaultUrl(io.github.tabssh.utils.paste.PasteServices.CAIRNBIN))
        }
        serverLayout.addView(serverEdit)
        val tokenLayout = com.google.android.material.textfield.TextInputLayout(ctx).apply {
            hint = getString(R.string.paste_token_hint)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val tokenEdit = com.google.android.material.textfield.TextInputEditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        tokenLayout.addView(tokenEdit)
        col.addView(serverLayout)
        col.addView(tokenLayout)
        fun base() = serverEdit.text.toString().trim().trimEnd('/')
        fun load() {
            val t = if (base().isEmpty()) null else prefs.getCairnbinToken(base())
            tokenEdit.setText(t.orEmpty())
            tokenLayout.helperText = if (t == null) getString(R.string.paste_token_none) else null
        }
        load()
        serverEdit.setOnFocusChangeListener { _, focused -> if (!focused) load() }
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.paste_token_dialog_title)
            .setView(col)
            .setPositiveButton(R.string.paste_token_save, null)
            .setNegativeButton(R.string.paste_token_remove, null)
            .setNeutralButton(R.string.paste_token_copy, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (base().isEmpty()) return@setOnClickListener
                prefs.setCairnbinToken(base(), tokenEdit.text.toString().trim())
                com.google.android.material.snackbar.Snackbar.make(requireView(), R.string.paste_token_saved, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                if (base().isNotEmpty()) prefs.setCairnbinToken(base(), null)
                com.google.android.material.snackbar.Snackbar.make(requireView(), R.string.paste_token_removed, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val t = tokenEdit.text.toString()
                if (t.isNotEmpty()) {
                    io.github.tabssh.utils.ClipboardHelper.copy(ctx, "token", t, sensitive = true)
                    com.google.android.material.snackbar.Snackbar.make(requireView(), R.string.paste_token_copied, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    /**
     * The fallback server must run Cairnbin (it provides the compatibility layers the fallback relies
     * on), so a typed URL is checked before it is saved. Blank turns the fallback off; never saving
     * it keeps the built-in default shown in the summary.
     */
    private fun setupPasteFallbackPreference() {
        val pref = findPreference<androidx.preference.EditTextPreference>("paste.fallback_url") ?: return
        val prefs = (requireActivity().application as io.github.tabssh.TabSSHApplication).preferencesManager
        pref.setSummaryProvider {
            val url = prefs.getPasteFallbackUrl()
            if (url == null) {
                getString(R.string.prefs_paste_fallback_off)
            } else {
                getString(R.string.prefs_paste_fallback_summary_fmt, url)
            }
        }
        pref.setOnBindEditTextListener { editText ->
            editText.setText(prefs.getPasteFallbackUrl().orEmpty())
            editText.setSelection(editText.text.length)
        }
        pref.setOnPreferenceChangeListener { _, newValue ->
            val url = (newValue as? String).orEmpty().trim().trimEnd('/')
            if (url.isEmpty()) return@setOnPreferenceChangeListener true
            com.google.android.material.snackbar.Snackbar.make(requireView(), R.string.prefs_paste_fallback_checking, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = io.github.tabssh.utils.paste.PasteDetector.isCairnbin(url)
                if (ok) {
                    pref.text = url
                } else {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), R.string.prefs_paste_fallback_not_cairnbin, com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                }
            }
            // Saved only after the server proves to be Cairnbin.
            false
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_logging, rootKey)

        // Debug Logging stays visible in release builds. It used to be hidden
        // unless BuildConfig.DEBUG_LOG was set (debug/devel only), which made
        // the sibling "View Debug Log" entry permanently useless in the
        // shipped app: the file was never written, and the one control that
        // could create it was not on screen. Production users do hit bugs that
        // only a device log can explain, and the toggle defaults to off, so
        // this costs a shipping user nothing until they opt in.
        findPreference<androidx.preference.PreferenceCategory>("debug_logging_category")?.let { category ->
            if (!io.github.tabssh.BuildConfig.DEBUG_LOG) {
                category.title = getString(R.string.pref_debug_logging_category_user)
            }
        }

        findPreference<androidx.preference.SwitchPreferenceCompat>("log.debug")
            ?.setDefaultValue(io.github.tabssh.BuildConfig.DEBUG_LOG)

        setupPasteFallbackPreference()
        setupPasteServerVisibility()
        findPreference<androidx.preference.Preference>("paste_token")?.setOnPreferenceClickListener {
            showPasteTokenDialog()
            true
        }
        findPreference<androidx.preference.Preference>("paste_my_pastes")?.setOnPreferenceClickListener {
            startActivity(android.content.Intent(requireContext(), MyPastesActivity::class.java))
            true
        }

        // Live-toggle the Logger when the user flips the master switch.
        // Without this, the pref persisted but `Logger.logToFile` /
        // `Logger.logFile` only updated on the next cold start. Now flipping
        // the switch creates the log file immediately (or stops writing
        // to it when turned off).
        findPreference<androidx.preference.SwitchPreferenceCompat>("log.debug")
            ?.setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                val app = requireActivity().application as io.github.tabssh.TabSSHApplication
                if (enabled) {
                    io.github.tabssh.utils.logging.Logger.forceEnableDebugMode(requireContext(), app.preferencesManager)
                    app.startAnrWatchdog()
                } else {
                    io.github.tabssh.utils.logging.Logger.disableDebugMode()
                    app.stopAnrWatchdog()
                }
                true
            }

        // Live-update the Logger min level when the user picks a new
        // value in the `debug_log_level` ListPreference, so the new
        // threshold takes effect immediately without a restart.
        findPreference<androidx.preference.ListPreference>("log.debug_level")
            ?.setOnPreferenceChangeListener { _, _ ->
                // Defer to the next frame so SharedPreferences has the new
                // value persisted before Logger re-reads it.
                requireView().post {
                    io.github.tabssh.utils.logging.Logger.updateMinLevelFromPrefs()
                }
                true
            }

        // Live-toggle keystroke-byte logging. Default off for privacy
        // (every byte typed at the terminal — including remote sudo/ssh
        // password prompts — flows through TermuxBridge). Static flag so
        // the bridge doesn't need to know about Context.
        findPreference<androidx.preference.SwitchPreferenceCompat>("log.keystroke_bytes")
            ?.setOnPreferenceChangeListener { _, newValue ->
                io.github.tabssh.terminal.TermuxBridge.logKeystrokeBytes = newValue as? Boolean ?: false
                true
            }
        // Apply persisted value on fragment open (covers cold start before
        // the user touches the toggle).
        io.github.tabssh.terminal.TermuxBridge.logKeystrokeBytes =
            (requireActivity().application as io.github.tabssh.TabSSHApplication)
                .preferencesManager.getBoolean("log.keystroke_bytes", false)

        // View Debug Log
        findPreference<Preference>("view_debug_log")?.setOnPreferenceClickListener {
            showLogViewer(R.string.settings_dialog_debug_log_title, "debug")
            true
        }

        // View Host Logs
        findPreference<Preference>("view_host_logs")?.setOnPreferenceClickListener {
            showHostLogsSelector()
            true
        }

        // View Audit Log — open the dedicated viewer (audit log lives in Room,
        // not a flat file, so we hand off to AuditLogViewerActivity).
        findPreference<Preference>("view_audit_log")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), AuditLogViewerActivity::class.java))
            true
        }

        // View Application Log
        findPreference<Preference>("view_app_log")?.setOnPreferenceClickListener {
            showLogViewer(R.string.settings_dialog_app_log_title, "app")
            true
        }

        // Export logs
        findPreference<Preference>("export_logs")?.setOnPreferenceClickListener {
            exportLogs()
            true
        }

        // Clear logs
        findPreference<Preference>("clear_logs")?.setOnPreferenceClickListener {
            clearLogs()
            true
        }

        // Test crash — debug builds only.  Throws a RuntimeException on the
        // main thread so the UncaughtExceptionHandler fires and the crash
        // dialog appears, letting developers verify crash reporting end-to-end.
        val testCrashPref = findPreference<androidx.preference.Preference>("test_crash")
        if (io.github.tabssh.BuildConfig.DEBUG_LOG) {
            testCrashPref?.setOnPreferenceClickListener {
                throw RuntimeException(
                    "Test crash — verify crash dialog\n" +
                        "Sensitive data that must be redacted: host=192.168.1.10 " +
                        "user=admin password=hunter2 token=abc123secret"
                )
                @Suppress("UNREACHABLE_CODE")
                true
            }
        } else {
            testCrashPref?.isVisible = false
        }
    }

    private fun showLogViewer(@androidx.annotation.StringRes titleRes: Int, logType: String) {
        val title = getString(titleRes)
        lifecycleScope.launch {
            try {
                // Disk reads must be off Main — these log files can reach
                // several MB and Logger's own read calls are synchronous.
                val logContent = withContext(Dispatchers.IO) {
                    when (logType) {
                        "debug" -> io.github.tabssh.utils.logging.Logger.getDebugLogs()

                        "app" -> io.github.tabssh.utils.logging.Logger.getRecentLogs()
                            .joinToString("\n") { "${it.timestamp} [${it.level}] ${it.tag}: ${it.message}" }

                        else -> getString(R.string.settings_log_none_available)
                    }
                }

                val displayContent = if (logContent.isBlank()) {
                    getString(R.string.settings_log_none_found)
                } else {
                    logContent
                }

                // Create scrollable text view
                val scrollView = android.widget.ScrollView(requireContext())
                val textView = android.widget.TextView(requireContext()).apply {
                    text = displayContent
                    setPadding(32, 16, 32, 16)
                    textSize = 12f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextIsSelectable(true)
                }
                scrollView.addView(textView)

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(title)
                    .setView(scrollView)
                    .setPositiveButton(R.string.close, null)
                    .setNeutralButton(R.string.copy_button) { _, _ ->
                        io.github.tabssh.utils.ClipboardHelper.copy(requireContext(), title, displayContent, sensitive = false)
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_log_copied), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.settings_action_report_issue) { _, _ ->
                        io.github.tabssh.ui.dialogs.ReportIssueDialog
                            .create(displayContent, logType)
                            .show(parentFragmentManager, "report_issue")
                    }
                    .show()
            } catch (e: Exception) {
                Logger.e("Settings", "Settings log load failed", e)
                showErrorSnackbar(message = getString(R.string.settings_toast_log_load_error, getString(R.string.error_mapper_generic)))
            }
        }
    }

    private fun showHostLogsSelector() {
        lifecycleScope.launch {
            try {
                // Directory listing is off Main to match the other log reads
                // in this fragment.
                val hostLogs = withContext(Dispatchers.IO) {
                    io.github.tabssh.utils.logging.Logger.getHostLogFiles()
                }

                if (hostLogs.isEmpty()) {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_no_host_logs), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    return@launch
                }

                val hostNames = hostLogs.map { it.name }.toTypedArray()

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.settings_dialog_select_host_log_title)
                    .setItems(hostNames) { _, which ->
                        showHostLogContent(hostLogs[which])
                    }
                    .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                    .show()
            } catch (e: Exception) {
                Logger.e("Settings", "Host logs load failed", e)
                showErrorSnackbar(message = getString(R.string.settings_toast_host_logs_load_error, getString(R.string.error_mapper_generic)))
            }
        }
    }

    private fun showHostLogContent(logFile: java.io.File) {
        lifecycleScope.launch {
            try {
                // Host log files can grow to several MB — read off Main to
                // avoid blocking the UI thread (this is the same hazard
                // documented in LogViewerActivity).
                val content = withContext(Dispatchers.IO) { logFile.readText() }
                val displayContent = if (content.isBlank()) {
                    getString(R.string.settings_log_no_content)
                } else {
                    content
                }

                val scrollView = android.widget.ScrollView(requireContext())
                val textView = android.widget.TextView(requireContext()).apply {
                    text = displayContent
                    setPadding(32, 16, 32, 16)
                    textSize = 12f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextIsSelectable(true)
                }
                scrollView.addView(textView)

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(logFile.name)
                    .setView(scrollView)
                    .setPositiveButton(R.string.close, null)
                    .setNeutralButton(R.string.copy_button) { _, _ ->
                        // Host logs contain real hostnames/usernames (never sanitized —
                        // see Logger.logHostEvent) — mark sensitive so the clipboard
                        // auto-clear timeout applies.
                        io.github.tabssh.utils.ClipboardHelper.copy(requireContext(), logFile.name, displayContent, sensitive = true)
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_log_copied), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                    .show()
            } catch (e: Exception) {
                Logger.e("Settings", "Settings log read failed", e)
                showErrorSnackbar(message = getString(R.string.settings_toast_log_read_error, getString(R.string.error_mapper_generic)))
            }
        }
    }

    private fun exportLogs() {
        lifecycleScope.launch {
            try {
                // getRecentLogs() reads the log file and writeText() writes the
                // export — both blocking disk I/O, kept off the main thread.
                val (filename, logCount) = withContext(Dispatchers.IO) {
                    val logs = io.github.tabssh.utils.logging.Logger.getRecentLogs()

                    val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                        .format(java.util.Date())
                    val exportFilename = "tabssh_logs_$timestamp.txt"

                    val file = java.io.File(requireContext().getExternalFilesDir(null), exportFilename)
                    file.writeText(
                        buildString {
                            append("TabSSH Application Logs\n")
                            append("Exported: $timestamp\n")
                            append("=".repeat(80) + "\n\n")

                            logs.forEach { log ->
                                append("${log.timestamp} [${log.level}] ${log.tag}: ${log.message}\n")
                            }
                        }
                    )

                    exportFilename to logs.size
                }

                if (!isAdded) return@launch
                com.google.android.material.snackbar.Snackbar.make(
                    requireView(),
                    resources.getQuantityString(
                        R.plurals.settings_toast_log_entries_exported,
                        logCount,
                        io.github.tabssh.utils.Format.count(logCount),
                        filename
                    ),
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                if (!isAdded) return@launch
                Logger.e("Settings", "Settings export failed", e)
                showErrorSnackbar(
                    message = getString(
                        R.string.settings_toast_export_failed,
                        getString(R.string.error_mapper_generic)
                    )
                )
            }
        }
    }

    private fun clearLogs() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_dialog_clear_logs_title)
            .setMessage(R.string.settings_dialog_clear_logs_message)
            .setPositiveButton(R.string.action_clear) { _, _ ->
                io.github.tabssh.utils.logging.Logger.clearLogs()
                com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_all_logs_cleared), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(io.github.tabssh.R.string.cancel, null)
            .show()
    }
}

/**
 * Monitoring settings screen.
 *
 * Covers the background host-availability worker: the global on/off toggle,
 * battery optimization exemption status (updated live in onResume so the user
 * immediately sees the result of tapping through to the system prompt), OEM
 * battery settings shortcut, default performance thresholds, and notification
 * channel access.
 */
class MonitoringSettingsFragment : SettingsPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: android.os.Bundle?, rootKey: String?) {
        bindPreferencesToWrapper()
        setPreferencesFromResource(R.xml.preferences_monitoring, rootKey)

        // Embed the selected entry label into the cooldown summary sentence so
        // the user sees e.g. "1 hour between repeated 'still down' notifications"
        // rather than a bare value or a literal "%s".
        findPreference<androidx.preference.ListPreference>("mon.alert_cooldown_minutes")
            ?.summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.ListPreference> { pref ->
            val entry = pref.entry
            if (entry.isNullOrEmpty()) {
                getString(R.string.settings_summary_not_set)
            } else {
                getString(R.string.settings_summary_alert_cooldown, entry)
            }
        }

        // Master toggle — schedule or cancel the background worker.
        findPreference<androidx.preference.SwitchPreferenceCompat>("mon.enabled")
            ?.setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                val ctx = requireContext()
                if (enabled) {
                    io.github.tabssh.background.HostAvailabilityWorker.schedule(ctx)
                    // Prompt for battery optimization if not already exempt.
                    io.github.tabssh.background.BatteryOptimizationHelper
                        .requestExemptionIfNeeded(ctx) {
                            io.github.tabssh.background.BatteryOptimizationHelper
                                .showManufacturerGuidanceIfNeeded(ctx)
                        }
                } else {
                    io.github.tabssh.background.HostAvailabilityWorker.cancel(ctx)
                }
                // Persist immediately so the BootReceiver and Application.onCreate
                // can read the same key on cold start.
                io.github.tabssh.storage.preferences.PreferenceManager.of(ctx).setMonitoringEnabled(enabled)
                true
            }

        // Container update-check toggle — the global tier only: per-host and per-image overrides
        // may still enable checks, so the worker keeps running and resolves each container itself.
        findPreference<androidx.preference.SwitchPreferenceCompat>("container.update_check_enabled")
            ?.setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                val ctx = requireContext()
                io.github.tabssh.background.ContainerUpdateCheckWorker.schedule(ctx)
                // Persist immediately so Application.onCreate reads the same
                // key on cold start.
                io.github.tabssh.storage.preferences.PreferenceManager.of(ctx).setContainerUpdateCheckEnabled(enabled)
                true
            }

        // Battery optimization action — opens the system exemption prompt.
        findPreference<androidx.preference.Preference>("monitoring_battery_status")
            ?.setOnPreferenceClickListener {
                val ctx = requireContext()
                if (io.github.tabssh.background.BatteryOptimizationHelper.isExempt(ctx)) {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_battery_already_exempt), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                } else {
                    io.github.tabssh.background.BatteryOptimizationHelper
                        .requestExemptionIfNeeded(ctx)
                }
                true
            }

        // OEM battery settings shortcut.
        findPreference<androidx.preference.Preference>("monitoring_oem_battery")
            ?.setOnPreferenceClickListener {
                io.github.tabssh.background.BatteryOptimizationHelper
                    .showManufacturerGuidanceIfNeeded(requireContext())
                true
            }

        // Notification channel deep-link (API 26+).
        findPreference<androidx.preference.Preference>("monitoring_open_notification_channel")
            ?.setOnPreferenceClickListener {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                    ).apply {
                        putExtra(
                            android.provider.Settings.EXTRA_APP_PACKAGE,
                            requireContext().packageName
                        )
                        putExtra(
                            android.provider.Settings.EXTRA_CHANNEL_ID,
                            io.github.tabssh.utils.NotificationHelper.CHANNEL_HOST_MONITORING
                        )
                    }
                    try {
                        startActivity(intent)
                    } catch (e: android.content.ActivityNotFoundException) {
                        com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_notification_channel_unavailable), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                } else {
                    com.google.android.material.snackbar.Snackbar.make(requireView(), getString(R.string.settings_toast_notification_channels_unsupported), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
                true
            }
    }

    override fun onResume() {
        super.onResume()
        // Refresh the battery status summary whenever the fragment becomes
        // visible — covers the case where the user taps through to the system
        // prompt, grants the exemption, and presses Back.
        updateBatteryStatusSummary()
    }

    private fun updateBatteryStatusSummary() {
        val ctx = requireContext()
        val exempt = io.github.tabssh.background.BatteryOptimizationHelper.isExempt(ctx)
        findPreference<androidx.preference.Preference>("monitoring_battery_status")?.apply {
            summary = if (exempt) {
                getString(R.string.settings_summary_battery_exempt)
            } else {
                getString(R.string.settings_summary_battery_not_exempt)
            }
        }
    }

    companion object {
        // Keys whose value must be an Int (SeekBarPreference). A previous bug in
    }
}
