package io.github.tabssh.ui.activities

import io.github.tabssh.sync.tombstone.TombstoneRecorder

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.view.ActionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.databinding.ActivityDomainTrackerBinding
import io.github.tabssh.storage.database.entities.Domain
import io.github.tabssh.tracker.DomainCsvImportExport
import io.github.tabssh.tracker.TrackerImportMerge
import io.github.tabssh.utils.RenewalUrgency
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.tabssh.utils.tabSSHApp

/**
 * List screen for the Domain Tracker: tracked domain registrations,
 * expirations, and renewal status, mirroring [VncHostsActivity]'s pattern.
 *
 * Each row shows its details as labelled key/value lines rather than one
 * long string.
 */
class DomainTrackerActivity : TabSSHActivity() {

    private companion object {
        private const val TAG = "DomainTrackerActivity"
        private const val PAYLOAD_SELECTION = "selection"
        private const val PREFS_NAME = "TabSSH"
        private const val PREF_SORT_OPTION = "domain_tracker_sort"
        private const val PREF_FILTER_OPTION = "domain_tracker_filter"

        // "Expiring soon" spans both urgency tiers short of overdue — the
        // 0-13 day CRITICAL band and the 14-27 day WARNING band.
        private val EXPIRING_SOON_TIERS = setOf(RenewalUrgency.CRITICAL, RenewalUrgency.WARNING)
    }

    private enum class SortOption(@StringRes val displayNameRes: Int) {
        NAME_ASC(R.string.domain_tracker_sort_name_asc),
        NAME_DESC(R.string.domain_tracker_sort_name_desc),
        EXPIRATION_ASC(R.string.domain_tracker_sort_expiration_asc),
        EXPIRATION_DESC(R.string.domain_tracker_sort_expiration_desc)
    }

    /**
     * Row subsets offered by the toolbar's filter action. Urgency tiers come
     * from [RenewalUrgency] so the filter and the row accent stripe always
     * agree on what "overdue" and "expiring soon" mean.
     */
    private enum class FilterOption(@StringRes val displayNameRes: Int) {
        ALL(R.string.tracker_filter_all),
        OVERDUE(R.string.tracker_filter_overdue),
        EXPIRING_SOON(R.string.tracker_filter_expiring_soon),
        CANCELED(R.string.tracker_filter_canceled)
    }

    private lateinit var binding: ActivityDomainTrackerBinding
    private lateinit var app: TabSSHApplication
    private lateinit var adapter: DomainAdapter
    private var allDomains: List<Domain> = emptyList()
    // Saved SSH connections that belong to each domain, by domain id (see HostLinkResolver).
    private var sshByDomain: Map<String, List<io.github.tabssh.storage.database.entities.ConnectionProfile>> = emptyMap()
    private var linkConnections: List<io.github.tabssh.storage.database.entities.ConnectionProfile> = emptyList()
    private var linkVpsHosts: List<io.github.tabssh.storage.database.entities.VpsHost> = emptyList()
    private var currentSortOption: SortOption = SortOption.NAME_ASC
    private var currentFilterOption: FilterOption = FilterOption.ALL
    private var actionMode: ActionMode? = null
    private val selectedIds = mutableSetOf<String>()

    private val isAlive: Boolean
        get() = !isFinishing && !isDestroyed

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { importFrom(it) } }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let { exportTo(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = tabSSHApp

        binding = ActivityDomainTrackerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.appBar.toolbar)
        supportActionBar?.setTitle(R.string.nav_item_domain_tracker)

        binding.sectionHeader.textHeaderEmoji.text = getString(R.string.domain_tracker_header_emoji)
        binding.sectionHeader.textHeaderTitle.text = getString(R.string.nav_item_domain_tracker)
        binding.sectionHeader.textHeaderSubtitle.text = getString(R.string.domain_tracker_header_subtitle)

        currentSortOption = loadSortPreference()
        currentFilterOption = loadFilterPreference()

        adapter = DomainAdapter(onLongPress = { domain -> onRowLongPress(domain) })
        binding.recyclerDomains.layoutManager = LinearLayoutManager(this)
        binding.recyclerDomains.adapter = adapter
        (binding.recyclerDomains.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        adapter.setOnItemClickListener { domain -> onRowClick(domain) }
        adapter.setOnRenewalPillClickListener { domain ->
            if (actionMode != null) toggleSelection(domain.id) else maybeShowRenewalConfirm(domain)
        }

        binding.fabAdd.setOnClickListener { launchAddDomain() }
        binding.buttonEmptyAction.setOnClickListener {
            if (currentFilterOption != FilterOption.ALL) {
                currentFilterOption = FilterOption.ALL
                saveFilterPreference(currentFilterOption)
                applyFilterAndSort()
            } else {
                launchAddDomain()
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
            // Record a tombstone for every row this sweep is about to remove,
            // otherwise a peer's stale copy would resurrect it on the next sync.
            val staleIds = app.database.domainDao().getStaleCanceledIds(cutoff)
            app.database.domainDao().deleteStaleCanceled(cutoff)
            staleIds.forEach { id -> TombstoneRecorder.record(app, TombstoneRecorder.DOMAIN, id) }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.database.domainDao().getAll().collect { domains ->
                    allDomains = domains
                    if (selectedIds.retainAll(domains.map { it.id }.toSet())) refreshSelection()
                    recomputeSshLinks()
                    applyFilterAndSort()
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.database.connectionDao().getAllConnections().collect { connections ->
                    linkConnections = connections
                    recomputeSshLinks()
                    adapter.notifyItemRangeChanged(0, adapter.itemCount)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.database.vpsHostDao().getAll().collect { hosts ->
                    linkVpsHosts = hosts
                    recomputeSshLinks()
                    adapter.notifyItemRangeChanged(0, adapter.itemCount)
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_tracker, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_sort -> {
                showSortDialog()
                true
            }
            R.id.action_filter -> {
                showFilterDialog()
                true
            }
            R.id.action_import -> {
                io.github.tabssh.ui.dialogs.ImportExportChooserDialog.showImportSource(
                    this,
                    onFile = { importLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "*/*")) },
                    onPaste = {
                        io.github.tabssh.ui.dialogs.TextImportDialog.show(
                            this, getString(R.string.nav_item_domain_tracker)
                        ) { text -> importText(text) }
                    }
                )
                true
            }
            R.id.action_export -> {
                io.github.tabssh.ui.dialogs.ImportExportChooserDialog.showExportTarget(
                    this,
                    onFile = { exportLauncher.launch("Domain_List.csv") },
                    onText = { showExportText() }
                )
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /** Saved connection id to its host address, for the CSV's Linked host column. */
    private suspend fun hostAddressById(): Map<String, String> =
        app.database.connectionDao().getAllConnectionsList().associate { it.id to it.host }

    private fun recomputeSshLinks() {
        sshByDomain = allDomains.associate { d ->
            d.id to io.github.tabssh.tracker.HostLinkResolver.connectionsForDomain(d, linkConnections, linkVpsHosts, allDomains)
        }
    }

    // ── Filtering and sorting ────────────────────────────────────────────────

    /**
     * Narrow [allDomains] to the current filter, sort the survivors, and pick
     * the matching empty state: "no domains at all" and "no domains match this
     * filter" are different situations and get different copy.
     */
    private fun applyFilterAndSort() {
        val filtered = allDomains.filter { matchesFilter(it) }
        val sorted = when (currentSortOption) {
            SortOption.NAME_ASC -> filtered.sortedBy { it.domainName.lowercase() }
            SortOption.NAME_DESC -> filtered.sortedByDescending { it.domainName.lowercase() }
            SortOption.EXPIRATION_ASC -> filtered.sortedBy { it.expirationDate ?: Long.MAX_VALUE }
            SortOption.EXPIRATION_DESC -> filtered.sortedByDescending { it.expirationDate ?: Long.MIN_VALUE }
        }
        adapter.submitList(sorted)
        updateSummary()
        updateEmptyState(sorted.isEmpty())
    }

    /** Counts across the unfiltered list so the header stays stable while a filter is applied. */
    private fun updateSummary() {
        if (allDomains.isEmpty()) {
            binding.textSummary.visibility = View.GONE
            return
        }
        var overdue = 0
        var expiring = 0
        var canceled = 0
        allDomains.forEach { item ->
            if (item.canceledAt != null) {
                canceled++
            } else {
                when (RenewalUrgency.of(item.expirationDate)) {
                    RenewalUrgency.OVERDUE -> overdue++
                    in EXPIRING_SOON_TIERS -> expiring++
                    else -> Unit
                }
            }
        }
        val parts = mutableListOf(getString(R.string.tracker_summary_total_fmt, allDomains.size))
        if (overdue > 0) parts.add(getString(R.string.tracker_summary_overdue_fmt, overdue))
        if (expiring > 0) parts.add(getString(R.string.tracker_summary_expiring_fmt, expiring))
        if (canceled > 0) parts.add(getString(R.string.tracker_summary_canceled_fmt, canceled))
        binding.textSummary.text = parts.joinToString(getString(R.string.tracker_summary_separator))
        binding.textSummary.visibility = View.VISIBLE
    }

    private fun matchesFilter(domain: Domain): Boolean {
        val canceled = domain.canceledAt != null
        return when (currentFilterOption) {
            FilterOption.ALL -> true
            FilterOption.CANCELED -> canceled
            FilterOption.OVERDUE -> !canceled && RenewalUrgency.of(domain.expirationDate) == RenewalUrgency.OVERDUE
            FilterOption.EXPIRING_SOON -> !canceled && RenewalUrgency.of(domain.expirationDate) in EXPIRING_SOON_TIERS
        }
    }

    private fun updateEmptyState(listIsEmpty: Boolean) {
        if (!listIsEmpty) {
            binding.emptyState.visibility = View.GONE
            binding.recyclerDomains.visibility = View.VISIBLE
            return
        }
        val filterHidEverything = allDomains.isNotEmpty()
        binding.textEmptyTitle.setText(
            if (filterHidEverything) R.string.tracker_filter_empty_title else R.string.domain_tracker_empty_title
        )
        binding.textEmptySubtitle.setText(
            if (filterHidEverything) R.string.tracker_filter_empty_subtitle else R.string.domain_tracker_empty_subtitle
        )
        binding.buttonEmptyAction.setText(
            if (filterHidEverything) R.string.tracker_filter_clear else R.string.domain_edit_title_new
        )
        binding.recyclerDomains.visibility = View.GONE
        binding.emptyState.visibility = View.VISIBLE
    }

    private fun showFilterDialog() {
        val options = FilterOption.values()
        val labels = options.map { getString(it.displayNameRes) }.toTypedArray()
        val checkedIndex = options.indexOf(currentFilterOption)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tracker_filter_dialog_title)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                currentFilterOption = options[which]
                saveFilterPreference(currentFilterOption)
                applyFilterAndSort()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun saveFilterPreference(option: FilterOption) {
        io.github.tabssh.storage.preferences.NamedPreferences.open(this, PREFS_NAME).edit()
            .putString(PREF_FILTER_OPTION, option.name)
            .apply()
    }

    private fun loadFilterPreference(): FilterOption {
        val stored = io.github.tabssh.storage.preferences.NamedPreferences.open(this, PREFS_NAME).getString(PREF_FILTER_OPTION, null)
            ?: return FilterOption.ALL
        return try {
            FilterOption.valueOf(stored)
        } catch (e: IllegalArgumentException) {
            FilterOption.ALL
        }
    }

    private fun showSortDialog() {
        val options = SortOption.values()
        val labels = options.map { getString(it.displayNameRes) }.toTypedArray()
        val checkedIndex = options.indexOf(currentSortOption)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.connections_sort_dialog_title)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                currentSortOption = options[which]
                saveSortPreference(currentSortOption)
                applyFilterAndSort()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun saveSortPreference(option: SortOption) {
        io.github.tabssh.storage.preferences.NamedPreferences.open(this, PREFS_NAME).edit()
            .putString(PREF_SORT_OPTION, option.name)
            .apply()
    }

    private fun loadSortPreference(): SortOption {
        val stored = io.github.tabssh.storage.preferences.NamedPreferences.open(this, PREFS_NAME).getString(PREF_SORT_OPTION, null)
            ?: return SortOption.NAME_ASC
        return try {
            SortOption.valueOf(stored)
        } catch (e: IllegalArgumentException) {
            SortOption.NAME_ASC
        }
    }

    // ── Navigation helpers ────────────────────────────────────────────────────

    private fun launchAddDomain() {
        startActivity(Intent(this, DomainEditActivity::class.java))
    }

    private fun launchEditDomain(domain: Domain) {
        startActivity(
            Intent(this, DomainEditActivity::class.java).apply {
                putExtra(DomainEditActivity.EXTRA_DOMAIN_ID, domain.id)
            }
        )
    }

    // ── Overdue-renewal confirmation ────────────────────────────────────────

    /** Overdue and canceled domains prompt (renewed / canceled) — tapping the pill on any other row is a no-op. */
    private fun maybeShowRenewalConfirm(domain: Domain) {
        val canceled = domain.canceledAt != null
        if (!canceled && RenewalUrgency.of(domain.expirationDate) != RenewalUrgency.OVERDUE) return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.renewal_confirm_title)
            .setMessage(getString(if (canceled) R.string.renewal_restore_message_fmt else R.string.renewal_confirm_message_fmt, domain.domainName))
            .setPositiveButton(R.string.renewal_confirm_yes) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = app.database.domainDao()
                        // Domains have no billing-cycle field to project from —
                        // default to rolling the expiration forward exactly one
                        // year from where it actually stood, mirroring the VPS
                        // side's "advance from the real due date, not now" rule.
                        val nextDate = RenewalUrgency.renewedDate(domain.expirationDate, null)
                        dao.update(domain.copy(expirationDate = nextDate ?: domain.expirationDate, canceledAt = null, lastReminderSentAt = null, modifiedAt = System.currentTimeMillis()))
                    }
                    if (!isAlive) return@launch
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.renewal_confirm_marked_renewed_fmt, domain.domainName), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.renewal_confirm_no) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val now = System.currentTimeMillis()
                        app.database.domainDao().update(domain.copy(canceledAt = now, modifiedAt = now))
                    }
                    if (!isAlive) return@launch
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.renewal_confirm_marked_canceled_fmt, domain.domainName), Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    // ── Import / Export (SAF) ────────────────────────────────────────────────

    private fun importFrom(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use {
                        io.github.tabssh.utils.BoundedTextReader.readUtf8(
                            it,
                            io.github.tabssh.utils.BoundedTextReader.MAX_TEXT_IMPORT_BYTES
                        )
                    }
                } catch (e: Exception) {
                    Logger.e(TAG, "Domain CSV read failed", e)
                    null
                }
            } ?: return@launch
            importText(text)
        }
    }

    /** Parse [text] (from a file or pasted directly) and merge into the database by domain name. */
    private fun importText(text: String) {
        lifecycleScope.launch {
            try {
                val result = DomainCsvImportExport.parse(text)
                if (result.domains.isEmpty()) {
                    for (warning in result.warnings) Logger.w(TAG, "CSV import: $warning")
                    if (!isAlive) return@launch
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.domain_tracker_import_empty), Toast.LENGTH_LONG).show()
                    return@launch
                }
                val outcome = withContext(Dispatchers.IO) {
                    val dao = app.database.domainDao()
                    val (linkedDomains, hostWarnings) = DomainCsvImportExport.applyHostRefs(
                        result.domains, result.hostRefs, app.database.connectionDao().getAllConnectionsList()
                    )
                    for (warning in hostWarnings) Logger.w(TAG, "CSV import: $warning")
                    val merged = TrackerImportMerge.mergeDomains(linkedDomains, dao.getAllList())
                    dao.insertAll(merged.rows)
                    merged
                }
                val added = outcome.added
                val updated = outcome.updated
                for (warning in result.warnings) Logger.w(TAG, "CSV import: $warning")
                if (!isAlive) return@launch
                Toast.makeText(this@DomainTrackerActivity, getString(R.string.domain_tracker_import_success_fmt, added, updated), Toast.LENGTH_LONG).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Domain CSV import failed", e)
                if (!isAlive) return@launch
                Toast.makeText(this@DomainTrackerActivity, getString(R.string.import_qr_import_failed_fmt, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportTo(uri: Uri) {
        lifecycleScope.launch {
            try {
                var isEmpty = false
                withContext(Dispatchers.IO) {
                    val domains = app.database.domainDao().getAllList()
                    isEmpty = domains.isEmpty()
                    val csv = DomainCsvImportExport.export(domains, hostAddressById())
                    contentResolver.openOutputStream(uri)?.use { out -> out.write(csv.toByteArray()) }
                }
                if (!isAlive) return@launch
                if (isEmpty) {
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.domain_tracker_export_empty), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.domain_tracker_export_success), Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Domain CSV export failed", e)
                if (!isAlive) return@launch
                Toast.makeText(this@DomainTrackerActivity, getString(R.string.identity_export_failed_fmt, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Build the CSV export and show it as a themed, copyable text block instead of a file. */
    private fun showExportText() {
        lifecycleScope.launch {
            try {
                val csv = withContext(Dispatchers.IO) {
                    DomainCsvImportExport.export(app.database.domainDao().getAllList(), hostAddressById())
                }
                if (!isAlive) return@launch
                io.github.tabssh.ui.dialogs.TextExportDialog.show(
                    this@DomainTrackerActivity, getString(R.string.nav_item_domain_tracker), csv
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Domain CSV export (text) failed", e)
                if (!isAlive) return@launch
                Toast.makeText(this@DomainTrackerActivity, getString(R.string.identity_export_failed_fmt, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ── Multi-select (renew / cancel / delete) ───────────────────────────────

    private fun onRowClick(item: Domain) {
        if (actionMode != null) toggleSelection(item.id) else launchEditDomain(item)
    }

    private fun onRowLongPress(item: Domain) {
        if (actionMode == null) {
            actionMode = startSupportActionMode(selectionCallback)
        }
        toggleSelection(item.id)
    }

    private fun toggleSelection(id: String) {
        if (!selectedIds.add(id)) selectedIds.remove(id)
        refreshSelection()
    }

    private fun refreshSelection() {
        if (selectedIds.isEmpty()) {
            actionMode?.finish()
        } else {
            actionMode?.title = getString(R.string.tracker_selected_count_fmt, selectedIds.size)
        }
        adapter.notifyItemRangeChanged(0, adapter.itemCount, PAYLOAD_SELECTION)
    }

    private val selectionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.menu_tracker_selection, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                R.id.action_select_all -> {
                    selectedIds.addAll(adapter.currentList.map { it.id })
                    refreshSelection()
                }
                R.id.action_renew -> renewSelected()
                R.id.action_cancel_service -> confirmCancelSelected()
                R.id.action_delete -> confirmDeleteSelected()
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            selectedIds.clear()
            adapter.notifyItemRangeChanged(0, adapter.itemCount, PAYLOAD_SELECTION)
        }
    }

    private fun selectedItems(): List<Domain> = allDomains.filter { it.id in selectedIds }

    private fun renewSelected() {
        val items = selectedItems()
        lifecycleScope.launch {
            var skipped = 0
            withContext(Dispatchers.IO) {
                val dao = app.database.domainDao()
                val now = System.currentTimeMillis()
                items.forEach { item ->
                    val next = RenewalUrgency.renewedDate(item.expirationDate, null, now)
                    if (next == null) {
                        skipped++
                    } else {
                        dao.update(item.copy(expirationDate = next, canceledAt = null, lastReminderSentAt = null, modifiedAt = now))
                    }
                }
            }
            actionMode?.finish()
            if (!isAlive) return@launch
            val renewed = items.size - skipped
            Toast.makeText(
                this@DomainTrackerActivity,
                if (skipped == 0) getString(R.string.tracker_bulk_renewed_fmt, renewed)
                else getString(R.string.tracker_bulk_renewed_skipped_fmt, renewed, skipped),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun confirmCancelSelected() {
        val items = selectedItems().filter { it.canceledAt == null }
        if (items.isEmpty()) {
            actionMode?.finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.tracker_bulk_cancel_title_fmt, items.size))
            .setMessage(R.string.tracker_bulk_cancel_message)
            .setPositiveButton(R.string.tracker_action_cancel_service) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = app.database.domainDao()
                        val now = System.currentTimeMillis()
                        items.forEach { dao.update(it.copy(canceledAt = now, modifiedAt = now)) }
                    }
                    actionMode?.finish()
                    if (!isAlive) return@launch
                    Toast.makeText(this@DomainTrackerActivity, getString(R.string.tracker_bulk_canceled_fmt, items.size), Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteSelected() {
        val items = selectedItems()
        if (items.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.tracker_bulk_delete_title_fmt, items.size))
            .setMessage(R.string.tracker_bulk_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            items.forEach {
                                app.database.domainDao().deleteById(it.id)
                                TombstoneRecorder.record(app, TombstoneRecorder.DOMAIN, it.id)
                            }
                        }
                        actionMode?.finish()
                        if (!isAlive) return@launch
                        Toast.makeText(this@DomainTrackerActivity, getString(R.string.tracker_bulk_deleted_fmt, items.size), Toast.LENGTH_SHORT).show()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e(TAG, "Bulk delete failed", e)
                        if (!isAlive) return@launch
                        Toast.makeText(this@DomainTrackerActivity, getString(R.string.domain_delete_failed_fmt, e.message), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ── RecyclerView adapter ─────────────────────────────────────────────────

    private inner class DomainAdapter(
        private val onLongPress: (Domain) -> Unit
    ) : ListAdapter<Domain, DomainAdapter.ViewHolder>(DomainDiff) {

        private var onClick: ((Domain) -> Unit)? = null
        fun setOnItemClickListener(listener: (Domain) -> Unit) { onClick = listener }

        private var onRenewalPillClick: ((Domain) -> Unit)? = null
        fun setOnRenewalPillClickListener(listener: (Domain) -> Unit) { onRenewalPillClick = listener }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.text_domain_name)
            val renewalPill: TextView = view.findViewById(R.id.text_domain_renewal_pill)
            val detail: ViewGroup = view.findViewById(R.id.container_domain_detail)
            val content: View = view.findViewById(R.id.container_domain_content)
            val selectedIcon: View = view.findViewById(R.id.icon_domain_selected)
            val statusAccent: View = view.findViewById(R.id.view_domain_status_accent)
        }

        private fun addDetailRow(container: android.view.ViewGroup, @StringRes labelRes: Int, value: String?) {
            if (value.isNullOrBlank()) return
            val row = LayoutInflater.from(container.context)
                .inflate(R.layout.item_tracker_detail_row, container, false)
            row.findViewById<TextView>(R.id.text_detail_label).setText(labelRes)
            row.findViewById<TextView>(R.id.text_detail_value).text = value
            container.addView(row)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_domain, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val domain = getItem(position)
            holder.title.text = domain.domainName
            val expiration = domain.expirationDate?.let { android.text.format.DateFormat.getMediumDateFormat(this@DomainTrackerActivity).format(it) }
                ?: getString(R.string.domain_edit_expiration_unset)

            // A domain awaiting deletion in the 30-day cancellation grace
            // window overrides the urgency pill entirely — its underlying
            // date is no longer meaningful once canceled is confirmed.
            val urgency = if (domain.canceledAt != null) RenewalUrgency.UNKNOWN else RenewalUrgency.of(domain.expirationDate)
            holder.renewalPill.text = if (domain.canceledAt != null) {
                getString(R.string.renewal_pill_canceled)
            } else {
                RenewalUrgency.pillText(this@DomainTrackerActivity, domain.expirationDate)
            }
            val pillBackground = androidx.core.content.ContextCompat.getColor(this@DomainTrackerActivity, urgency.containerColorAttrRes)
            val pillTextColor = androidx.core.content.ContextCompat.getColor(this@DomainTrackerActivity, urgency.colorAttrRes)
            (holder.renewalPill.background.mutate() as android.graphics.drawable.GradientDrawable).setColor(pillBackground)
            holder.renewalPill.setTextColor(pillTextColor)
            holder.renewalPill.setOnClickListener { onRenewalPillClick?.invoke(domain) }

            // Leading accent stripe, tinted from the same urgency tier as the
            // pill so renewal status is readable without parsing the label.
            holder.statusAccent.setBackgroundColor(pillTextColor)

            holder.detail.removeAllViews()
            addDetailRow(holder.detail, R.string.domain_tracker_col_expires, expiration)
            addDetailRow(holder.detail, R.string.domain_edit_switch_auto_renew, domain.autoRenew)
            addDetailRow(holder.detail, R.string.domain_tracker_col_status, domain.statusAtRegistrar)
            addDetailRow(holder.detail, R.string.domain_tracker_col_privacy, domain.privacyProtection)
            io.github.tabssh.ui.utils.TrackerSshLinks.addRow(holder.detail, sshByDomain[domain.id].orEmpty())
            holder.detail.visibility = if (holder.detail.childCount == 0) View.GONE else View.VISIBLE

            // Selected rows get a leading check, the primary stroke, and a
            // state description so TalkBack announces selection, not just colour.
            val selected = domain.id in selectedIds
            holder.selectedIcon.visibility = if (selected) View.VISIBLE else View.GONE
            androidx.core.view.ViewCompat.setStateDescription(
                holder.itemView,
                getString(if (selected) R.string.tracker_row_selected else R.string.tracker_row_not_selected)
            )
            // Canceled rows are dimmed and struck through: they are only waiting out the 30-day grace window.
            val canceled = domain.canceledAt != null
            holder.content.alpha = if (canceled) 0.6f else 1f
            holder.title.paintFlags = if (canceled) {
                holder.title.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                holder.title.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            val pillActionable = actionMode == null && (canceled || urgency == RenewalUrgency.OVERDUE)
            holder.renewalPill.isClickable = pillActionable
            holder.renewalPill.importantForAccessibility = if (pillActionable) {
                View.IMPORTANT_FOR_ACCESSIBILITY_YES
            } else {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (pillActionable) holder.renewalPill.contentDescription =
                holder.renewalPill.text.toString() + ", " + getString(R.string.tracker_row_renewal_action_description)
            else holder.renewalPill.contentDescription = null

            (holder.itemView as com.google.android.material.card.MaterialCardView).apply {
                strokeWidth = if (selected) resources.getDimensionPixelSize(R.dimen.space_xs) else 0
                strokeColor = com.google.android.material.color.MaterialColors.getColor(
                    this, androidx.appcompat.R.attr.colorPrimary
                )
            }
            val clickListener = View.OnClickListener { onClick?.invoke(domain) }
            val longClickListener = View.OnLongClickListener {
                onLongPress(domain)
                true
            }
            holder.itemView.setOnClickListener(clickListener)
            holder.itemView.setOnLongClickListener(longClickListener)
        }
    }

    private object DomainDiff : DiffUtil.ItemCallback<Domain>() {
        override fun areItemsTheSame(old: Domain, new: Domain) = old.id == new.id
        override fun areContentsTheSame(old: Domain, new: Domain) = old == new
    }
}
