package io.github.tabssh.storage.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * PaneGroup — a saved, named, relaunchable set of up to 6 terminal
 * connections tiled into one grid inside a single terminal-tab-strip slot
 * (the "Panes" feature). Terminal-only (SSH/Telnet/Mosh) — VNC/SPICE are not
 * eligible members.
 *
 * [windows] is ordered in grid-fill order and editable by the user. Its host
 * ids are `ConnectableHost.id`s, not raw `ConnectionProfile.id`s. [layout] is
 * an opaque, serialized grid geometry string owned by the Panes UI layer.
 */
/**
 * One tiling-window-manager "window" slot within a [PaneGroup] — the
 * per-window config saved alongside the group so it can be replayed on
 * every open. [hostId] may repeat across windows in the same group (the
 * same host opened twice with different working directories) — order in
 * [PaneGroup.windows] is the grid fill order, not [hostId] uniqueness.
 * [workingDir] (optional) is `cd`'d into after connect via the session's
 * `postConnectScript`. [customTitle] (optional) overrides this window's
 * tile label.
 */
@Serializable
data class PaneWindowConfig(
    val hostId: String,
    val workingDir: String? = null,
    val customTitle: String? = null
)

@Serializable
@Entity(tableName = "pane_groups")
data class PaneGroup(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String = UUID.randomUUID().toString(),

    @ColumnInfo(name = "name")
    val name: String = "",

    @ColumnInfo(name = "layout")
    val layout: String = "",

    // Ordered per-window configs (host + optional working dir + optional custom title).
    @ColumnInfo(name = "windows", defaultValue = "[]")
    val windows: List<PaneWindowConfig> = emptyList(),

    // How the windows are arranged: grid, row, column, main_left or main_top (see PanesLayout).
    // The column keeps its first name; rows saved before layouts could be chosen hold
    // "horizontal" or "vertical", which only applied to exactly 2 windows and are read
    // through PanesLayout.resolve.
    @ColumnInfo(name = "split_direction", defaultValue = "horizontal")
    val splitDirection: String = "grid",

    @ColumnInfo(name = "sort_order", defaultValue = "0")
    val sortOrder: Int = 0,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "modified_at")
    val modifiedAt: Long = System.currentTimeMillis()
) {
    fun resolvedWindows(): List<PaneWindowConfig> = windows
}
