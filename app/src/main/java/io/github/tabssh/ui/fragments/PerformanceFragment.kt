package io.github.tabssh.ui.fragments

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.performance.MetricsCollector
import io.github.tabssh.performance.MetricsHistory
import io.github.tabssh.performance.PerformanceMetrics
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.Format
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Real-time server performance monitoring with charts
 */
class PerformanceFragment : Fragment() {

    private lateinit var app: TabSSHApplication

    // UI Components
    private lateinit var spinnerConnection: Spinner
    private lateinit var chartCpu: LineChart
    private lateinit var textMemoryPercent: TextView
    private lateinit var textMemoryDetails: TextView
    private lateinit var textDiskPercent: TextView
    private lateinit var textDiskDetails: TextView
    private lateinit var textNetworkRx: TextView
    private lateinit var textNetworkTx: TextView
    private lateinit var textNetworkTotal: TextView
    private lateinit var textLoad1min: TextView
    private lateinit var textLoad5min: TextView
    private lateinit var textLoad15min: TextView
    private lateinit var textLoadProcesses: TextView
    private lateinit var layoutEmptyState: View
    private lateinit var progressLoading: CircularProgressIndicator
    private lateinit var fabControl: FloatingActionButton

    // Platform info views
    private lateinit var cardPlatformInfo: View
    private lateinit var textPlatformIcon: TextView
    private lateinit var textPlatformName: TextView
    private lateinit var textPlatformDetails: TextView
    private lateinit var textHostname: TextView
    private lateinit var textUptime: TextView

    // Data
    private var allConnections = listOf<ConnectionProfile>()
    private var selectedConnection: ConnectionProfile? = null
    private var sshConnection: SSHConnection? = null
    private var metricsCollector: MetricsCollector? = null
    private var metricsHistory = MetricsHistory()

    // Observes connectionState on the active sshConnection so monitoring can
    // auto-restart after a reconnect and auto-stop on disconnect/error.
    private var connectionStateObserverJob: kotlinx.coroutines.Job? = null

    // Monitoring state
    private var isMonitoring = false
    private val handler = Handler(Looper.getMainLooper())

    // 5 seconds
    private val refreshInterval = 5000L

    private val monitoringRunnable = object : Runnable {
        override fun run() {
            if (isMonitoring) {
                collectAndUpdateMetrics()
                handler.postDelayed(this, refreshInterval)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_performance, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        app = tabSSHApp

        // Initialize views
        spinnerConnection = view.findViewById(R.id.spinner_connection)
        chartCpu = view.findViewById(R.id.chart_cpu)
        textMemoryPercent = view.findViewById(R.id.text_memory_percent)
        textMemoryDetails = view.findViewById(R.id.text_memory_details)
        textDiskPercent = view.findViewById(R.id.text_disk_percent)
        textDiskDetails = view.findViewById(R.id.text_disk_details)
        textNetworkRx = view.findViewById(R.id.text_network_rx)
        textNetworkTx = view.findViewById(R.id.text_network_tx)
        textNetworkTotal = view.findViewById(R.id.text_network_total)
        textLoad1min = view.findViewById(R.id.text_load_1min)
        textLoad5min = view.findViewById(R.id.text_load_5min)
        textLoad15min = view.findViewById(R.id.text_load_15min)
        textLoadProcesses = view.findViewById(R.id.text_load_processes)
        layoutEmptyState = view.findViewById(R.id.layout_empty_state)
        progressLoading = view.findViewById(R.id.progress_loading)
        fabControl = view.findViewById(R.id.fab_control)

        // Platform info views
        cardPlatformInfo = view.findViewById(R.id.card_platform_info)
        textPlatformIcon = view.findViewById(R.id.text_platform_icon)
        textPlatformName = view.findViewById(R.id.text_platform_name)
        textPlatformDetails = view.findViewById(R.id.text_platform_details)
        textHostname = view.findViewById(R.id.text_hostname)
        textUptime = view.findViewById(R.id.text_uptime)

        setupCpuChart()
        setupConnectionSpinner()
        setupFabControl()
        loadConnections()

        Logger.d("PerformanceFragment", "Fragment created")
    }

    private fun setupCpuChart() {
        chartCpu.apply {
            description.isEnabled = false
            setTouchEnabled(false)
            isDragEnabled = false
            setScaleEnabled(false)
            setPinchZoom(false)
            setDrawGridBackground(false)

            // X-axis configuration
            xAxis.apply {
                position = XAxis.XAxisPosition.BOTTOM
                setDrawGridLines(false)
                setDrawLabels(false)
                textColor = requireContext().getColor(R.color.on_surface_variant)
            }

            // Left Y-axis configuration
            axisLeft.apply {
                axisMinimum = 0f
                axisMaximum = 100f
                setDrawGridLines(true)
                gridColor = requireContext().getColor(R.color.outline)
                textColor = requireContext().getColor(R.color.on_surface_variant)
            }

            // Right Y-axis
            axisRight.isEnabled = false

            // Legend
            legend.isEnabled = false
        }
    }

    private fun setupConnectionSpinner() {
        spinnerConnection.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position > 0 && position <= allConnections.size) {
                    val picked = allConnections[position - 1]
                    selectedConnection = picked
                    saveLastSelectedConnectionId(picked.id)
                    onConnectionSelected()
                } else {
                    selectedConnection = null
                    stopMonitoring()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                selectedConnection = null
                stopMonitoring()
            }
        }
    }

    /**
     * Persist the user's choice across fragment recreations so they don't
     * have to re-pick the same host every time the Performance tab is
     * opened. Single-value pref keyed `perf_last_connection_id`.
     */
    private fun saveLastSelectedConnectionId(id: String?) {
        io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext()).setLastPerformanceConnectionId(id)
    }

    private fun lastSelectedConnectionId(): String? = io.github.tabssh.storage.preferences.PreferenceManager.of(requireContext()).getLastPerformanceConnectionId()

    private fun setupFabControl() {
        fabControl.setOnClickListener {
            if (isMonitoring) {
                stopMonitoring()
            } else {
                startMonitoring()
            }
        }
    }

    private fun loadConnections() {
        // viewLifecycleOwner: updateConnectionSpinner touches spinnerConnection
        // (a view field). lifecycleScope would survive onDestroyView and NPE
        // the post-destroy emission of the Room Flow.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                app.database.connectionDao().getAllConnections().collect { connections ->
                    allConnections = connections
                    updateConnectionSpinner()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("PerformanceFragment", "Failed to load connections", e)
            }
        }
    }

    private fun updateConnectionSpinner() {
        val items = mutableListOf(getString(R.string.select_connection))
        items.addAll(allConnections.map { "${it.name} (${it.username}@${it.host})" })

        // Read the saved ID BEFORE setting the adapter. Setting the adapter
        // fires onItemSelected(0) synchronously on some Android versions,
        // which would call saveLastSelectedConnectionId(null) and wipe the
        // pref before we get a chance to read it.
        val savedId = lastSelectedConnectionId()

        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerConnection.adapter = adapter

        // Auto-restore the last-used host on the FIRST spinner population
        // only. Setting the spinner's selection synthesises an
        // `onItemSelected` event, which opens the SSH connection — so we
        // don't need a parallel auto-connect call. We gate on
        // `selectedConnection == null` so a subsequent re-population
        // (e.g. DB Flow re-emission after the user edits another row in
        // ConnectionsFragment) doesn't tear down the live SSH session and
        // reconnect.
        //
        // `post { }` defers the setSelection until after the adapter's
        // layout pass completes; calling it inline can be silently ignored
        // by Android's Spinner when the layout hasn't measured yet.
        if (savedId != null && selectedConnection == null) {
            val idx = allConnections.indexOfFirst { it.id == savedId }
            if (idx >= 0) {
                spinnerConnection.post { spinnerConnection.setSelection(idx + 1) }
            } else {
                Logger.d(
                    "PerformanceFragment",
                    "Saved host id=$savedId is no longer in the list; clearing."
                )
                saveLastSelectedConnectionId(null)
            }
        }
    }

    private fun onConnectionSelected() {
        val connection = selectedConnection ?: return

        // Stop current monitoring and cancel any state observer for the old connection
        stopMonitoring()
        connectionStateObserverJob?.cancel()
        connectionStateObserverJob = null

        // Grab and clear the old connection before starting the new one.
        // Disconnect it in parallel (IO thread) so we don't block the UI or
        // the new connection attempt while waiting for the old SSH session to
        // close (which may involve a network round-trip for a clean DISCONNECT).
        val oldConnection = sshConnection
        sshConnection = null
        metricsCollector = null
        if (oldConnection != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    oldConnection.disconnect()
                    Logger.d("PerformanceFragment", "Old connection closed in parallel")
                } catch (e: Exception) {
                    Logger.d("PerformanceFragment", "Old connection close error (ignored): ${e.message}")
                }
            }
        }

        // Connect to new server
        // viewLifecycleOwner: progressLoading/layoutEmptyState are view fields;
        // cancel on view-destroy to avoid post-destroy view writes.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                progressLoading.visibility = View.VISIBLE

                // Use the process-lifetime applicationScope so the SSH read loop
                // is not orphaned in a throwaway scope (one per connect attempt).
                // disconnect() (called from onDestroyView) tears down the session;
                // applicationScope is shared and never cancelled per-fragment.
                val newConnection = SSHConnection(
                    profile = connection,
                    scope = app.applicationScope,
                    context = requireContext()
                )

                // Setup host key verification callbacks (same as TabTerminalActivity)
                setupHostKeyVerification(newConnection)

                // Connect to server
                val connected = withContext(Dispatchers.IO) {
                    newConnection.connect()
                }

                if (!connected) {
                    progressLoading.visibility = View.GONE
                    showError(
                        getString(
                            R.string.terminal_ssh_connection_failed_fmt,
                            connection.username,
                            connection.host,
                            connection.port
                        )
                    ) { onConnectionSelected() }
                    return@launch
                }

                sshConnection = newConnection
                metricsCollector = MetricsCollector(newConnection)
                metricsHistory.clear()

                progressLoading.visibility = View.GONE
                layoutEmptyState.visibility = View.GONE

                Logger.d("PerformanceFragment", "Connected to ${connection.name}")

                // Auto-start monitoring
                startMonitoring()

                // Observe connection state: stop monitoring when the connection drops
                // and restart automatically once it reconnects (exponential backoff in
                // SSHConnection means reconnection will eventually succeed).
                connectionStateObserverJob = viewLifecycleOwner.lifecycleScope.launch {
                    newConnection.connectionState.collect { state ->
                        when (state) {
                            io.github.tabssh.ssh.connection.ConnectionState.CONNECTED -> {
                                if (!isMonitoring && sshConnection === newConnection) {
                                    Logger.d(
                                        "PerformanceFragment",
                                        "Connection restored — restarting monitoring for ${connection.name}"
                                    )
                                    metricsCollector = MetricsCollector(newConnection)
                                    startMonitoring()
                                }
                            }

                            io.github.tabssh.ssh.connection.ConnectionState.ERROR,
                            io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED -> {
                                if (isMonitoring) {
                                    Logger.d(
                                        "PerformanceFragment",
                                        "Connection lost ($state) — pausing monitoring for ${connection.name}"
                                    )
                                    stopMonitoring()
                                }
                            }

                            else -> {}
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                progressLoading.visibility = View.GONE
                Logger.e("PerformanceFragment", "Failed to connect to ${connection.name}", e)
                showError(getString(R.string.host_action_failed_retry)) { onConnectionSelected() }
            }
        }
    }

    /**
     * Inherit host-key dialog callbacks from the global slot wired in
     * TabSSHApplication. PerformanceFragment can build its own
     * SSHConnection (rather than going through SSHSessionManager) so the
     * inheritance has to be explicit. Same callback instance, same dialog,
     * same UX as the rest of the app.
     */
    private fun setupHostKeyVerification(conn: SSHConnection) {
        val app = requireActivity().application as io.github.tabssh.TabSSHApplication
        conn.newHostKeyCallback = app.sshSessionManager.newHostKeyCallback
        conn.hostKeyChangedCallback = app.sshSessionManager.hostKeyChangedCallback
    }

    private fun startMonitoring() {
        if (sshConnection == null || metricsCollector == null) {
            showError(getString(R.string.terminal_no_active_connection))
            return
        }

        isMonitoring = true
        fabControl.setImageResource(R.drawable.ic_pause)
        handler.post(monitoringRunnable)

        Logger.d("PerformanceFragment", "Started monitoring")
    }

    private fun stopMonitoring() {
        isMonitoring = false
        fabControl.setImageResource(R.drawable.ic_play)
        handler.removeCallbacks(monitoringRunnable)

        Logger.d("PerformanceFragment", "Stopped monitoring")
    }

    private fun collectAndUpdateMetrics() {
        val collector = metricsCollector ?: return

        // updateUI/updateChart touch view fields; bind to view lifecycle.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = collector.collectMetrics()

                result.onSuccess { metrics ->
                    updateUI(metrics)
                    updateChart(metrics)
                }

                result.onFailure { error ->
                    // Only log at debug when not connected — the state observer in
                    // onConnectionSelected() stops monitoring as soon as the state
                    // transitions to ERROR/DISCONNECTED, so persistent spam here means
                    // a transient race between the 5-s tick and the state callback.
                    if (sshConnection?.isConnected() == true) {
                        Logger.e("PerformanceFragment", "Failed to collect metrics", error)
                    } else {
                        Logger.d("PerformanceFragment", "Metrics skipped — connection not ready")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("PerformanceFragment", "Error during metrics collection", e)
            }
        }
    }

    private fun updateUI(metrics: PerformanceMetrics) {
        // Platform info
        val platform = metrics.platformInfo
        if (platform.osName.isNotBlank() || platform.distro.isNotBlank()) {
            cardPlatformInfo.visibility = View.VISIBLE
            textPlatformIcon.text = platform.getOsIcon()
            textPlatformName.text = platform.getDisplayName()
            textPlatformDetails.text = "${platform.osName} ${platform.osVersion} (${platform.architecture})"
            textHostname.text = platform.hostname
            val uptimeSeconds = metrics.loadAverage.uptime
            textUptime.text = if (uptimeSeconds > 0) {
                getString(R.string.perf_uptime_fmt, Format.duration(requireContext(), uptimeSeconds * 1_000L))
            } else {
                getString(R.string.perf_uptime_unknown)
            }
        }

        // Memory with color coding
        textMemoryPercent.text = "${metrics.memoryUsage.usedPercent.toInt()}%"
        textMemoryDetails.text = getString(
            R.string.perf_used_of_total_fmt,
            Format.size(requireContext(), metrics.memoryUsage.usedBytes),
            Format.size(requireContext(), metrics.memoryUsage.totalBytes)
        )
        textMemoryPercent.setTextColor(
            when {
                metrics.memoryUsage.usedPercent >= 90 -> requireContext().getColor(R.color.status_error)
                metrics.memoryUsage.usedPercent >= 75 -> requireContext().getColor(R.color.status_warning)
                else -> requireContext().getColor(R.color.status_success)
            }
        )

        // Disk with color coding
        textDiskPercent.text = "${metrics.diskUsage.usedPercent.toInt()}%"
        textDiskDetails.text = getString(
            R.string.perf_used_of_total_fmt,
            Format.size(requireContext(), metrics.diskUsage.usedBytes),
            Format.size(requireContext(), metrics.diskUsage.totalBytes)
        )
        textDiskPercent.setTextColor(
            when {
                metrics.diskUsage.usedPercent >= 90 -> requireContext().getColor(R.color.status_error)
                metrics.diskUsage.usedPercent >= 75 -> requireContext().getColor(R.color.status_warning)
                else -> requireContext().getColor(R.color.status_success)
            }
        )

        // Network
        textNetworkRx.text = getString(
            R.string.perf_network_rx_fmt,
            Format.rate(requireContext(), metrics.networkStats.rxBytesPerSec)
        )
        textNetworkTx.text = getString(
            R.string.perf_network_tx_fmt,
            Format.rate(requireContext(), metrics.networkStats.txBytesPerSec)
        )
        textNetworkTotal.text = getString(
            R.string.perf_network_total_fmt,
            Format.size(
                requireContext(),
                metrics.networkStats.totalRxBytes + metrics.networkStats.totalTxBytes
            )
        )

        // Load with color coding
        textLoad1min.text = getString(R.string.perf_load_1m_fmt, metrics.loadAverage.load1min)
        textLoad5min.text = getString(R.string.perf_load_5m_fmt, metrics.loadAverage.load5min)
        textLoad15min.text = getString(R.string.perf_load_15m_fmt, metrics.loadAverage.load15min)
        textLoadProcesses.text = getString(
            R.string.perf_load_processes_fmt,
            metrics.loadAverage.runningProcesses,
            metrics.loadAverage.totalProcesses
        )

        // Color code load1 (warning if > 1.0, critical if > 2.0)
        textLoad1min.setTextColor(
            when {
                metrics.loadAverage.load1min >= 2.0 -> requireContext().getColor(R.color.status_error)
                metrics.loadAverage.load1min >= 1.0 -> requireContext().getColor(R.color.status_warning)
                else -> requireContext().getColor(R.color.status_success)
            }
        )

        // Add to history
        metricsHistory.addCpuMetric(metrics.timestamp, metrics.cpuUsage.totalPercent)
        metricsHistory.addMemoryMetric(metrics.timestamp, metrics.memoryUsage.usedPercent)
        metricsHistory.addNetworkMetric(
            metrics.timestamp,
            metrics.networkStats.rxBytesPerSec,
            metrics.networkStats.txBytesPerSec
        )
    }

    private fun updateChart(metrics: PerformanceMetrics) {
        val entries = metricsHistory.cpuHistory.mapIndexed { index, (_, value) ->
            Entry(index.toFloat(), value)
        }

        if (entries.isEmpty()) return

        val lineColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.chart_cpu_line)
        val dataSet = LineDataSet(entries, "CPU Usage").apply {
            color = lineColor
            setCircleColor(lineColor)
            circleRadius = 2f
            lineWidth = 2f
            setDrawValues(false)
            setDrawCircles(false)
            mode = LineDataSet.Mode.CUBIC_BEZIER
            cubicIntensity = 0.2f
            setDrawFilled(true)
            fillColor = lineColor
            fillAlpha = 50
        }

        chartCpu.data = LineData(dataSet)
        chartCpu.notifyDataSetChanged()
        chartCpu.invalidate()
    }

    private fun showError(message: String, retry: (() -> Unit)? = null) {
        val snackbar = Snackbar.make(requireView(), message, Snackbar.LENGTH_LONG)
        if (retry != null) snackbar.setAction(R.string.retry) { retry() }
        snackbar.show()
    }

    override fun onResume() {
        super.onResume()
        // When the user navigates back to the Stats tab the fragment view may
        // still be alive (ViewPager keeps adjacent pages in memory), so
        // onViewCreated is NOT called again.  We must re-establish monitoring
        // here.  Three cases:
        //   1. Connection healthy, monitoring was paused by onPause → restart.
        //   2. Connection gone (dropped while away, or initial connect failed)
        //      → trigger a fresh connect via onConnectionSelected().
        //   3. Connection alive but not yet CONNECTED (auto-reconnect in
        //      flight) → connectionStateObserver will restart monitoring once
        //      the state transitions to CONNECTED; nothing to do here.
        val selected = selectedConnection ?: return
        val conn = sshConnection
        when {
            conn != null && conn.isConnected() && !isMonitoring -> {
                Logger.d(
                    "PerformanceFragment",
                    "Resuming monitoring for ${selected.name} after tab navigation"
                )
                startMonitoring()
            }

            conn == null -> {
                Logger.d(
                    "PerformanceFragment",
                    "Auto-connecting to ${selected.name} on resume (no active connection)"
                )
                onConnectionSelected()
            }
            // conn != null but not yet CONNECTED: leave it to connectionStateObserver
        }
    }

    override fun onPause() {
        super.onPause()
        // Stop monitoring when fragment is not visible
        if (isMonitoring) {
            stopMonitoring()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Clean up
        handler.removeCallbacks(monitoringRunnable)
        connectionStateObserverJob?.cancel()
        connectionStateObserverJob = null

        // Teardown must run on the process-lifetime applicationScope — the
        // fragment's own lifecycleScope is cancelled right after onDestroyView
        // when the fragment is destroyed, which skipped the disconnect and
        // left the SSHConnection alive for the rest of the process.
        val doomedConnection = sshConnection
        if (doomedConnection != null) {
            app.applicationScope.launch(Dispatchers.IO) {
                try {
                    doomedConnection.disconnect()
                } catch (e: Exception) {
                    Logger.e("PerformanceFragment", "Error disconnecting SSH", e)
                }
            }
        }

        sshConnection = null
        // Clear the in-memory selection so updateConnectionSpinner()'s restore
        // guard (`if (savedId != null && selectedConnection == null)`) fires on
        // the next onViewCreated and restores the persisted host from SharedPreferences.
        selectedConnection = null
        metricsCollector = null
    }

    companion object {
        fun newInstance() = PerformanceFragment()
    }
}
