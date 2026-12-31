package io.github.tabssh.ui.fragments

import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.withTransaction
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.ui.activities.HypervisorEditActivity
import io.github.tabssh.ui.activities.LibvirtManagerActivity
import io.github.tabssh.ui.activities.ProxmoxManagerActivity
import io.github.tabssh.ui.activities.VMwareManagerActivity
import io.github.tabssh.ui.activities.XCPngManagerActivity
import io.github.tabssh.ui.adapters.HypervisorAdapter
import io.github.tabssh.ui.utils.ContainerText
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface HypervisorsUiState {
    data class Loading(val preserveResults: Boolean = false) : HypervisorsUiState
    data object Empty : HypervisorsUiState
    data class Success(val profiles: List<HypervisorProfile>) : HypervisorsUiState
    data class Error(val message: String) : HypervisorsUiState
}

/** Renders the real hypervisor screen states so their view behavior can be tested directly. */
internal class HypervisorsUiRenderer(
    private val recyclerView: RecyclerView,
    private val emptyState: View,
    private val errorState: View,
    private val textError: TextView,
    private val progressBar: View,
    private val fabAdd: View,
    private val buttonAddFirst: View,
    private val buttonRetry: View,
    private val adapter: HypervisorAdapter
) {
    fun render(state: HypervisorsUiState) {
        when (state) {
            is HypervisorsUiState.Loading -> {
                progressBar.visibility = View.VISIBLE
                emptyState.visibility = View.GONE
                errorState.visibility = View.GONE
                if (!state.preserveResults) {
                    recyclerView.visibility = View.GONE
                    fabAdd.visibility = View.GONE
                }
            }

            HypervisorsUiState.Empty -> {
                adapter.updateList(emptyList())
                progressBar.visibility = View.GONE
                recyclerView.visibility = View.GONE
                emptyState.visibility = View.VISIBLE
                errorState.visibility = View.GONE
                fabAdd.visibility = View.GONE
            }

            is HypervisorsUiState.Success -> {
                adapter.updateList(state.profiles)
                progressBar.visibility = View.GONE
                recyclerView.visibility = View.VISIBLE
                emptyState.visibility = View.GONE
                errorState.visibility = View.GONE
                fabAdd.visibility = View.VISIBLE
            }

            is HypervisorsUiState.Error -> {
                progressBar.visibility = View.GONE
                recyclerView.visibility = View.GONE
                emptyState.visibility = View.GONE
                errorState.visibility = View.VISIBLE
                fabAdd.visibility = View.VISIBLE
                textError.text = state.message
            }
        }
        buttonAddFirst.isEnabled = state == HypervisorsUiState.Empty
        buttonRetry.isEnabled = state is HypervisorsUiState.Error
    }
}

/** Reachability probe budget for a single hypervisor endpoint. */
private const val PROBE_TIMEOUT_MS = 5_000

/**
 * Fragment for Hypervisor Management (Phase 3)
 * Manages Proxmox, VMware, and XCP-ng connections
 */
class HypervisorsFragment : Fragment() {

    private lateinit var app: TabSSHApplication
    private lateinit var toolbar: MaterialToolbar
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var errorState: LinearLayout
    private lateinit var textError: android.widget.TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var fabAdd: FloatingActionButton
    private lateinit var buttonAddFirst: Button
    private lateinit var buttonRetry: Button

    private lateinit var adapter: HypervisorAdapter
    private lateinit var stateRenderer: HypervisorsUiRenderer
    private var probeInFlight = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_hypervisors, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        app = tabSSHApp

        setupViews(view)
        setupToolbar()
        setupRecyclerView()
        setupClickListeners()
        loadHypervisors()
    }

    private fun setupViews(view: View) {
        toolbar = view.findViewById(R.id.toolbar)
        recyclerView = view.findViewById(R.id.recycler_hypervisors)
        emptyState = view.findViewById(R.id.empty_state)
        errorState = view.findViewById(R.id.error_state)
        textError = view.findViewById(R.id.text_error)
        progressBar = view.findViewById(R.id.progress_bar)
        fabAdd = view.findViewById(R.id.fab_add)
        buttonAddFirst = view.findViewById(R.id.button_add_first)

        buttonRetry = view.findViewById(R.id.button_retry)
        buttonRetry.setOnClickListener { loadHypervisors() }
    }

    private fun setupToolbar() {
        toolbar.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.menu_hypervisors, menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                    R.id.action_refresh -> {
                        loadHypervisors()
                        true
                    }

                    else -> false
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )
    }

    private fun setupRecyclerView() {
        adapter = HypervisorAdapter()
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = adapter
        stateRenderer = HypervisorsUiRenderer(
            recyclerView,
            emptyState,
            errorState,
            textError,
            progressBar,
            fabAdd,
            buttonAddFirst,
            buttonRetry,
            adapter
        )

        adapter.setOnItemClickListener { hypervisor ->
            openHypervisorManager(hypervisor)
        }

        adapter.setOnItemLongClickListener { hypervisor ->
            showHypervisorMenu(hypervisor)
        }
    }

    private fun setupClickListeners() {
        fabAdd.setOnClickListener {
            openHypervisorEdit(null)
        }

        buttonAddFirst.setOnClickListener {
            openHypervisorEdit(null)
        }
    }

    private fun loadHypervisors() {
        stateRenderer.render(HypervisorsUiState.Loading(preserveResults = adapter.itemCount > 0))

        // viewLifecycleOwner: collect touches recyclerView/emptyState/progressBar
        // (view fields). Using lifecycleScope kept the Flow live after
        // onDestroyView, NPE-ing the next emission.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                app.database.hypervisorDao().getAllHypervisors().collect { list ->
                    // Check if fragment is still attached before updating UI
                    if (!isAdded) return@collect

                    stateRenderer.render(
                        if (list.isEmpty()) HypervisorsUiState.Empty else HypervisorsUiState.Success(list)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Check if fragment is still attached before showing feedback
                if (!isAdded) return@launch

                val message = getString(
                    R.string.hypervisor_load_failed_fmt,
                    getString(R.string.error_mapper_generic)
                )
                com.google.android.material.snackbar.Snackbar.make(requireView(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()

                // Distinct from the empty state — a failed load is not the
                // same thing as "no hypervisors configured".
                stateRenderer.render(HypervisorsUiState.Error(message))
            }
        }
    }

    private fun openHypervisorManager(hypervisor: HypervisorProfile) {
        if (!isAdded) return

        if (hypervisor.type == HypervisorType.OCI) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.hypervisor_oci_moved_title)
                .setMessage(R.string.hypervisor_oci_moved_message)
                .setPositiveButton(R.string.ok, null)
                .show()
            return
        }
        val intent = when (hypervisor.type) {
            HypervisorType.PROXMOX -> Intent(requireContext(), ProxmoxManagerActivity::class.java)
            HypervisorType.VMWARE -> Intent(requireContext(), VMwareManagerActivity::class.java)
            HypervisorType.XCPNG -> Intent(requireContext(), XCPngManagerActivity::class.java)
            HypervisorType.LIBVIRT -> Intent(requireContext(), LibvirtManagerActivity::class.java)
        }
        intent.putExtra("hypervisor_id", hypervisor.id)
        startActivity(intent)
    }

    private fun openHypervisorEdit(hypervisor: HypervisorProfile?) {
        if (!isAdded) return

        val intent = Intent(requireContext(), HypervisorEditActivity::class.java)
        hypervisor?.let {
            intent.putExtra("hypervisor_id", it.id)
        }
        startActivity(intent)
    }

    private fun showHypervisorMenu(hypervisor: HypervisorProfile) {
        if (!isAdded) return

        val options = arrayOf(
            getString(R.string.hypervisor_menu_open),
            getString(R.string.edit),
            getString(R.string.delete),
            getString(R.string.hypervisor_menu_refresh_status)
        )

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(hypervisor.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openHypervisorManager(hypervisor)
                    1 -> editHypervisor(hypervisor)
                    2 -> deleteHypervisor(hypervisor)
                    3 -> refreshHypervisorStatus(hypervisor)
                }
            }
            .show()
    }

    private fun editHypervisor(hypervisor: HypervisorProfile) {
        openHypervisorEdit(hypervisor)
    }

    private fun deleteHypervisor(hypervisor: HypervisorProfile) {
        if (!isAdded) return

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.hypervisor_delete_title)
            .setMessage(getString(R.string.connections_delete_message_fmt, hypervisor.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                // Captured at click time — the IO block below must not call
                // requireContext() after a potential detach.
                val appContext = requireContext().applicationContext
                // Application scope + one Room transaction: delete + tombstone
                // commit atomically and survive the view being destroyed
                // mid-delete (a view-scope cancel could delete the row but
                // skip the tombstone, resurrecting it on the next sync).
                app.applicationScope.launch(Dispatchers.IO) {
                    try {
                        app.database.withTransaction {
                            app.database.hypervisorDao().delete(hypervisor)
                            // H6 — Long PK is device-local; tombstone by natural key.
                            TombstoneRecorder.record(app, TombstoneRecorder.HYPERVISOR, TombstoneRecorder.naturalKey(hypervisor))
                        }
                        // P1: also drop the Keystore-backed password so the
                        // alias doesn't dangle if the row id ever gets reused.
                        // Keystore work stays outside the DB transaction.
                        io.github.tabssh.crypto.storage.HypervisorPasswordStore
                            .clear(appContext, hypervisor.id)
                        withContext(Dispatchers.Main) {
                            view?.let { root ->
                                com.google.android.material.snackbar.Snackbar.make(
                                    root,
                                    getString(R.string.sftp_deleted_fmt, hypervisor.name),
                                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
                                ).show()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            // A Keystore/cipher failure message can echo the value
                            // it was handed — sanitize and cap before display.
                            view?.let { root ->
                                com.google.android.material.snackbar.Snackbar.make(
                                    root,
                                    getString(
                                        R.string.hypervisor_delete_failed_fmt,
                                        getString(R.string.error_mapper_generic)
                                    ),
                                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshHypervisorStatus(hypervisor: HypervisorProfile) {
        if (!isAdded) return
        // The probe holds a socket for up to five seconds; repeat taps would
        // stack one connect attempt per tap against the same host.
        if (probeInFlight) return
        probeInFlight = true
        // Capture ctx on the main thread before the IO switch — requireContext()
        // is unsafe to call from a background dispatcher once the fragment has
        // been detached, and the LibvirtApiClient ctor takes a Context.
        val ctx = requireContext()
        // viewLifecycleOwner: scope ends at onDestroyView so the Snackbar below
        // cannot fire against a dead view tree.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val reachable = probeReachable(ctx, hypervisor)
                if (!isAdded) return@launch
                val msg = if (reachable) {
                    getString(R.string.hypervisor_reachable_fmt, hypervisor.name)
                } else {
                    getString(R.string.hypervisor_unreachable_fmt, hypervisor.name)
                }
                view?.let { root ->
                    com.google.android.material.snackbar.Snackbar.make(root, msg, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            } finally {
                probeInFlight = false
            }
        }
    }

    /** Single connect attempt against [hypervisor]; false on any reachability failure. */
    private suspend fun probeReachable(
        ctx: android.content.Context,
        hypervisor: HypervisorProfile
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (hypervisor.type == HypervisorType.LIBVIRT) {
                // SSH-based — attempt connect/disconnect using LibvirtApiClient
                val client = io.github.tabssh.hypervisor.libvirt.LibvirtApiClient(
                    ctx.applicationContext as io.github.tabssh.TabSSHApplication,
                    hypervisor,
                    uiTextResolver = (ctx.applicationContext as io.github.tabssh.TabSSHApplication).uiTextResolver
                )
                client.connect()
                client.disconnect()
            } else {
                // REST/WebSocket hypervisors — TCP reachability probe on the API port.
                // Wrap in try/finally so the fd is released even if connect() throws
                // (timeout / unreachable / refused) — otherwise the Socket leaks until
                // the GC finalizer runs.
                val socket = java.net.Socket()
                try {
                    socket.connect(
                        java.net.InetSocketAddress(hypervisor.host, hypervisor.port),
                        PROBE_TIMEOUT_MS
                    )
                } finally {
                    try {
                        socket.close()
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("HypervisorsFragment", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                }
            }
            true
        } catch (e: CancellationException) {
            // Never report a cancelled scope as "not reachable".
            throw e
        } catch (e: Exception) {
            io.github.tabssh.utils.logging.Logger.d(
                "HypervisorsFragment",
                "Connectivity check failed for ${hypervisor.name}: ${ContainerText.display(e.message)}"
            )
            false
        }
    }

    companion object {
        fun newInstance() = HypervisorsFragment()
    }
}
