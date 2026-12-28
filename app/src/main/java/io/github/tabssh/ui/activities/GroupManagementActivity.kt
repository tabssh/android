package io.github.tabssh.ui.activities

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.withTransaction
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.ConnectionGroup
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.replaceAllWithDiff
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.launch

/**
 * Activity for managing connection groups/folders
 * Allows creating, editing, deleting, and reordering groups
 */
class GroupManagementActivity : TabSSHActivity() {

    private lateinit var app: TabSSHApplication
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyStateLayout: View
    private lateinit var fab: FloatingActionButton
    private lateinit var adapter: GroupAdapter
    private val groups = mutableListOf<ConnectionGroup>()
    private var reorderPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_group_management)

        app = tabSSHApp

        setupToolbar()
        setupViews()
        loadGroups()
    }

    private fun setupToolbar() {
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setTitle(R.string.activity_label_manage_groups)
    }

    private fun setupViews() {
        recyclerView = findViewById(R.id.recycler_view_groups)
        emptyStateLayout = findViewById(R.id.layout_empty_state)
        fab = findViewById(R.id.fab_add_group)

        // Setup RecyclerView
        adapter = GroupAdapter(
            groups = groups,
            onGroupClick = { group -> editGroup(group) },
            onGroupDelete = { group -> deleteGroup(group) }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        // Setup drag-to-reorder
        val itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val fromPosition = viewHolder.bindingAdapterPosition
                val toPosition = target.bindingAdapterPosition
                if (fromPosition == RecyclerView.NO_POSITION || toPosition == RecyclerView.NO_POSITION ||
                    fromPosition !in groups.indices || toPosition !in groups.indices || fromPosition == toPosition
                ) {
                    return false
                }

                // Move the dragged item through the list. Swapping endpoints
                // breaks the visual order when a row crosses more than one item.
                val movedGroup = groups.removeAt(fromPosition)
                groups.add(toPosition, movedGroup)
                reorderPending = true

                adapter.notifyItemMoved(fromPosition, toPosition)
                return true
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                if (reorderPending) {
                    reorderPending = false
                    updateSortOrders()
                }
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // Not used
            }
        })
        itemTouchHelper.attachToRecyclerView(recyclerView)

        // Setup FAB
        fab.setOnClickListener {
            showCreateGroupDialog()
        }

        // Setup empty state button
        findViewById<View>(R.id.button_create_group).setOnClickListener {
            showCreateGroupDialog()
        }
    }

    private fun loadGroups() {
        lifecycleScope.launch {
            try {
                app.database.connectionGroupDao().getAllGroups().collect { groupList ->
                    runOnUiThread {
                        adapter.replaceAllWithDiff(
                            items = groups,
                            newItems = groupList,
                            areItemsTheSame = { a, b -> a.id == b.id }
                        )
                        updateEmptyState()
                    }

                    Logger.d("GroupManagementActivity", "Loaded ${groupList.size} groups")
                }
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to load groups", e)
                runOnUiThread {
                    showError(getString(R.string.group_mgmt_load_failed), getString(R.string.status_error))
                }
            }
        }
    }

    private fun updateEmptyState() {
        if (groups.isEmpty()) {
            emptyStateLayout.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            // The empty state carries its own "create group" button — leaving
            // the FAB up too puts two add buttons on one screen for the same
            // action.
            fab.visibility = View.GONE
        } else {
            emptyStateLayout.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            fab.visibility = View.VISIBLE
        }
    }

    private fun showCreateGroupDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_group, null)
        val nameInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_name)
        val colorInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_color)
        val iconInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_icon)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.group_mgmt_create_group_title)
            .setView(dialogView)
            .setPositiveButton(R.string.container_create) { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isBlank()) {
                    showError(getString(R.string.group_mgmt_name_empty), getString(R.string.status_error))
                    return@setPositiveButton
                }

                val color = colorInput.text.toString().trim().ifBlank { null }
                val icon = iconInput.text.toString().trim().ifBlank { null }

                createGroup(name, color, icon)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editGroup(group: ConnectionGroup) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_group, null)
        val nameInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_name)
        val colorInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_color)
        val iconInput = dialogView.findViewById<TextInputEditText>(R.id.edit_group_icon)

        // Pre-fill with existing values
        nameInput.setText(group.name)
        colorInput.setText(group.color ?: "")
        iconInput.setText(group.icon ?: "")

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.group_mgmt_edit_group_title)
            .setView(dialogView)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isBlank()) {
                    showError(getString(R.string.group_mgmt_name_empty), getString(R.string.status_error))
                    return@setPositiveButton
                }

                val color = colorInput.text.toString().trim().ifBlank { null }
                val icon = iconInput.text.toString().trim().ifBlank { null }

                updateGroup(group, name, color, icon)
            }
            .setNeutralButton(R.string.delete) { _, _ ->
                deleteGroup(group)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun createGroup(name: String, color: String?, icon: String?) {
        lifecycleScope.launch {
            try {
                if (app.database.connectionGroupDao().findByNaturalKey(name, null) != null) {
                    showError(getString(R.string.connections_group_name_taken_fmt, name), getString(R.string.status_error))
                    return@launch
                }
                val group = ConnectionGroup(
                    name = name,
                    color = color,
                    icon = icon,
                    sortOrder = groups.size,
                    createdAt = System.currentTimeMillis(),
                    modifiedAt = System.currentTimeMillis()
                )

                app.database.connectionGroupDao().insertGroup(group)

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.group_mgmt_group_created), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("GroupManagementActivity", "Created group: $name")
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to create group", e)
                runOnUiThread {
                    showError(getString(R.string.group_mgmt_create_failed), getString(R.string.status_error))
                }
            }
        }
    }

    private fun updateGroup(group: ConnectionGroup, name: String, color: String?, icon: String?) {
        lifecycleScope.launch {
            try {
                if (app.database.connectionGroupDao().findByNaturalKey(name, group.parentId, group.id) != null) {
                    showError(getString(R.string.connections_group_name_taken_fmt, name), getString(R.string.status_error))
                    return@launch
                }
                val updatedGroup = group.copy(
                    name = name,
                    color = color,
                    icon = icon,
                    modifiedAt = System.currentTimeMillis()
                )

                app.database.connectionGroupDao().updateGroup(updatedGroup)

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.group_mgmt_group_updated), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("GroupManagementActivity", "Updated group: $name")
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to update group", e)
                runOnUiThread {
                    showError(getString(R.string.group_mgmt_update_failed), getString(R.string.status_error))
                }
            }
        }
    }

    private fun deleteGroup(group: ConnectionGroup) {
        lifecycleScope.launch {
            try {
                // Check if group has connections
                val connectionCount = app.database.connectionGroupDao().getConnectionCountInGroup(group.id)

                if (connectionCount > 0) {
                    runOnUiThread {
                        MaterialAlertDialogBuilder(this@GroupManagementActivity)
                            .setTitle(R.string.group_mgmt_delete_group_title)
                            .setMessage(getString(R.string.group_mgmt_delete_group_message, connectionCount))
                            .setPositiveButton(R.string.delete) { _, _ ->
                                performDelete(group)
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    }
                } else {
                    performDelete(group)
                }
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to check group connections", e)
            }
        }
    }

    private fun performDelete(group: ConnectionGroup) {
        lifecycleScope.launch {
            try {
                app.database.withTransaction {
                    // Unassign all connections from this group
                    val dao = app.database.connectionDao()
                    val connections = dao.getConnectionsByGroup(group.id)
                    connections.forEach { connection ->
                        dao.updateConnection(connection.copy(groupId = null))
                    }

                    // Nullify group_id on any VNC hosts assigned to this group
                    app.database.vncHostDao().nullifyGroupId(group.id)

                    // Nullify group_id on any telnet hosts assigned to this group
                    app.database.telnetHostDao().nullifyGroupId(group.id)

                    // Delete the group
                    app.database.connectionGroupDao().deleteGroup(group)
                    // H6 — record the deletion so it propagates and is not resurrected.
                    TombstoneRecorder.record(app, TombstoneRecorder.GROUP, group.id)
                }

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.group_mgmt_group_deleted), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("GroupManagementActivity", "Deleted group: ${group.name}")
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to delete group", e)
                runOnUiThread {
                    showError(getString(R.string.group_mgmt_delete_failed), getString(R.string.status_error))
                }
            }
        }
    }

    private fun updateSortOrders() {
        lifecycleScope.launch {
            try {
                app.database.withTransaction {
                    groups.forEachIndexed { index, group ->
                        app.database.connectionGroupDao().updateGroupSortOrder(group.id, index)
                    }
                }
                io.github.tabssh.storage.preferences.NamedPreferences.open(this@GroupManagementActivity, "TabSSH").edit()
                    .putString("groups_sort", "CUSTOM")
                    .apply()
                Logger.d("GroupManagementActivity", "Updated sort orders")
            } catch (e: Exception) {
                Logger.e("GroupManagementActivity", "Failed to update sort orders", e)
            }
        }
    }

    /**
     * RecyclerView adapter for connection groups
     */
    private class GroupAdapter(
        private val groups: List<ConnectionGroup>,
        private val onGroupClick: (ConnectionGroup) -> Unit,
        private val onGroupDelete: (ConnectionGroup) -> Unit
    ) : RecyclerView.Adapter<GroupAdapter.GroupViewHolder>() {

        class GroupViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val nameText: TextView = itemView.findViewById(R.id.text_group_name)
            val detailsText: TextView = itemView.findViewById(R.id.text_group_details)
            val colorIndicator: View = itemView.findViewById(R.id.view_color_indicator)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_group, parent, false)
            return GroupViewHolder(view)
        }

        override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
            val group = groups[position]

            holder.nameText.text = group.name

            // Show color indicator if color is set
            if (group.color != null) {
                try {
                    val color = android.graphics.Color.parseColor(group.color)
                    holder.colorIndicator.setBackgroundColor(color)
                    holder.colorIndicator.visibility = View.VISIBLE
                } catch (e: Exception) {
                    holder.colorIndicator.visibility = View.GONE
                }
            } else {
                holder.colorIndicator.visibility = View.GONE
            }

            // Icon identifiers are semantic names (for example "folder"),
            // while user-provided emoji are already displayable glyphs.
            holder.detailsText.text = when (group.icon?.trim()?.lowercase()) {
                null, "" -> holder.itemView.context.getString(R.string.group_mgmt_empty_icon)
                "folder" -> "📁"
                "server" -> "🖥️"
                "cloud" -> "☁️"
                "vm", "virtual-machine" -> "🖥️"
                "database" -> "🗄️"
                "network" -> "🌐"
                "security", "lock" -> "🔒"
                else -> group.icon
            }

            holder.itemView.setOnClickListener {
                onGroupClick(group)
            }
        }

        override fun getItemCount(): Int = groups.size
    }
}
