package io.github.tabssh.storage.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager as AndroidPreferenceManager

/**
 * The only place the app opens a SharedPreferences file (AI.md PART 5, "no raw store access outside the wrapper").
 * [PreferenceManager] reads and writes the settings file key by key; the screens that register a change listener,
 * the backup and sync code that walk every key, and the small per-feature files (startup state, dashboard layout,
 * list filters) get their store from here instead of calling the platform directly.
 */
object NamedPreferences {

    /** The app's settings file, the one the preference screens write. */
    fun settings(context: Context): SharedPreferences = AndroidPreferenceManager.getDefaultSharedPreferences(context)

    /** A private per-feature file such as the startup state or a list's filter choice. */
    fun open(context: Context, name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
}
