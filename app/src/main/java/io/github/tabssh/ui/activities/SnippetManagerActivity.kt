package io.github.tabssh.ui.activities

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.TextView
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.Snippet
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.replaceAllWithDiff
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Activity for managing command snippets
 * Allows creating, editing, deleting snippets and organizing by category
 */
class SnippetManagerActivity : TabSSHActivity() {

    private lateinit var app: TabSSHApplication
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyStateLayout: View
    private lateinit var fab: FloatingActionButton
    private lateinit var categoryChipGroup: ChipGroup
    private lateinit var adapter: SnippetAdapter
    private val snippets = mutableListOf<Snippet>()
    private val allSnippets = mutableListOf<Snippet>()
    private val queryModel: io.github.tabssh.ui.filters.ListQueryViewModel by viewModels()
    private var currentCategory: String?
        get() = queryModel.category
        set(value) {
            queryModel.category = value
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_snippet_manager)

        app = tabSSHApp

        setupToolbar()
        setupViews()
        loadSnippets()
    }

    private fun setupToolbar() {
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setTitle(R.string.activity_label_manage_snippets)

        findViewById<TextView>(R.id.text_header_emoji).text = getString(R.string.snippet_mgr_empty_icon)
        findViewById<TextView>(R.id.text_header_title).text = getString(R.string.activity_label_manage_snippets)
        findViewById<TextView>(R.id.text_header_subtitle).text = getString(R.string.snippet_mgr_header_subtitle)
    }

    private fun setupViews() {
        recyclerView = findViewById(R.id.recycler_view_snippets)
        emptyStateLayout = findViewById(R.id.layout_empty_state)
        fab = findViewById(R.id.fab_add_snippet)
        categoryChipGroup = findViewById(R.id.chip_group_categories)

        // Setup RecyclerView
        adapter = SnippetAdapter(
            snippets = snippets,
            onSnippetClick = { snippet -> editSnippet(snippet) },
            onSnippetDelete = { snippet -> deleteSnippet(snippet) },
            onSnippetUse = { snippet -> useSnippet(snippet) },
            onToggleFavorite = { snippet -> toggleFavorite(snippet) }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        // Setup FAB
        fab.setOnClickListener {
            showCreateSnippetDialog()
        }

        // Setup category filter chips
        setupCategoryChips()
    }

    private fun setupCategoryChips() {
        categoryChipGroup.isSingleSelection = true
        categoryChipGroup.isSelectionRequired = true
        categoryChipGroup.setOnCheckedStateChangeListener { group, checkedIds ->
            if (rebuildingChips) return@setOnCheckedStateChangeListener
            val chip = checkedIds.firstOrNull()?.let { group.findViewById<Chip>(it) }
            // The "All" chip carries no tag; a category chip carries its category name
            currentCategory = chip?.tag as? String
            filterByCategory(currentCategory)
        }
        updateCategoryChips(emptyList())
    }

    private var rebuildingChips = false

    private fun updateCategoryChips(categories: List<String>) {
        val names = categories.filter { it.isNotBlank() }.distinct().sorted()
        // A category that no longer exists falls back to "All"
        if (currentCategory != null && currentCategory !in names) currentCategory = null
        rebuildingChips = true
        try {
            categoryChipGroup.removeAllViews()
            val inflater = android.view.LayoutInflater.from(this)
            fun addChip(label: String, category: String?) {
                val chip = inflater.inflate(R.layout.chip_filter, categoryChipGroup, false) as Chip
                chip.id = android.view.View.generateViewId()
                chip.text = label
                chip.tag = category
                categoryChipGroup.addView(chip)
                chip.isChecked = category == currentCategory
            }
            addChip(getString(R.string.snippet_mgr_category_all), null)
            names.forEach { addChip(it, it) }
        } finally {
            rebuildingChips = false
        }
    }

    private fun filterByCategory(category: String?) {
        val newList = if (category == null) {
            allSnippets.toList()
        } else {
            allSnippets.filter { it.category == category }
        }
        adapter.replaceAllWithDiff(
            items = snippets,
            newItems = newList,
            areItemsTheSame = { a, b -> a.id == b.id }
        )
        updateEmptyState()
    }

    private fun loadSnippets() {
        lifecycleScope.launch {
            try {
                app.database.snippetDao().getAllSnippets().flowOn(Dispatchers.IO).collect { snippetList ->
                    allSnippets.clear()
                    allSnippets.addAll(snippetList)

                    runOnUiThread {
                        // Chips first: a category that no longer exists resets to "All" before the list is filtered
                        val categories = snippetList.map { it.category }.distinct()
                        updateCategoryChips(categories)
                        filterByCategory(currentCategory)
                    }

                    Logger.d("SnippetManagerActivity", "Loaded ${snippetList.size} snippets")
                }
            } catch (e: Exception) {
                Logger.e("SnippetManagerActivity", "Failed to load snippets", e)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.snippet_mgr_error_load_failed), getString(R.string.status_error))
                    }
                }
            }
        }
    }

    private fun updateEmptyState() {
        if (snippets.isEmpty()) {
            emptyStateLayout.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
        } else {
            emptyStateLayout.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
        }
    }

    private fun showCreateSnippetDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_snippet, null)
        val nameInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_name)
        val commandInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_command)
        val descriptionInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_description)
        val categoryInput = dialogView.findViewById<AutoCompleteTextView>(R.id.edit_snippet_category)

        // Setup category autocomplete
        lifecycleScope.launch {
            val categories = withContext(Dispatchers.IO) {
                app.database.snippetDao().getAllCategories()
            }
            val adapter = ArrayAdapter(this@SnippetManagerActivity, android.R.layout.simple_dropdown_item_1line, categories)
            categoryInput.setAdapter(adapter)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.snippet_mgr_dialog_title_create)
            .setView(dialogView)
            .setPositiveButton(R.string.container_create) { _, _ ->
                val name = nameInput.text.toString().trim()
                val command = commandInput.text.toString().trim()
                val description = descriptionInput.text.toString().trim()
                val category = categoryInput.text.toString().trim().ifBlank { getString(R.string.settings_general) }

                if (name.isBlank()) {
                    showError(getString(R.string.snippet_mgr_error_name_empty), getString(R.string.status_error))
                    return@setPositiveButton
                }
                if (command.isBlank()) {
                    showError(getString(R.string.snippet_mgr_error_command_empty), getString(R.string.status_error))
                    return@setPositiveButton
                }

                createSnippet(name, command, description, category)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editSnippet(snippet: Snippet) {
        if (io.github.tabssh.storage.snippets.BuiltInSnippets.isBuiltIn(snippet.id)) {
            showBuiltInSnippet(snippet)
            return
        }
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_snippet, null)
        val nameInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_name)
        val commandInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_command)
        val descriptionInput = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_description)
        val categoryInput = dialogView.findViewById<AutoCompleteTextView>(R.id.edit_snippet_category)

        // Pre-fill with existing values
        nameInput.setText(snippet.name)
        commandInput.setText(snippet.command)
        descriptionInput.setText(snippet.description)
        categoryInput.setText(snippet.category)

        // Setup category autocomplete
        lifecycleScope.launch {
            val categories = withContext(Dispatchers.IO) {
                app.database.snippetDao().getAllCategories()
            }
            val adapter = ArrayAdapter(this@SnippetManagerActivity, android.R.layout.simple_dropdown_item_1line, categories)
            categoryInput.setAdapter(adapter)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.snippet_mgr_dialog_title_edit)
            .setView(dialogView)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = nameInput.text.toString().trim()
                val command = commandInput.text.toString().trim()
                val description = descriptionInput.text.toString().trim()
                val category = categoryInput.text.toString().trim().ifBlank { getString(R.string.settings_general) }

                if (name.isBlank() || command.isBlank()) {
                    showError(getString(R.string.snippet_mgr_error_name_command_empty), getString(R.string.status_error))
                    return@setPositiveButton
                }

                updateSnippet(snippet, name, command, description, category)
            }
            .setNeutralButton(R.string.delete) { _, _ ->
                deleteSnippet(snippet)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun createSnippet(name: String, command: String, description: String, category: String) {
        lifecycleScope.launch {
            try {
                val snippet = Snippet(
                    name = name,
                    command = command,
                    description = description,
                    category = category,
                    createdAt = System.currentTimeMillis(),
                    modifiedAt = System.currentTimeMillis()
                )

                app.database.snippetDao().insertSnippet(snippet)

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.snippet_mgr_toast_created), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("SnippetManagerActivity", "Created snippet: $name")
            } catch (e: Exception) {
                Logger.e("SnippetManagerActivity", "Failed to create snippet", e)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.snippet_mgr_error_create_failed), getString(R.string.status_error))
                    }
                }
            }
        }
    }

    private fun updateSnippet(snippet: Snippet, name: String, command: String, description: String, category: String) {
        lifecycleScope.launch {
            try {
                val updatedSnippet = snippet.copy(
                    name = name,
                    command = command,
                    description = description,
                    category = category,
                    modifiedAt = System.currentTimeMillis()
                )

                app.database.snippetDao().updateSnippet(updatedSnippet)

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.snippet_mgr_toast_updated), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("SnippetManagerActivity", "Updated snippet: $name")
            } catch (e: Exception) {
                Logger.e("SnippetManagerActivity", "Failed to update snippet", e)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.snippet_mgr_error_update_failed), getString(R.string.status_error))
                    }
                }
            }
        }
    }

    /** Built-in snippets are read-only: show them, and offer a copy the user can edit. */
    private fun showBuiltInSnippet(snippet: Snippet) {
        MaterialAlertDialogBuilder(this)
            .setTitle(snippet.name)
            .setMessage(snippet.description + "\n\n" + snippet.command + "\n\n" + getString(R.string.snippet_mgr_builtin_note))
            .setPositiveButton(R.string.snippet_mgr_builtin_copy) { _, _ ->
                updateSnippetCopy(snippet)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateSnippetCopy(snippet: Snippet) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                app.database.snippetDao().insertSnippet(
                    snippet.copy(
                        id = java.util.UUID.randomUUID().toString(),
                        name = snippet.name + " (copy)",
                        usageCount = 0,
                        isFavorite = false,
                        createdAt = System.currentTimeMillis(),
                        modifiedAt = System.currentTimeMillis()
                    )
                )
            }
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), R.string.snippet_mgr_builtin_copied, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun deleteSnippet(snippet: Snippet) {
        if (io.github.tabssh.storage.snippets.BuiltInSnippets.isBuiltIn(snippet.id)) {
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), R.string.snippet_mgr_builtin_no_delete, Snackbar.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.snippet_mgr_dialog_title_delete)
            .setMessage(getString(R.string.connections_delete_message_fmt, snippet.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                performDelete(snippet)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun performDelete(snippet: Snippet) {
        lifecycleScope.launch {
            try {
                app.database.snippetDao().deleteSnippet(snippet)
                // H6 — record the deletion so it propagates and is not resurrected.
                TombstoneRecorder.record(app, TombstoneRecorder.SNIPPET, snippet.id)

                runOnUiThread {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.snippet_mgr_toast_deleted), Snackbar.LENGTH_SHORT).show()
                }

                Logger.i("SnippetManagerActivity", "Deleted snippet: ${snippet.name}")
            } catch (e: Exception) {
                Logger.e("SnippetManagerActivity", "Failed to delete snippet", e)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.snippet_mgr_error_delete_failed), getString(R.string.status_error))
                    }
                }
            }
        }
    }

    private fun useSnippet(snippet: Snippet) {
        // Increment usage count
        lifecycleScope.launch {
            app.database.snippetDao().incrementUsageCount(snippet.id)
        }

        // Show toast
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.snippet_mgr_toast_copied, snippet.name), Snackbar.LENGTH_SHORT).show()

        // Route through ClipboardHelper so a snippet copy cancels any pending sensitive clear.
        io.github.tabssh.utils.ClipboardHelper.copy(this, label = "Snippet", text = snippet.command, sensitive = false)
    }

    private fun toggleFavorite(snippet: Snippet) {
        // The getAllSnippets() Flow collected in loadSnippets re-emits after the
        // update, refreshing the row's star automatically.
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.database.snippetDao().toggleFavorite(snippet.id)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("SnippetManagerActivity", "Failed to toggle favorite", e)
            }
        }
    }

    /**
     * RecyclerView adapter for snippets
     */
    private class SnippetAdapter(
        private val snippets: List<Snippet>,
        private val onSnippetClick: (Snippet) -> Unit,
        private val onSnippetDelete: (Snippet) -> Unit,
        private val onSnippetUse: (Snippet) -> Unit,
        private val onToggleFavorite: (Snippet) -> Unit
    ) : RecyclerView.Adapter<SnippetAdapter.SnippetViewHolder>() {

        class SnippetViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val nameText: TextView = itemView.findViewById(R.id.text_snippet_name)
            val commandText: TextView = itemView.findViewById(R.id.text_snippet_command)
            val categoryText: TextView = itemView.findViewById(R.id.text_snippet_category)
            val usageText: TextView = itemView.findViewById(R.id.text_usage_count)
            val favoriteIcon: android.widget.ImageView = itemView.findViewById(R.id.icon_favorite)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SnippetViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_snippet, parent, false)
            return SnippetViewHolder(view)
        }

        override fun onBindViewHolder(holder: SnippetViewHolder, position: Int) {
            val snippet = snippets[position]

            holder.nameText.text = snippet.name
            holder.commandText.text = snippet.command
            holder.categoryText.text = snippet.category

            if (snippet.usageCount > 0) {
                holder.usageText.text = holder.usageText.context.resources.getQuantityString(R.plurals.snippet_mgr_usage_count, snippet.usageCount, snippet.usageCount)
                holder.usageText.visibility = View.VISIBLE
            } else {
                holder.usageText.visibility = View.GONE
            }

            // Update favorite icon
            val favoriteIcon = if (snippet.isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            holder.favoriteIcon.setImageResource(favoriteIcon)

            holder.itemView.setOnClickListener {
                onSnippetClick(snippet)
            }

            holder.itemView.setOnLongClickListener {
                onSnippetUse(snippet)
                true
            }

            holder.favoriteIcon.setOnClickListener {
                onToggleFavorite(snippet)
            }
        }

        override fun getItemCount(): Int = snippets.size
    }
}
