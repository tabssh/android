package io.github.tabssh.hypervisor.console

import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.hypervisor.console.rfb.RfbClient
import io.github.tabssh.hypervisor.proxmox.ProxmoxApiClient
import io.github.tabssh.hypervisor.spice.SpiceConnectionParams
import io.github.tabssh.hypervisor.spice.SpiceLoader
import io.github.tabssh.hypervisor.vnc.VncDirectConnector
import io.github.tabssh.hypervisor.xcpng.XCPngApiClient
import io.github.tabssh.hypervisor.xcpng.XenOrchestraApiClient
import io.github.tabssh.terminal.TermuxBridge
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified hypervisor console manager.
 * Handles console connections for all supported hypervisors:
 * - Proxmox VE (via termproxy WebSocket)
 * - XCP-ng/XenServer (via XenAPI console)
 * - Xen Orchestra (via REST API + WebSocket)
 * - VMware (via VMRC or Web Console)
 *
 * The console provides a TEXT STREAM just like SSH, which can be
 * wired directly to TermuxBridge for terminal display.
 */
class HypervisorConsoleManager(
    private val application: TabSSHApplication,
    private val uiTextResolver: UiTextResolver
) {
    companion object {
        private const val TAG = "HypervisorConsole"

        /**
         * Map an internal [ConsoleStrategy.name] to the short user-facing label
         * shown in the single connect spinner ("Connecting to vm (text console)…").
         * Internal names stay in logs only; unknown names fall back to "console".
         */
        fun strategyLabel(strategyName: String, uiTextResolver: UiTextResolver): String = when (strategyName) {
            "proxmox-termproxy", "xcpng-vt100" -> uiTextResolver.uiText(R.string.err_cloud_help_text_console)
            "proxmox-spiceproxy" -> uiTextResolver.uiText(R.string.err_hv_spice_display)
            "proxmox-vncproxy", "xcpng-rfb", "xo-websocket" -> uiTextResolver.uiText(R.string.err_hv_vnc_display)
            else -> uiTextResolver.uiText(R.string.err_cloud_help_console)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var webSocketClient: ConsoleWebSocketClient? = null
    private var termuxBridge: TermuxBridge? = null

    // Guards the serial-console → vncproxy fallback. Proxmox can emit the
    // "unable to find serial interface" frame more than once (and the API-level
    // failure path can fire alongside it), which would otherwise start two
    // concurrent VNC reconnects, each overwriting webSocketClient and orphaning
    // the other's transport.
    @Volatile private var vncFallbackStarted = false

    // Guards [reconnectGraphicalWithoutResize] to at most one automatic
    // attempt per connectProxmoxConsole() call. Without this, a server that
    // keeps closing the WebSocket for an unrelated reason after a resize was
    // once rejected would retry forever instead of surfacing the error.
    @Volatile private var resizeReconnectAttempted = false

    /**
     * The active [RfbClient] when a graphical console is running, or null for
     * text consoles.  Stored so [disconnect] can call [RfbClient.stop] before
     * tearing down the WebSocket pipe — without the stop(), the reader thread
     * sees [java.io.IOException] "Pipe closed" while [running] is still true
     * and logs a spurious error.
     */
    private var activeRfbClient: RfbClient? = null

    /**
     * The [ConsoleEventListener] for the in-progress/live console session
     * (typically an Activity or its ViewModel). Every long-lived WebSocket
     * callback object below reads this field live instead of closing over the
     * `listener` parameter directly, so [detachListener] actually stops event
     * delivery — and releases the reference to the caller — instead of the
     * callback silently keeping a stale reference alive for as long as the
     * WebSocket (or a pending async fallback/reconnect) is running.
     */
    @Volatile private var activeListener: ConsoleEventListener? = null

    // Stored for VNC fallback when termproxy WebSocket reports a serial error
    // after a successful API call (the API-level fallback is in connectProxmoxConsole
    // phase 1; this covers the rare case where the API succeeds but the WS frame fails).
    private var proxmoxVncFallbackClient: ProxmoxApiClient? = null
    private var proxmoxVncFallbackNode: String = ""
    private var proxmoxVncFallbackVmid: Int = 0
    private var proxmoxVncFallbackVmName: String = ""
    private var proxmoxVncFallbackType: String = "qemu"
    private var proxmoxVncFallbackVerifySsl: Boolean = false
    private var proxmoxVncFallbackPinnedCert: String? = null
    private var proxmoxVncFallbackDisplayHost: String = ""
    private var proxmoxVncFallbackDisplayPort: Int = 0
    private var proxmoxVncFallbackOnPinCaptured: (() -> Unit)? = null

    /**
     * Console connection result — sealed so callers must handle both variants.
     *
     * [Text] carries a raw byte stream wired to TermuxBridge (serial/text consoles).
     * [Graphical] carries a fully-constructed [RfbClient] for VNC/RFB consoles;
     * the caller should attach a [io.github.tabssh.hypervisor.console.rfb.RfbListener]
     * and call [RfbClient.start].
     */
    sealed class ConsoleConnection {
        abstract val vmName: String
        abstract val hypervisorType: HypervisorType

        data class Text(
            override val vmName: String,
            override val hypervisorType: HypervisorType,
            val inputStream: InputStream,
            val outputStream: OutputStream
        ) : ConsoleConnection()

        data class Graphical(
            override val vmName: String,
            override val hypervisorType: HypervisorType,
            val rfbClient: RfbClient
        ) : ConsoleConnection()

        // Carries connection parameters instead of a live client so the UI can
        // construct the SpiceClient, attach its view listener, and only then
        // start() — mirroring how Graphical hands over an un-started RfbClient.
        data class Spice(
            override val vmName: String,
            override val hypervisorType: HypervisorType,
            val spiceParams: SpiceConnectionParams
        ) : ConsoleConnection()
    }

    enum class HypervisorType {
        PROXMOX,
        XCPNG,
        XEN_ORCHESTRA,
        VMWARE,
        LIBVIRT
    }

    /**
     * Phase-1 result of the Proxmox console strategy chain: either a
     * WebSocket-based ticket (termproxy text or vncproxy RFB) or a
     * spiceproxy ticket that bypasses the WebSocket phase entirely
     * (SPICE connects directly to the returned proxy host/port).
     */
    private sealed class ProxmoxTicket {
        data class Ws(
            val ticket: ProxmoxApiClient.TermProxyResult,
            val protocol: ConsoleWebSocketClient.ConsoleProtocol
        ) : ProxmoxTicket()

        data class Spice(
            val result: ProxmoxApiClient.SPICEProxyResult
        ) : ProxmoxTicket()
    }

    /**
     * Connect to Proxmox VM console.
     *
     * Prefers the richest configured display: SPICE, then VNC/RFB, then the
     * text-based serial console. This keeps a configured graphical display
     * from being hidden by a working serial interface. Each strategy falls
     * through when Proxmox cannot provide that console, and exhaustion
     * surfaces one actionable error.
     *
     * Auth differences between the two paths:
     *  - termproxy: PVEAuthCookie in HTTP upgrade header PLUS
     *    `<userid>:<ticket>\n` as the first WebSocket frame
     *  - vncproxy: PVEAuthCookie in HTTP upgrade header only;
     *    the vncticket is already encoded in the WebSocket URL
     */
    suspend fun connectProxmoxConsole(
        client: ProxmoxApiClient,
        node: String,
        vmid: Int,
        vmName: String,
        // "qemu" or "lxc"
        type: String = "qemu",
        verifySsl: Boolean = false,
        pinnedCertSha256: String? = null,
        displayHost: String = "",
        displayPort: Int = 0,
        // Invoked synchronously, on the TLS handshake thread, the instant a
        // pin is captured (TOFU accept, silent system-CA accept, or an
        // explicit user ACCEPT_AND_PIN) — for ANY WebSocket this connection
        // opens, including the VNC-fallback and rejected-resize reconnects
        // below. Callers use [getCapturedCertSha256] inside this callback to
        // persist the pin to the DB immediately, decoupled from whether the
        // console session itself ultimately stays connected. Previously this
        // path had no such hook at all, so every console-viewer TLS pin was
        // captured in memory and discarded, forcing the same TOFU/mismatch
        // prompt on every subsequent console open.
        onPinCaptured: (() -> Unit)? = null,
        listener: ConsoleEventListener? = null
    ): ConsoleConnection? = withContext(Dispatchers.IO) {
        activeListener = listener
        resizeReconnectAttempted = false
        // Phase 1: obtain a console ticket via the preferred display order.
        // SPICE is the richest display, VNC is the general graphical fallback,
        // and serial is the text-only fallback when no display is available.
        // Intermediate failures stay silent; only exhaustion reaches the user.
        Logger.i(TAG, "Connecting to Proxmox console: $vmName (vmid=$vmid)")
        val strategies = mutableListOf<ConsoleStrategy<ProxmoxTicket>>()
        if (type == "qemu" && SpiceLoader.isSpiceAvailable(application)) {
            strategies.add(object : ConsoleStrategy<ProxmoxTicket> {
                override val name = "proxmox-spiceproxy"
                override suspend fun resolve(): ProxmoxTicket {
                    val spice = client.getSPICEProxy(node, vmid)
                        ?: throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_spiceproxy_empty))
                    return ProxmoxTicket.Spice(spice)
                }
            })
        }
        strategies.add(object : ConsoleStrategy<ProxmoxTicket> {
            override val name = "proxmox-vncproxy"
            override suspend fun resolve(): ProxmoxTicket {
                val vnc = client.getVNCProxy(node, vmid, type)
                    ?: throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_vncproxy_empty))
                return ProxmoxTicket.Ws(vnc, ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_VNC)
            }
        })
        // Proxmox's termproxy checks its ticket by logging in as the ticket's user, which an API
        // token cannot do (bugzilla 6079), so a token profile never gets a serial/text console.
        if (!client.usesApiToken) {
            strategies.add(object : ConsoleStrategy<ProxmoxTicket> {
                override val name = "proxmox-termproxy"
                override suspend fun resolve(): ProxmoxTicket = ProxmoxTicket.Ws(
                    client.getTermProxy(node, vmid, type),
                    ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_TERM
                )
            })
        }
        val chain = ConsoleStrategyChain(strategies) { listener?.onStrategyAttempt(it) }
        val resolved = try {
            chain.resolve()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "All Proxmox console strategies exhausted for $vmName (vmid=$vmid)", e)
            // Final exception is whichever the last-tried strategy raised.
            // If vncproxy was the last attempt (the usual case when termproxy
            // had no serial device), show the actionable serial-port hint;
            // otherwise pass the raw message through.
            val msg = e.message ?: ""
            val isVncFinal = msg.contains("vncproxy", ignoreCase = true) ||
                msg.contains("serial", ignoreCase = true)
            listener?.onError(
                if (client.usesApiToken) {
                    uiTextResolver.uiText(R.string.err_hv_token_console)
                } else if (isVncFinal) {
                    uiTextResolver.uiText(R.string.err_hv_no_serial)
                } else {
                    io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                        application,
                        "Console",
                        e
                    ).userMessage
                }
            )
            return@withContext null
        }

        // A spiceproxy ticket skips the WebSocket phase entirely: the SPICE
        // native client dials the returned proxy host/port itself over TLS.
        if (resolved is ProxmoxTicket.Spice) {
            Logger.i(TAG, "Proxmox SPICE console resolved for $vmName (proxy=${resolved.result.proxy})")
            return@withContext ConsoleConnection.Spice(
                vmName = vmName,
                hypervisorType = HypervisorType.PROXMOX,
                spiceParams = resolved.result.toConnectionParams()
            )
        }
        val (ticket, protocol) = (resolved as ProxmoxTicket.Ws)

        // Store params for the WebSocket-level VNC fallback (in case Proxmox
        // accepts the termproxy ticket but then sends a serial-error frame).
        proxmoxVncFallbackClient = client
        proxmoxVncFallbackNode = node
        proxmoxVncFallbackVmid = vmid
        proxmoxVncFallbackVmName = vmName
        proxmoxVncFallbackType = type
        proxmoxVncFallbackVerifySsl = verifySsl
        proxmoxVncFallbackPinnedCert = pinnedCertSha256
        proxmoxVncFallbackDisplayHost = displayHost
        proxmoxVncFallbackDisplayPort = displayPort
        proxmoxVncFallbackOnPinCaptured = onPinCaptured

        // Phase 2: open the WebSocket console connection.
        var connectionHandedOff = false
        try {
            // `verifySsl` + `pinnedCertSha256` thread through from the
            // per-host setting; previously hardcoded `false` silently
            // bypassed both.
            webSocketClient = ConsoleWebSocketClient(
                verifySsl = verifySsl,
                protocol = protocol,
                pinnedCertSha256 = pinnedCertSha256,
                displayHost = displayHost,
                displayPort = displayPort,
                onPinCaptured = onPinCaptured,
                uiTextResolver = uiTextResolver
            )
            val wsClient = webSocketClient ?: run {
                Logger.e(TAG, "WebSocket client not initialized")
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_ws_init))
                return@withContext null
            }

            // PVEAuthCookie is needed for the HTTP-upgrade leg on both paths.
            val headers = client.consoleAuthHeaders()

            // termproxy also requires a `<userid>:<ticket>\n` first-frame
            // handshake. vncproxy authenticates via the vncticket URL param
            // already encoded in websocketUrl — no first frame.
            if (protocol == ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_TERM) {
                wsClient.setProxmoxAuthFrame(ticket.userid, ticket.termproxyTicket)
            }

            val connected = wsClient.connect(
                ticket.websocketUrl,
                headers,
                object : ConsoleConnectionListener {
                    override fun onConnected() {
                        Logger.i(TAG, "Proxmox console connected (${protocol.name})")
                        // Send initial size only for termproxy; VNC resize requires
                        // a full RFB DesktopSize negotiation that we don't implement.
                        if (protocol == ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_TERM) {
                            wsClient.sendResize(80, 24)
                        }
                        activeListener?.onConnected(vmName)
                    }

                    override fun onDisconnected(reason: String) {
                        Logger.i(TAG, "Proxmox console disconnected: $reason")
                        // Older Proxmox vncproxy servers reject an ExtendedDesktopSize
                        // request (ClientInit-time resize on connect, e.g. rotating the
                        // device) by closing the WebSocket outright instead of replying
                        // with a rejection rect. closedByResize covers both, and keeps a
                        // real disconnect apart from them.
                        if (protocol == ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_VNC &&
                            activeRfbClient?.closedByResize == true &&
                            resizeReconnectAttempted.not()
                        ) {
                            resizeReconnectAttempted = true
                            Logger.i(TAG, "Proxmox VNC closed after a rejected resize — reconnecting without resize")
                            scope.launch { reconnectGraphicalWithoutResize(activeListener) }
                            return
                        }
                        activeListener?.onDisconnected(reason)
                    }

                    override fun onError(error: Throwable) {
                        // HypervisorConsoleManager has no Context of its own;
                        Logger.e(TAG, "Proxmox console WebSocket error", error)
                        val msg = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                            application,
                            "VNC",
                            error
                        ).userMessage
                        activeListener?.onError(msg)
                    }

                    override fun onSerialConsoleUnavailable() {
                        if (vncFallbackStarted) {
                            Logger.d(TAG, "Serial-unavailable frame repeated — VNC fallback already running")
                            return
                        }
                        vncFallbackStarted = true
                        Logger.i(TAG, "Proxmox serial console unavailable via WebSocket frame — retrying with vncproxy")
                        // Disconnect the termproxy WebSocket and retry with vncproxy.
                        // This is the second fallback path; the first (API-level exception)
                        // is already handled in Phase 1 above.
                        wsClient.disconnect()
                        scope.launch {
                            retryProxmoxWithVnc()
                        }
                    }
                }
            )

            if (!connected) {
                Logger.e(TAG, "Failed to connect WebSocket")
                return@withContext null
            }
            if (!wsClient.awaitConnected()) {
                return@withContext null
            }

            val inputStream = wsClient.getInputStream()
            val outputStream = wsClient.getOutputStream()

            if (inputStream == null || outputStream == null) {
                Logger.e(TAG, "Failed to get streams")
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_streams))
                return@withContext null
            }

            val connection = if (protocol == ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_VNC) {
                // Graphical console: hand the streams to an RfbClient.
                // The caller wires an RfbListener and calls rfbClient.start().
                // ticket.termproxyTicket is the vncproxy ticket — Proxmox requires
                // it as the VNC Auth password during the RFB handshake (security type 2).
                // consoleMode=false → ClientInit shared=1 (shared access).
                // Exclusive mode (shared=0) causes some servers to kick other viewers,
                // which is inappropriate for a graphical VNC console.
                val rfbClient = RfbClient(
                    inputStream,
                    outputStream,
                    vncPassword = ticket.termproxyTicket,
                    consoleMode = false,
                    uiTextResolver = uiTextResolver,
                    errorMessageMapper = { error ->
                        io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(application, "VNC", error).userMessage
                    }
                )
                activeRfbClient = rfbClient
                ConsoleConnection.Graphical(
                    vmName = vmName,
                    hypervisorType = HypervisorType.PROXMOX,
                    rfbClient = rfbClient
                )
            } else {
                ConsoleConnection.Text(
                    inputStream = inputStream,
                    outputStream = outputStream,
                    vmName = vmName,
                    hypervisorType = HypervisorType.PROXMOX
                )
            }
            connectionHandedOff = true
            connection
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to connect Proxmox console", e)
            val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "Console",
                e
            ).userMessage
            listener?.onError(friendly)
            null
        } finally {
            if (!connectionHandedOff) cleanupFailedConnection()
        }
    }

    /**
     * Connect to XCP-ng/XenServer VM console
     */
    suspend fun connectXCPngConsole(
        client: XCPngApiClient,
        vmRef: String,
        vmName: String,
        verifySsl: Boolean = false,
        pinnedCertSha256: String? = null,
        displayHost: String = "",
        displayPort: Int = 0,
        // See [connectProxmoxConsole]'s onPinCaptured doc — same contract.
        onPinCaptured: (() -> Unit)? = null,
        listener: ConsoleEventListener? = null
    ): ConsoleConnection? = withContext(Dispatchers.IO) {
        activeListener = listener
        var connectionHandedOff = false
        try {
            Logger.i(TAG, "Connecting to XCP-ng console: $vmName")

            // Strategy chain: graphical RFB first (so VMs with a desktop get
            // the VNC experience), text vt100 second (works on every guest).
            // Intermediate failures are silent — Logger.i only inside the chain.
            val xcpChain = ConsoleStrategyChain(
                listOf<ConsoleStrategy<XCPngApiClient.ConsoleInfo>>(
                    object : ConsoleStrategy<XCPngApiClient.ConsoleInfo> {
                        override val name = "xcpng-rfb"
                        override suspend fun resolve() = client.getConsoleByProtocol(vmRef, "rfb")
                            ?: throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_no_rfb_console))
                    },
                    object : ConsoleStrategy<XCPngApiClient.ConsoleInfo> {
                        override val name = "xcpng-vt100"
                        override suspend fun resolve(): XCPngApiClient.ConsoleInfo {
                            client.getConsoleByProtocol(vmRef, "vt100")?.let { return it }
                            // Last-ditch: pre-existing helper picks the first console
                            // regardless of protocol — preserves the legacy code path.
                            val url = client.getConsoleUrl(vmRef)
                                ?: throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_no_vm_console))
                            return XCPngApiClient.ConsoleInfo(url, "vt100")
                        }
                    }
                ),
                onAttempt = { listener?.onStrategyAttempt(it) }
            )
            val consoleInfo = try {
                xcpChain.resolve()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "All XCP-ng console strategies exhausted for $vmName", e)
                val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                    application,
                    "Console",
                    e
                ).userMessage
                listener?.onError(friendly)
                return@withContext null
            }
            val isRfb = consoleInfo.protocol == "rfb"
            val consoleUrl = consoleInfo.url

            Logger.d(TAG, "Got XCP-ng ${consoleInfo.protocol} console URL")

            // Create WebSocket client with XCP-ng protocol (raw bytes).
            // `verifySsl` + `pinnedCertSha256` from the caller; previously
            // both hardcoded `false`/null.
            webSocketClient = ConsoleWebSocketClient(
                verifySsl = verifySsl,
                protocol = ConsoleWebSocketClient.ConsoleProtocol.XCPNG,
                pinnedCertSha256 = pinnedCertSha256,
                displayHost = displayHost,
                displayPort = displayPort,
                onPinCaptured = onPinCaptured,
                uiTextResolver = uiTextResolver
            )
            val xcpClient = webSocketClient ?: run {
                Logger.e(TAG, "WebSocket client not initialized")
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_ws_init))
                return@withContext null
            }

            // Connect
            val connected = xcpClient.connect(
                consoleUrl,
                emptyMap(),
                object : ConsoleConnectionListener {
                    override fun onConnected() {
                        Logger.i(TAG, "XCP-ng console connected")
                        activeListener?.onConnected(vmName)
                    }

                    override fun onDisconnected(reason: String) {
                        Logger.i(TAG, "XCP-ng console disconnected: $reason")
                        activeListener?.onDisconnected(reason)
                    }

                    override fun onError(error: Throwable) {
                        Logger.e(TAG, "XCP-ng console WebSocket error: ${error.message}")
                        activeListener?.onError(error.message ?: uiTextResolver.uiText(R.string.err_hv_unknown_error))
                    }
                }
            )

            if (!connected) {
                Logger.e(TAG, "XCP-ng WebSocket connect returned false for $vmName")
                return@withContext null
            }
            if (!xcpClient.awaitConnected()) {
                return@withContext null
            }

            val inputStream = xcpClient.getInputStream()
            val outputStream = xcpClient.getOutputStream()

            if (inputStream == null || outputStream == null) {
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_streams))
                return@withContext null
            }

            val connection = if (isRfb) {
                // XAPI authenticates via session_id in the URL — the RFB stream
                // itself negotiates security type "None", so no VNC password is
                // required.  consoleMode=false → ClientInit shared=1 for
                // shared graphical access.
                val rfbClient = RfbClient(
                    inputStream,
                    outputStream,
                    vncPassword = "",
                    consoleMode = false,
                    uiTextResolver = uiTextResolver,
                    errorMessageMapper = { error ->
                        io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(application, "VNC", error).userMessage
                    }
                )
                activeRfbClient = rfbClient
                ConsoleConnection.Graphical(
                    vmName = vmName,
                    hypervisorType = HypervisorType.XCPNG,
                    rfbClient = rfbClient
                )
            } else {
                ConsoleConnection.Text(
                    inputStream = inputStream,
                    outputStream = outputStream,
                    vmName = vmName,
                    hypervisorType = HypervisorType.XCPNG
                )
            }
            connectionHandedOff = true
            connection
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to connect XCP-ng console", e)
            val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "Console",
                e
            ).userMessage
            listener?.onError(friendly)
            null
        } finally {
            if (!connectionHandedOff) cleanupFailedConnection()
        }
    }

    /**
     * Connect to Xen Orchestra VM console
     */
    suspend fun connectXenOrchestraConsole(
        client: XenOrchestraApiClient,
        vmId: String,
        vmName: String,
        verifySsl: Boolean = false,
        pinnedCertSha256: String? = null,
        displayHost: String = "",
        displayPort: Int = 0,
        // See [connectProxmoxConsole]'s onPinCaptured doc — same contract.
        onPinCaptured: (() -> Unit)? = null,
        listener: ConsoleEventListener? = null
    ): ConsoleConnection? = withContext(Dispatchers.IO) {
        activeListener = listener
        var connectionHandedOff = false
        try {
            Logger.i(TAG, "Connecting to Xen Orchestra console: $vmName")

            // XO exposes exactly one console transport, but it still goes
            // through the strategy chain so every connector shares the same
            // ranked-candidates model and attempt-progress reporting (PLAN 13).
            val xoChain = ConsoleStrategyChain(
                listOf<ConsoleStrategy<String>>(
                    object : ConsoleStrategy<String> {
                        override val name = "xo-websocket"
                        override suspend fun resolve(): String = client.getConsoleWebSocketUrl(vmId)
                            ?: throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_no_console_url))
                    }
                ),
                onAttempt = { listener?.onStrategyAttempt(it) }
            )
            val consoleUrl = try {
                xoChain.resolve()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "All Xen Orchestra console strategies exhausted for $vmName", e)
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_xo_url))
                return@withContext null
            }

            // XO hands back a URL carrying the session token in its query string.
            Logger.d(TAG, "Got XO console URL: ${Logger.urlForLogging(consoleUrl)}")

            // Create WebSocket client with XO protocol (raw bytes).
            // `verifySsl` + `pinnedCertSha256` from the caller; previously
            // both hardcoded `false`/null.
            webSocketClient = ConsoleWebSocketClient(
                verifySsl = verifySsl,
                protocol = ConsoleWebSocketClient.ConsoleProtocol.XO,
                pinnedCertSha256 = pinnedCertSha256,
                displayHost = displayHost,
                displayPort = displayPort,
                onPinCaptured = onPinCaptured,
                uiTextResolver = uiTextResolver
            )
            val xoClient = webSocketClient ?: run {
                Logger.e(TAG, "WebSocket client not initialized")
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_ws_init))
                return@withContext null
            }

            // Connect with auth token
            val headers = mapOf(
                "Authorization" to "Bearer ${client.getAuthToken()}"
            )

            val connected = xoClient.connect(
                consoleUrl,
                headers,
                object : ConsoleConnectionListener {
                    override fun onConnected() {
                        Logger.i(TAG, "Xen Orchestra console connected")
                        activeListener?.onConnected(vmName)
                    }

                    override fun onDisconnected(reason: String) {
                        Logger.i(TAG, "Xen Orchestra console disconnected: $reason")
                        activeListener?.onDisconnected(reason)
                    }

                    override fun onError(error: Throwable) {
                        Logger.e(TAG, "Xen Orchestra console WebSocket error: ${error.message}")
                        activeListener?.onError(error.message ?: uiTextResolver.uiText(R.string.err_hv_unknown_error))
                    }
                }
            )

            if (!connected) {
                Logger.e(TAG, "Xen Orchestra WebSocket connect returned false for $vmName")
                return@withContext null
            }
            if (!xoClient.awaitConnected()) {
                return@withContext null
            }

            val inputStream = xoClient.getInputStream()
            val outputStream = xoClient.getOutputStream()

            if (inputStream == null || outputStream == null) {
                listener?.onError(uiTextResolver.uiText(R.string.err_hv_streams))
                return@withContext null
            }

            // Xen Orchestra's /api/console/{vmId} endpoint is a noVNC-style
            // proxy that carries raw RFB (VNC) frames — the same wire format
            // XCP-ng's `rfb` protocol delivers.  Auth for the console stream
            // is by Bearer token in the HTTP-upgrade headers (already set
            // above); the RFB handshake itself negotiates security type
            // "None", so no VNC password is required.
            // consoleMode=false → ClientInit shared=1 for shared graphical access.
            val rfbClient = RfbClient(
                inputStream,
                outputStream,
                vncPassword = "",
                consoleMode = false,
                uiTextResolver = uiTextResolver,
                errorMessageMapper = { error ->
                    io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(application, "VNC", error).userMessage
                }
            )
            activeRfbClient = rfbClient
            val connection = ConsoleConnection.Graphical(
                vmName = vmName,
                hypervisorType = HypervisorType.XEN_ORCHESTRA,
                rfbClient = rfbClient
            )
            connectionHandedOff = true
            connection
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to connect XO console", e)
            val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "Console",
                e
            ).userMessage
            listener?.onError(friendly)
            null
        } finally {
            if (!connectionHandedOff) cleanupFailedConnection()
        }
    }

    /**
     * VNC fallback after a WebSocket-level serial error.
     *
     * Called from the IO scope when Proxmox termproxy accepted the connection
     * but then sent "unable to find serial interface" as a data frame. We get
     * a vncproxy ticket and re-wire the terminal bridge to the new WebSocket.
     */
    private suspend fun retryProxmoxWithVnc() {
        val client = proxmoxVncFallbackClient ?: run {
            Logger.e(TAG, "VNC fallback: no stored Proxmox client — cannot retry")
            activeListener?.onError(uiTextResolver.uiText(R.string.err_hv_serial_lost))
            return
        }
        val node = proxmoxVncFallbackNode
        val vmid = proxmoxVncFallbackVmid
        val vmName = proxmoxVncFallbackVmName
        val type = proxmoxVncFallbackType
        val verifySsl = proxmoxVncFallbackVerifySsl
        val pinnedCert = proxmoxVncFallbackPinnedCert
        val displayHost = proxmoxVncFallbackDisplayHost
        val displayPort = proxmoxVncFallbackDisplayPort

        Logger.i(TAG, "VNC fallback: requesting vncproxy ticket for $vmName")
        var vncFailure: String? = null
        val vnc = try {
            client.getVNCProxy(node, vmid, type)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "VNC fallback: getVNCProxy threw", e)
            vncFailure = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "VNC",
                e
            ).userMessage
            null
        }
        if (vnc == null) {
            Logger.e(TAG, "VNC fallback: vncproxy returned null for $vmName")
            activeListener?.onError(
                (vncFailure?.let { uiTextResolver.uiText(R.string.err_hv_vnc_fallback_failed, it) } ?: "") +
                    uiTextResolver.uiText(R.string.err_hv_no_serial)
            )
            return
        }

        Logger.d(TAG, "VNC fallback: got vncproxy ticket for $vmName — connecting")
        // Gate that completes when the WebSocket actually opens (or fails):
        // the UI must only switch to graphical mode once the transport is up.
        val opened = CompletableDeferred<Unit>()
        val headers = client.consoleAuthHeaders()
        val wsListener = object : ConsoleConnectionListener {
            override fun onConnected() {
                opened.complete(Unit)
            }

            override fun onDisconnected(reason: String) {
                Logger.i(TAG, "VNC fallback disconnected: $reason")
                // Same rejected-resize recovery as the direct vncproxy path above —
                // this WebSocket is also PROXMOX_VNC once the serial fallback lands here.
                if (activeRfbClient?.closedByResize == true && resizeReconnectAttempted.not()) {
                    resizeReconnectAttempted = true
                    Logger.i(TAG, "Proxmox VNC (fallback) closed after a rejected resize — reconnecting without resize")
                    scope.launch { reconnectGraphicalWithoutResize(activeListener) }
                    return
                }
                activeListener?.onDisconnected(reason)
            }

            override fun onError(error: Throwable) {
                Logger.e(TAG, "VNC fallback WebSocket error", error)
                // Before open: fail the gate so the awaiting coroutine reports it.
                // After open: forward to the UI listener as a live-session error,
                // classified the same way as the primary onError() above (item 4).
                if (!opened.completeExceptionally(error)) {
                    val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                        application,
                        "VNC",
                        error
                    ).userMessage
                    activeListener?.onError(friendly)
                }
            }
        }
        try {
            // vnc.termproxyTicket is the vncproxy ticket — used as the
            // VNC Auth password in the RFB handshake (security type 2).
            // consoleMode=false: shared access (ClientInit shared=1) for graphical VNC.
            val (rfbClient, ws) = VncDirectConnector.connectWss(
                url = vnc.websocketUrl,
                password = vnc.termproxyTicket,
                headers = headers,
                verifySsl = verifySsl,
                pinnedCertSha256 = pinnedCert,
                displayHost = displayHost,
                displayPort = displayPort,
                consoleMode = false,
                protocol = ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_VNC,
                // onClientReady fires right after construction, before the
                // handshake — assigning webSocketClient here (instead of only
                // after connectWss returns below) means onPinCaptured below
                // reads the correct, current client via getCapturedCertSha256()
                // even though the pin is captured mid-handshake, well before
                // this call returns.
                onClientReady = { webSocketClient = it },
                onPinCaptured = proxmoxVncFallbackOnPinCaptured,
                listener = wsListener,
                uiTextResolver = uiTextResolver,
                errorMessageMapper = { error ->
                    io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(application, "VNC", error).userMessage
                }
            )
            webSocketClient = ws
            opened.await()
            Logger.i(TAG, "VNC fallback connected for $vmName")
            activeRfbClient = rfbClient
            val graphical = ConsoleConnection.Graphical(
                vmName = vmName,
                hypervisorType = HypervisorType.PROXMOX,
                rfbClient = rfbClient
            )
            // Notify the UI to show the serial-unavailable banner before
            // switching to VNC console mode.
            activeListener?.onSerialConsoleUnavailable()
            activeListener?.onConnected(vmName)
            activeListener?.onSwitchToGraphical(graphical)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "VNC fallback: connect failed for $vmName", e)
            // The open gate can fail after `webSocketClient = ws`, which leaves a
            // live OkHttp WebSocket (and its pipes and keepalive thread) attached
            // with nobody to close it — the session is already reported as failed.
            try {
                webSocketClient?.disconnect()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("HypervisorConsoleManager", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            webSocketClient = null
            val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "VNC",
                e
            ).userMessage
            activeListener?.onError(uiTextResolver.uiText(R.string.err_hv_vnc_fallback_connect, vmName, friendly))
        }
    }

    /**
     * Reconnect the graphical console without sending SetDesktopSize.
     *
     * Called after the VNC server closes the connection in response to a resize
     * request it cannot service (e.g. older Proxmox vncproxy rejects
     * ExtendedDesktopSize reason=1 status=3 and then closes the WebSocket).
     *
     * Requests a fresh VNC ticket from Proxmox, tears down the old WebSocket
     * (without erasing stored session state), creates a new [RfbClient] with
     * [RfbClient.canRequestResize] = false, and fires
     * [ConsoleEventListener.onSwitchToGraphical] so the UI re-enters graphical
     * mode seamlessly.
     *
     * Only Proxmox VNC is supported — XCP-ng and Xen Orchestra use text consoles.
     * A null [proxmoxVncFallbackClient] means the session state was lost; the
     * listener receives an error in that case.
     */
    suspend fun reconnectGraphicalWithoutResize(listener: ConsoleEventListener?) {
        activeListener = listener
        val client = proxmoxVncFallbackClient ?: run {
            Logger.e(TAG, "reconnectGraphicalWithoutResize: no stored Proxmox client")
            activeListener?.onError(uiTextResolver.uiText(R.string.err_hv_reconnect_lost))
            return
        }
        val node = proxmoxVncFallbackNode
        val vmid = proxmoxVncFallbackVmid
        val vmName = proxmoxVncFallbackVmName
        val type = proxmoxVncFallbackType
        val verifySsl = proxmoxVncFallbackVerifySsl
        val pinnedCert = proxmoxVncFallbackPinnedCert
        val displayHost = proxmoxVncFallbackDisplayHost
        val displayPort = proxmoxVncFallbackDisplayPort

        // Tear down the old WebSocket without erasing the fallback params —
        // we still need them if the reconnect itself fails and the user retries.
        activeRfbClient?.stop()
        activeRfbClient = null
        webSocketClient?.disconnect()
        webSocketClient = null

        Logger.i(TAG, "reconnectGraphicalWithoutResize: requesting fresh vncproxy ticket for $vmName")
        val vnc = try {
            withContext(Dispatchers.IO) { client.getVNCProxy(node, vmid, type) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "reconnectGraphicalWithoutResize: getVNCProxy threw", e)
            activeListener?.onError(uiTextResolver.uiText(R.string.err_hv_reconnect_no_new_ticket))
            return
        }
        if (vnc == null) {
            Logger.e(TAG, "reconnectGraphicalWithoutResize: vncproxy returned null for $vmName")
            activeListener?.onError(uiTextResolver.uiText(R.string.err_hv_reconnect_no_ticket))
            return
        }

        // Gate that completes when the WebSocket actually opens (or fails):
        // the UI must only re-enter graphical mode once the transport is up.
        val opened = CompletableDeferred<Unit>()
        val headers = client.consoleAuthHeaders()
        val wsListener = object : ConsoleConnectionListener {
            override fun onConnected() {
                opened.complete(Unit)
            }

            override fun onDisconnected(reason: String) {
                Logger.i(TAG, "reconnectGraphicalWithoutResize: disconnected ($reason)")
                activeListener?.onDisconnected(reason)
            }

            override fun onError(error: Throwable) {
                Logger.e(TAG, "reconnectGraphicalWithoutResize: WebSocket error", error)
                // Before open: fail the gate so the awaiting coroutine reports it.
                // After open: forward to the UI listener as a live-session error,
                // classified the same way as the primary onError() above (item 4)
                // rather than a generic mapped message.
                if (!opened.completeExceptionally(error)) {
                    val msg = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                        application,
                        "VNC",
                        error
                    ).userMessage
                    activeListener?.onError(msg)
                }
            }
        }
        try {
            val (rfbClient, ws) = VncDirectConnector.connectWss(
                url = vnc.websocketUrl,
                password = vnc.termproxyTicket,
                headers = headers,
                verifySsl = verifySsl,
                pinnedCertSha256 = pinnedCert,
                displayHost = displayHost,
                displayPort = displayPort,
                consoleMode = false,
                protocol = ConsoleWebSocketClient.ConsoleProtocol.PROXMOX_VNC,
                // Same early-assignment reasoning as retryProxmoxWithVnc above.
                onClientReady = { webSocketClient = it },
                onPinCaptured = proxmoxVncFallbackOnPinCaptured,
                listener = wsListener,
                uiTextResolver = uiTextResolver,
                errorMessageMapper = { error ->
                    io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(application, "VNC", error).userMessage
                }
            )
            webSocketClient = ws
            opened.await()
            Logger.i(TAG, "reconnectGraphicalWithoutResize: WebSocket connected for $vmName")
            // Server rejected resize on the previous connection — suppress
            // SetDesktopSize entirely so this reconnect stays stable.
            rfbClient.canRequestResize = false
            activeRfbClient = rfbClient
            val graphical = ConsoleConnection.Graphical(
                vmName = vmName,
                hypervisorType = HypervisorType.PROXMOX,
                rfbClient = rfbClient
            )
            activeListener?.onConnected(vmName)
            activeListener?.onSwitchToGraphical(graphical)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "reconnectGraphicalWithoutResize: connect failed for $vmName", e)
            // Same leak as the VNC fallback path: a failure after the assignment
            // above leaves a connected WebSocket nobody owns.
            try {
                webSocketClient?.disconnect()
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("HypervisorConsoleManager", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            webSocketClient = null
            val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                application,
                "VNC",
                e
            ).userMessage
            activeListener?.onError(friendly)
        }
    }

    /**
     * Wire a text console connection to TermuxBridge for terminal display.
     * Only valid for [ConsoleConnection.Text]; graphical consoles use [RfbClient] directly.
     */
    fun wireToTerminal(connection: ConsoleConnection.Text, bridge: TermuxBridge) {
        termuxBridge = bridge
        bridge.connect(connection.inputStream, connection.outputStream)
        Logger.i(TAG, "Console wired to terminal for ${connection.vmName}")
    }

    /**
     * Get WebSocket client for sending control messages (resize, etc.)
     */
    fun getWebSocketClient(): ConsoleWebSocketClient? = webSocketClient

    /**
     * The SHA-256 of the TLS certificate captured by the currently-active
     * [webSocketClient] (primary connect, VNC fallback, or rejected-resize
     * reconnect — whichever is live right now), or null if none was
     * captured (e.g. cleartext, or a pin was already enforced with no
     * change). Callers normally don't need to poll this directly — read it
     * from inside the `onPinCaptured` callback passed to [connectProxmoxConsole]
     * / [connectXCPngConsole] / [connectXenOrchestraConsole], which fires the
     * instant it's available.
     */
    fun getCapturedCertSha256(): String? = webSocketClient?.getCapturedCertSha256()

    /**
     * Detach the currently registered [ConsoleEventListener] without tearing
     * down the console connection itself.
     *
     * Callers (XCPngManagerActivity, ProxmoxManagerActivity) MUST invoke this
     * from `onDestroy()`. This manager's WebSocket callback objects live for
     * as long as the underlying transport (or a pending async fallback/
     * reconnect such as [retryProxmoxWithVnc] or [reconnectGraphicalWithoutResize])
     * is running — independent of the Activity's own lifecycle — so without an
     * explicit detach, [activeListener] (typically the Activity itself, or a
     * lambda/anonymous object capturing it) is kept reachable, and the
     * Activity leaks for as long as that session lasts.
     */
    fun detachListener() {
        activeListener = null
    }

    private fun cleanupFailedConnection() {
        activeListener = null
        activeRfbClient?.stop()
        activeRfbClient = null
        webSocketClient?.disconnect()
        webSocketClient = null
    }

    /**
     * Disconnect console
     */
    fun disconnect() {
        Logger.i(TAG, "Disconnecting console")
        // cancelChildren, not cancel: disconnect() also re-arms vncFallbackStarted
        // for reuse, but a fully-cancelled scope never runs another launch — a
        // reused manager's serial→VNC fallback would silently never fire.
        scope.coroutineContext[Job]?.cancelChildren()
        // Stop the RFB reader thread BEFORE closing the WebSocket pipe.
        // Without this, the reader sees IOException "Pipe closed" while
        // running=true and logs a spurious E/ error on every user-initiated close.
        activeRfbClient?.stop()
        activeRfbClient = null
        termuxBridge?.disconnect()
        webSocketClient?.disconnect()
        termuxBridge = null
        webSocketClient = null
        proxmoxVncFallbackClient = null
        // Rearm the fallback so the next connect() on this manager can still
        // switch to vncproxy when its serial console is missing too.
        vncFallbackStarted = false
        activeListener = null
    }

    /**
     * Check if connected
     */
    fun isConnected(): Boolean = webSocketClient?.isConnected() == true
}

/**
 * Listener for console events fired by [HypervisorConsoleManager].
 */
interface ConsoleEventListener {
    fun onConnected(vmName: String)
    fun onDisconnected(reason: String)
    fun onError(message: String)

    /**
     * Called immediately before falling back to VNC console mode because the VM
     * has no serial device configured.  The UI should show a dismissible banner:
     *
     *   "Serial console unavailable — VM has no serial device.
     *    Add serial0: socket in Proxmox → VM Hardware, then reboot the VM.
     *    Falling back to VNC console mode."
     *
     * Default no-op so callers that never encounter this path need not change.
     */
    fun onSerialConsoleUnavailable() {}

    /**
     * Called just before each console strategy attempt with the internal
     * strategy name (see [HypervisorConsoleManager.strategyLabel] for the
     * user-facing mapping). This is low-key progress for the single connect
     * spinner — the UI may update its spinner text; it must never surface a
     * per-strategy failure as an error. Default no-op.
     */
    fun onStrategyAttempt(strategyName: String) {}

    /**
     * Called when a text console falls back to a graphical (VNC/RFB) console
     * mid-session (e.g. Proxmox termproxy reports no serial interface after
     * the WebSocket is already open).
     *
     * The caller should attach a [io.github.tabssh.hypervisor.vnc.console.VncConsoleChannel]
     * to the RfbClient for keyboard input, keep the custom keyboard bar visible,
     * and call [HypervisorConsoleManager.ConsoleConnection.Graphical.rfbClient]`.start()`.
     *
     * Default no-op so existing callers that never use VNC don't need to change.
     */
    fun onSwitchToGraphical(connection: HypervisorConsoleManager.ConsoleConnection.Graphical) {}
}
