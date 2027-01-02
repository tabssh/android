package io.github.tabssh.backup

import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.sync.data.SyncDataCollector
import org.json.JSONArray
import org.json.JSONObject

/** Keeps registered preference defaults attached to the preference values in a backup. */
internal object BackupPreferenceProvenance {

    private val preferenceKeys: Map<String, Map<String, String>>
        get() = SyncDataCollector.SYNC_PREFERENCE_KEYS

    /** Adds default-state metadata only for fields present in each exported category. */
    fun addDefaultFields(root: JSONObject, preferences: PreferenceManager) {
        val categories = root.keys().asSequence().filter { it != "v" }.toList()
        for (category in categories) {
            val values = root.optJSONObject(category) ?: continue
            val defaultFields = preferenceKeys[category].orEmpty().filter { (field, key) ->
                values.has(field) && !preferences.isUserOverride(key)
            }.keys
            values.put("_defaultFields", JSONArray(defaultFields))
        }
    }

    /** Resets only registered fields explicitly marked default and present in the backup. */
    fun restoreDefaultFields(root: JSONObject, preferences: PreferenceManager): Set<String> {
        val resetKeys = mutableSetOf<String>()
        val categories = root.keys().asSequence().filter { it != "v" }.toList()
        for (category in categories) {
            val values = root.optJSONObject(category) ?: continue
            val defaultFields = values.optJSONArray("_defaultFields") ?: continue
            val categoryKeys = preferenceKeys[category].orEmpty()
            for (index in 0 until defaultFields.length()) {
                val field = defaultFields.optString(index)
                val key = categoryKeys[field] ?: continue
                if (values.has(field)) {
                    preferences.resetToDefault(key)
                    resetKeys.add(key)
                }
            }
        }
        return resetKeys
    }
}
