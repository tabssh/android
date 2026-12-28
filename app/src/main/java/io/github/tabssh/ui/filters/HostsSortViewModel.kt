package io.github.tabssh.ui.filters

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/**
 * The sort choice of the SSH hosts list and of its groups (AI.md PART 7): held in a [SavedStateHandle] so it survives
 * rotation and process death, and never written to preferences, backup or sync.
 */
class HostsSortViewModel(private val state: SavedStateHandle) : ViewModel() {
    var connections: String?
        get() = state[KEY_CONNECTIONS]
        set(value) {
            state[KEY_CONNECTIONS] = value
        }

    var groups: String?
        get() = state[KEY_GROUPS]
        set(value) {
            state[KEY_GROUPS] = value
        }

    private companion object {
        const val KEY_CONNECTIONS = "hosts_connections_sort"
        const val KEY_GROUPS = "hosts_groups_sort"
    }
}
