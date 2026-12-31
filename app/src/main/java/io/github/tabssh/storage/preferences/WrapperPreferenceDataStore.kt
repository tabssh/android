package io.github.tabssh.storage.preferences

import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat

/**
 * Binds a preference screen to [PreferenceManager] instead of around it (AI.md PART 5, "Preferences"). It holds no
 * key and no default of its own: a read goes through the wrapper, which answers with the stored value or its own
 * default for that key, and a write goes through the wrapper's setters, so the stored formats stay exactly what the
 * wrapper writes. A key the wrapper does not know is answered with the default the caller passes.
 */
internal class WrapperPreferenceDataStore(private val wrapper: PreferenceManager) : PreferenceDataStore() {

    override fun getString(key: String, defValue: String?): String? = when {
        key == PreferenceManager.KEY_PASTEBIN_API_KEY -> wrapper.getPastebinApiKey()
        PreferenceRegistry.contains(key) -> wrapper.readString(key)
        else -> defValue
    }

    override fun putString(key: String, value: String?) {
        when {
            key == PreferenceManager.KEY_PASTEBIN_API_KEY -> {
                if (value == null) wrapper.resetToDefault(key) else wrapper.setPastebinApiKey(value)
            }

            value == null -> wrapper.remove(key)

            else -> wrapper.setString(key, value)
        }
    }

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = if (PreferenceRegistry.contains(key)) wrapper.getStringSet(key) else defValues

    override fun putStringSet(key: String, values: Set<String>?) {
        if (values == null) wrapper.remove(key) else wrapper.setStringSet(key, values)
    }

    override fun getInt(key: String, defValue: Int): Int = if (PreferenceRegistry.contains(key)) wrapper.readInt(key) else defValue

    override fun putInt(key: String, value: Int) = wrapper.setInt(key, value)

    override fun getLong(key: String, defValue: Long): Long = if (PreferenceRegistry.contains(key)) wrapper.getLong(key) else defValue

    override fun putLong(key: String, value: Long) = wrapper.setLong(key, value)

    override fun getBoolean(key: String, defValue: Boolean): Boolean = if (PreferenceRegistry.contains(key)) wrapper.getBoolean(key) else defValue

    override fun putBoolean(key: String, value: Boolean) = wrapper.setBoolean(key, value)
}

/** Call before `setPreferencesFromResource`: every preference of the screen then reads and writes through the wrapper. */
internal fun PreferenceFragmentCompat.bindPreferencesToWrapper() {
    preferenceManager.preferenceDataStore = WrapperPreferenceDataStore(PreferenceManager.of(requireContext()))
}
