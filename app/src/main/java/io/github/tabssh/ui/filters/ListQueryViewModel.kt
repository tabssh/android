package io.github.tabssh.ui.filters

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/**
 * The text query and the category choice of one list (AI.md PART 7): held in a [SavedStateHandle] so they survive
 * rotation and process death, and are never written to preferences, backup or sync.
 */
class ListQueryViewModel(private val state: SavedStateHandle) : ViewModel() {
    var query: String
        get() = state[KEY_QUERY] ?: ""
        set(value) {
            state[KEY_QUERY] = value
        }

    var category: String?
        get() = state[KEY_CATEGORY]
        set(value) {
            state[KEY_CATEGORY] = value
        }

    private companion object {
        const val KEY_QUERY = "list_query"
        const val KEY_CATEGORY = "list_category"
    }
}
