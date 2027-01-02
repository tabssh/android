package io.github.tabssh.ui.activities

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.NetworkRoute
import io.github.tabssh.storage.database.entities.PortForward
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.ui.adapters.NetworkRouteAdapter
import io.github.tabssh.ui.adapters.PortForwardAdapter
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified "Routing & Forwarding" hub.
 *
 * Two sections stacked in one scroll view: reusable [NetworkRoute] definitions
 * (proxies and SSH jump hosts, plus the global default route selector) above
 * the saved [PortForward] rules. Both lists observe the database as Flows and
 * expose add / edit / delete.
 */
class PortForwardingActivity : TabSSHActivity() {

    private val app: TabSSHApplication
        get() = tabSSHApp

    // Routes section
    private lateinit var recyclerRoutes: RecyclerView
    private lateinit var emptyRoutes: View
    private lateinit var routeAdapter: NetworkRouteAdapter
    private lateinit var cardDefaultRoute: MaterialCardView
    private lateinit var textDefaultRouteValue: TextView
    private lateinit var textDefaultRouteState: TextView
    private lateinit var buttonResetDefaultRoute: com.google.android.material.button.MaterialButton
    private lateinit var btnAddRoute: MaterialButton

    // Forwards section
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: View
    private lateinit var btnAddForward: MaterialButton
    private lateinit var adapter: PortForwardAdapter

    // Latest route list, kept so the default-route label and chooser can resolve
    // an id to its name without another DB round trip.
    private var currentRoutes: List<NetworkRoute> = emptyList()

    // Optional: when launched from a terminal tab, a new forward defaults to
    // that saved connection.
    private var prefillConnectionId: String? = null

    private val routeEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // The route list Flow refreshes the UI automatically; nothing to do
            // here beyond letting the observer re-render.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_port_forwarding)

        prefillConnectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)

        setupToolbar()
        setupRoutesSection()
        setupForwardsSection()
        setupFab()
        observeRoutes()
        observeForwards()
    }

    private fun setupToolbar() {
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            title = getString(R.string.port_forwarding_title)
        }
    }

    // -------------------------------------------------------------------------
    // Network Routes
    // -------------------------------------------------------------------------

    private fun setupRoutesSection() {
        recyclerRoutes = findViewById(R.id.recycler_routes)
        emptyRoutes = findViewById(R.id.empty_routes)
        cardDefaultRoute = findViewById(R.id.card_default_route)
        textDefaultRouteValue = findViewById(R.id.text_default_route_value)
        textDefaultRouteState = findViewById(R.id.text_default_route_state)
        buttonResetDefaultRoute = findViewById(R.id.button_reset_default_route)
        btnAddRoute = findViewById(R.id.btn_add_route)

        recyclerRoutes.layoutManager = LinearLayoutManager(this)
        recyclerRoutes.isNestedScrollingEnabled = false
        routeAdapter = NetworkRouteAdapter(
            onEdit = { openRouteEditor(it.id) },
            onDelete = { confirmDeleteRoute(it) },
            onToggleEnabled = { route, enabled -> setRouteEnabled(route, enabled) },
            onTorInfo = { showTorInfo() }
        )
        recyclerRoutes.adapter = routeAdapter

        btnAddRoute.setOnClickListener { openRouteEditor(null) }
        cardDefaultRoute.setOnClickListener { chooseDefaultRoute() }
        buttonResetDefaultRoute.setOnClickListener {
            app.preferencesManager.resetToDefault("net.default_route")
            renderDefaultRoute()
        }
    }

    /** What the built-in Tor is, its live state, and a check that starts it briefly to prove it works. */
    private fun showTorInfo() {
        val tor = io.github.tabssh.protocols.tor.TorManager.getInstance(this)
        val state = when (val st = tor.status.value) {
            is io.github.tabssh.protocols.tor.TorStatus.Connected -> getString(R.string.route_tor_status_connected)
            is io.github.tabssh.protocols.tor.TorStatus.Starting -> getString(R.string.route_tor_status_starting)
            is io.github.tabssh.protocols.tor.TorStatus.Bootstrapping -> getString(R.string.route_tor_status_bootstrapping, st.percent)
            is io.github.tabssh.protocols.tor.TorStatus.Failed -> getString(R.string.route_tor_status_failed, getString(R.string.error_mapper_generic))
            else -> getString(R.string.route_tor_status_stopped)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.route_type_tor)
            .setMessage(getString(R.string.route_tor_info_message, state))
            .setPositiveButton(R.string.route_tor_test_button, null)
            .setNegativeButton(R.string.close, null)
            .show()
        // The check button is wired after show() so a tap does not dismiss the dialog: the result is
        // shown inside it, an error stays until the user closes it, and success closes it by itself.
        val checkButton = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
        checkButton.setOnClickListener {
            checkButton.isEnabled = false
            dialog.setMessage(getString(R.string.route_tor_checking))
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { tor.checkStatus() } }
                if (!dialog.isShowing) return@launch
                val error = result.exceptionOrNull()
                if (error == null) {
                    dialog.setMessage(getString(R.string.route_tor_check_success))
                    delay(TOR_CHECK_SUCCESS_CLOSE_MS)
                    if (dialog.isShowing) dialog.dismiss()
                } else {
                    val reason = getString(R.string.error_mapper_generic)
                    dialog.setMessage(getString(R.string.route_tor_check_failed, reason))
                    checkButton.isEnabled = true
                }
            }
        }
    }

    private fun observeRoutes() {
        lifecycleScope.launch {
            // Tor is part of the app: make sure its entry exists before the list is first shown.
            withContext(Dispatchers.IO) {
                io.github.tabssh.protocols.tor.BuiltInTorRoute.ensure(this@PortForwardingActivity, app.database)
            }
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.database.networkRouteDao().getAll().collectLatest { routes ->
                    val bundledTorAvailable =
                        io.github.tabssh.protocols.tor.TorNativeClient.isAvailable(this@PortForwardingActivity)
                    currentRoutes = routes.filter { !it.builtInTor || bundledTorAvailable }
                    routeAdapter.submitList(currentRoutes)
                    emptyRoutes.visibility = if (currentRoutes.isEmpty()) View.VISIBLE else View.GONE
                    recyclerRoutes.visibility = if (currentRoutes.isEmpty()) View.GONE else View.VISIBLE
                    renderDefaultRoute()
                }
            }
        }
    }

    private fun renderDefaultRoute() {
        val defaultId = app.preferencesManager.getDefaultRouteId()
        val name = defaultId
            ?.let { id -> currentRoutes.firstOrNull { it.id == id }?.name }
        textDefaultRouteValue.text = name ?: getString(R.string.route_default_direct)
        val isCustom = app.preferencesManager.isUserOverride("net.default_route")
        textDefaultRouteState.setText(
            if (isCustom) {
                R.string.settings_preference_state_custom
            } else {
                R.string.settings_preference_state_default
            }
        )
        buttonResetDefaultRoute.visibility = if (isCustom) View.VISIBLE else View.GONE
    }

    private fun chooseDefaultRoute() {
        // Snapshot the routes shown in the dialog — the Flow in observeRoutes
        // can replace currentRoutes while the dialog is open, so the click must
        // resolve against the exact list the labels were built from.
        val shownRoutes = currentRoutes.toList()
        // Index 0 is the "direct / no default" choice; the rest map to routes.
        val labels = mutableListOf(getString(R.string.route_default_direct))
        labels += shownRoutes.map { it.name }

        val currentId = app.preferencesManager.getDefaultRouteId()
        val checked = if (currentId == null) {
            0
        } else {
            shownRoutes.indexOfFirst { it.id == currentId }.let { if (it >= 0) it + 1 else 0 }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.route_default_choose_title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                val newId = if (which == 0) null else shownRoutes.getOrNull(which - 1)?.id
                if (which != 0 && newId == null) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                app.preferencesManager.setDefaultRouteId(newId)
                renderDefaultRoute()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setRouteEnabled(route: NetworkRoute, enabled: Boolean) {
        if (route.builtInTor && io.github.tabssh.protocols.tor.TorNativeClient.isAvailable(this)) return
        if (route.enabled == enabled) return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                app.database.networkRouteDao().update(
                    route.copy(enabled = enabled, modifiedAt = System.currentTimeMillis())
                )
            }
        }
    }

    private fun confirmDeleteRoute(route: NetworkRoute) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.route_delete_title)
            .setMessage(getString(R.string.route_delete_message, routeName(route)))
            .setPositiveButton(R.string.delete) { _, _ -> deleteRoute(route) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun deleteRoute(route: NetworkRoute) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                app.database.networkRouteDao().delete(route)
                TombstoneRecorder.record(
                    this@PortForwardingActivity,
                    TombstoneRecorder.NETWORK_ROUTE,
                    route.id
                )
                // If it was the global default, clear the dangling reference.
                if (app.preferencesManager.getDefaultRouteId() == route.id) {
                    app.preferencesManager.setDefaultRouteId(null)
                }
            }
            renderDefaultRoute()
        }
    }

    private fun openRouteEditor(routeId: String?) {
        val intent = Intent(this, NetworkRouteEditActivity::class.java)
        if (routeId != null) {
            intent.putExtra(NetworkRouteEditActivity.EXTRA_ROUTE_ID, routeId)
        }
        routeEditorLauncher.launch(intent)
    }

    private fun routeName(route: NetworkRoute): String = route.name.ifBlank { route.getSummary() }

    // -------------------------------------------------------------------------
    // Port Forwards
    // -------------------------------------------------------------------------

    private fun setupForwardsSection() {
        recyclerView = findViewById(R.id.recycler_forwards)
        emptyState = findViewById(R.id.empty_state)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.isNestedScrollingEnabled = false

        adapter = PortForwardAdapter(
            onToggle = { toggle(it) },
            onEdit = { openEditor(it.id) },
            onDelete = { confirmDelete(it) }
        )
        recyclerView.adapter = adapter
    }

    private fun setupFab() {
        btnAddForward = findViewById(R.id.btn_add_forward)
        btnAddForward.setOnClickListener { openEditor(null) }
    }

    /**
     * Observe the saved rules and, on every emission, refresh the running-state
     * overlay and the saved-connection name map so rows render fully.
     *
     * Combined with [PortForwardCoordinator.runningIds] rather than
     * recomputing the running set only from the DAO Flow's own emissions: a
     * tunnel that ends on its own (SSH session drop, remote refusing the
     * forward) updates that StateFlow without any DB write happening, so
     * without this combine() the row would keep showing "running" until some
     * unrelated edit touched the table.
     */
    private fun observeForwards() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    app.database.portForwardDao().getAll(),
                    app.portForwardCoordinator.runningIds
                ) { forwards, runningIds -> forwards to runningIds }
                    .collectLatest { (forwards, runningIds) ->
                        val names = withContext(Dispatchers.IO) {
                            app.database.connectionDao().getAllConnectionsList()
                                .associate { it.id to it.getDisplayName() }
                        }
                        adapter.setConnectionNames(names)
                        adapter.submitList(forwards)
                        adapter.setRunningIds(
                            forwards.asSequence().map { it.id }.filter { it in runningIds }.toSet()
                        )
                        renderEmptyState(forwards.isEmpty())
                    }
            }
        }
    }

    private fun renderEmptyState(isEmpty: Boolean) {
        emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    /**
     * Start a stopped forward or stop a running one. All coordinator calls are
     * suspend and run off the main thread; results surface as a Snackbar.
     */
    private fun toggle(pf: PortForward) {
        lifecycleScope.launch {
            if (app.portForwardCoordinator.isRunning(pf.id)) {
                app.portForwardCoordinator.stop(pf.id)
                showMessage(getString(R.string.port_forward_stopped, displayName(pf)))
            } else {
                val result = app.portForwardCoordinator.start(pf)
                result.onSuccess {
                    showMessage(getString(R.string.port_forward_started, displayName(pf)))
                }.onFailure { error ->
                    Logger.w("PortForwardingActivity", "Start failed: ${error.message}")
                    showMessage(
                        getString(
                            R.string.port_forward_start_failed,
                            error.message ?: getString(R.string.port_forward_status_stopped)
                        )
                    )
                }
            }
            // Reflect the new running state on the toggled row.
            adapter.setRunningIds(currentRunningIds())
        }
    }

    private fun currentRunningIds(): Set<String> = adapter.currentList.asSequence()
        .map { it.id }
        .filter { app.portForwardCoordinator.isRunning(it) }
        .toSet()

    private fun confirmDelete(pf: PortForward) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.port_forward_delete_title)
            .setMessage(getString(R.string.port_forward_delete_message, displayName(pf)))
            .setPositiveButton(R.string.delete) { _, _ -> delete(pf) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun delete(pf: PortForward) {
        lifecycleScope.launch {
            // Stop any live tunnel first so we don't leak the session.
            if (app.portForwardCoordinator.isRunning(pf.id)) {
                app.portForwardCoordinator.stop(pf.id)
            }
            withContext(Dispatchers.IO) {
                app.database.portForwardDao().delete(pf)
                TombstoneRecorder.record(
                    this@PortForwardingActivity,
                    TombstoneRecorder.PORT_FORWARD,
                    pf.id
                )
            }
        }
    }

    private fun openEditor(forwardId: String?) {
        val intent = Intent(this, PortForwardEditActivity::class.java)
        if (forwardId != null) {
            intent.putExtra(PortForwardEditActivity.EXTRA_FORWARD_ID, forwardId)
        } else if (prefillConnectionId != null) {
            intent.putExtra(PortForwardEditActivity.EXTRA_PREFILL_CONNECTION_ID, prefillConnectionId)
        }
        startActivity(intent)
    }

    private fun displayName(pf: PortForward): String = pf.name.ifBlank { pf.getSummary() }

    private fun showMessage(message: String) {
        Snackbar.make(recyclerView, message, Snackbar.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_CONNECTION_ID = "connection_id"
        private const val TOR_CHECK_SUCCESS_CLOSE_MS = 1500L
    }
}
