package io.github.tabssh.ssh.connection

import com.jcraft.jsch.*
import io.github.tabssh.network.NetworkAwareReconnector
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.NetworkRoute
import io.github.tabssh.storage.database.entities.NetworkRouteType
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.ssh.forwarding.X11NoServerException
import io.github.tabssh.ssh.forwarding.X11Proxy
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.ConnectException

/**
 * Detailed error information for SSH connection failures
 */
data class SSHConnectionErrorInfo(
    val errorType: String,
    val userMessage: String,
    val technicalDetails: String,
    val possibleSolutions: List<String>,
    val exception: Exception?
)

/**
 * Represents a single SSH connection with its session and channels
 */
class SSHConnection(
    val profile: ConnectionProfile,
    private val scope: CoroutineScope,
    internal val context: android.content.Context
) {
    /**
     * True when this connection was created by [SSHSessionManager.connectForMonitoring]
     * rather than [SSHSessionManager.connectToServer].
     *
     * Monitoring connections are invisible to the session notification layer:
     * [SSHConnectionService] skips [renderHostNotification] for any profile ID
     * whose live [SSHConnection] has this flag set.  The flag is cleared to false
     * when [connectToServer] promotes an existing monitoring connection to a full
     * terminal session so the notification appears at the right moment.
     */
    @Volatile var isMonitoringOnly: Boolean = false

    /**
     * Last terminal title parsed by Termux from the OSC 0/1/2 escape
     * sequences (the value most shells set on every prompt — e.g.
     * `user@host:cwd`). Set by [SSHTab] from its TermuxBridgeListener.
     * Read by the foreground service when rebuilding per-host
     * notification text.
     */
    @Volatile var terminalTitle: String? = null

    /**
     * Optional callback fired when host-level metadata that the
     * notification depends on (terminal title, …) changes after
     * connect. Wired by [SSHSessionManager] so the service-side
     * listener can rebuild the per-host notification without a
     * dedicated event type.
     */
    var metadataChangedCallback: (() -> Unit)? = null

    /**
     * Notify metadata-change listeners. Cheap, idempotent — the service
     * just re-renders the per-host notification using the latest
     * `terminalTitle`.
     */
    fun notifyMetadataChanged() {
        try { metadataChangedCallback?.invoke() } catch (e: Exception) { Logger.d("SSHConnection", "notifyMetadataChanged failed: ${e.javaClass.simpleName}: ${e.message}") }
    }
    // The JSch session and every channel/proxy hung off it are created on the
    // connect coroutine (Dispatchers.IO) and read/torn down from the UI thread,
    // the reconnector, and the disconnect path — all of which are different
    // threads. Without @Volatile a stale non-null session can be observed after
    // disconnect() nulled it, and teardown silently skips the real object.
    @Volatile
    private var session: Session? = null

    @Volatile
    private var authDrop = AuthDropDetector()

    // In-module accessor for the underlying JSch session. Collaborators that
    // must open their own channels on the same authenticated connection
    // (SCPClient, HistoryFetcher, MoshHandoff, PortForwardingManager) reach the
    // session through this instead of reflecting on the private field — the old
    // getDeclaredField("session") trick silently returned null under R8 field
    // renaming in release builds and had no compile-time signal if the field
    // was renamed. `internal` keeps it off the public API surface.
    internal fun jschSession(): Session? = session

    // Issue #37 — May hold either a `ChannelShell` (the default — login
    // shell) or a `ChannelExec` (when `profile.remoteCommand` is set, for
    // hosts like shell.sourceforge.net that need an explicit `create`).
    // We'd love to type this as `ChannelSession` (which is the JSch parent
    // of both) but that class is **package-private** in JSch — referenced
    // from outside the JSch package it fails to resolve. So we use the
    // public `Channel` base type and dispatch on the concrete subclass at
    // call sites that need session-only methods (see `resizeActiveChannelPty`).
    @Volatile
    private var shellChannel: Channel? = null

    // Raw JSch piped streams for the active shellChannel, captured BEFORE
    // Channel.connect() to satisfy JSch's ordering requirement. Every reader
    // (Termux bridge, SSHTab wiring, remote exec pump) goes through
    // getInputStream()/getOutputStream() below and receives the counting
    // wrapper backed by these refs — so the raw stream is fetched exactly
    // once per channel lifetime and JSch never emits the "getInputStream()
    // should be called before connect()" warning on a second access.
    @Volatile
    private var shellChannelRawIn: InputStream? = null
    @Volatile
    private var shellChannelRawOut: OutputStream? = null
    // Last observed shell channel exit-status (0 = clean `exit`, -1 = no
    // exit-status message, e.g. abrupt drop). Captured at channel close
    // because `shellChannel` is nulled before the DISCONNECTED state
    // observer reads it — without this snapshot the reconnect-prompt
    // gate always saw -1 and prompted even on a clean `exit`.
    @Volatile private var lastShellExitStatus: Int = -1
    /** Set by [markIntentionalClose] to suppress the reconnect dialog. */
    @Volatile private var intentionalClose: Boolean = false
    // Issue #163 — track every channel we've opened on this Session so that
    // (a) multiple tabs can each hold their own ChannelShell against one
    // Session (real multiplexing — opening the same profile twice no longer
    // returns the same stream pair), and (b) `disconnect()` can tear them
    // all down together. The legacy `shellChannel` field above is now the
    // most-recently-opened channel; legacy callers that don't know about
    // multi-tab (e.g. SFTP path, TabTerminalActivity's getOutputStream
    // shortcut) get the active tab's stream as long as the active tab was
    // the last to call openShellChannel — which is true in practice because
    // the user always activates the tab they just opened.
    private val openChannels: MutableSet<Channel> =
        java.util.Collections.synchronizedSet(mutableSetOf())
    @Volatile
    private var sftpChannel: ChannelSftp? = null
    @Volatile
    private var jumpHostSession: Session? = null
    @Volatile
    private var jumpHostLocalPort: Int = 0

    /**
     * Routing & Forwarding — the effective NetworkRoute this connect() resolved
     * (per-connection route, global default, or a back-compat route synthesized
     * from the legacy inline proxy columns). Null = direct connection. Populated
     * by [resolveEffectiveRoute] before jump-host / proxy setup, so both read
     * from the route instead of the legacy `profile.proxy*` columns.
     */
    @Volatile
    private var resolvedRoute: io.github.tabssh.storage.database.entities.NetworkRoute? = null

    /** Minimum connect budget for a built-in Tor route, which has to build a circuit first. */
    private val TOR_MIN_CONNECT_TIMEOUT_MS = 60_000

    /** Loopback SOCKS port for a built-in Tor route (0 = not started). */
    @Volatile
    private var resolvedTorPort: Int = 0
    private val torUsageOwner = Any()
    // X11 forwarding proxy — non-null only while x11Forwarding is active
    @Volatile
    private var x11Proxy: X11Proxy? = null

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _detailedError = MutableStateFlow<SSHConnectionErrorInfo?>(null)
    val detailedError: StateFlow<SSHConnectionErrorInfo?> = _detailedError.asStateFlow()

    private val _bytesTransferred = MutableStateFlow(0L)
    val bytesTransferred: StateFlow<Long> = _bytesTransferred.asStateFlow()

    // Non-fatal advisory messages (e.g. X11 server not found). Observers can
    // show a Snackbar or Toast without treating the event as a connection failure.
    private val _warnings = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val warnings: SharedFlow<String> = _warnings.asSharedFlow()

    @Volatile
    private var connectJob: Job? = null

    // Auto-reconnect should only fire after a session has been *established*
    // and then dropped — not on initial-connect failures (host unreachable,
    // wrong port, …). Without this gate the reconnect loop runs in the
    // background after the activity has bailed.
    @Volatile
    private var hadSuccessfulConnect = false
    // wall-clock ms at last successful connect
    @Volatile
    private var sessionStartMs: Long = 0

    // Network-aware reconnector — pauses when the device is offline, wakes
    // immediately when the link returns, falls back to a 5-minute poll.
    // null until the first successful connect (same guard as hadSuccessfulConnect).
    @Volatile
    private var reconnector: NetworkAwareReconnector? = null

    // CopyOnWriteArrayList: addConnectionListener may be called from UI
    // while notifyListeners iterates from the SSH connect/disconnect
    // coroutines (Dispatchers.IO). A plain ArrayList would risk
    // ConcurrentModificationException and lost updates.
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<ConnectionListener>()

    // Host key verification
    private val hostKeyVerifier = HostKeyVerifier(context)
    // Assigned from the UI thread before connect(), invoked from JSch's
    // verification callback on the connect coroutine — @Volatile so the
    // callback is guaranteed visible and a host-key prompt is never skipped.
    @Volatile
    var hostKeyChangedCallback: ((HostKeyChangedInfo) -> HostKeyAction)? = null
    @Volatile
    var newHostKeyCallback: ((NewHostKeyInfo) -> HostKeyAction)? = null

    // Last decision returned from the HostKeyRepository.check() callback path.
    // UserInfo.promptYesNo() consults this so it never fires a second dialog
    // for the same host (Issues #33 / #34).
    // @Volatile: written from the connect coroutine on Dispatchers.IO,
    // read from JSch's UserInfo callbacks that fire on JSch's internal
    // worker thread.
    @Volatile
    private var lastHostKeyDecision: HostKeyAction? = null

    // Cached resolved identity (loaded on connect).
    // @Volatile: written from the connect coroutine on Dispatchers.IO,
    // read from JSch UserInfo callbacks and from disconnect() which can
    // be called from either Main or IO.
    @Volatile
    private var resolvedIdentity: io.github.tabssh.storage.database.entities.Identity? = null

    // The user the server is actually logged in as: a linked identity's non-blank username wins over the
    // connection's own User. Every diagnostic names this user so the log matches what the host sees.
    val loginUser: String
        get() = resolvedIdentity?.username?.takeIf { it.isNotBlank() } ?: profile.username

    // Cached password for UserInfo callbacks (set during setupAuthentication).
    // @Volatile: written on the connect coroutine (IO), read by JSch's
    // UserInfo callbacks on JSch's worker thread, cleared from disconnect()
    // and clearCachedCredentials() which can race with the JSch reads.
    @Volatile
    private var cachedPassword: String? = null
    // True once a stored key was handed to JSch for this attempt, so a failed login can say the key was the thing refused.
    private var keyOfferedToServer = false

    // Cached passphrase for encrypted SSH keys. Same threading constraints
    // as cachedPassword.
    @Volatile
    private var cachedPassphrase: String? = null

    val id: String = profile.id
    val displayName: String = profile.getDisplayName()

    init {
        Logger.d("SSHConnection", "Created connection for ${profile.getDisplayName()}")
    }
    
    /**
     * Connect to the SSH server.
     *
     * This is safe to call both from user UI actions and from the
     * [NetworkAwareReconnector]. When called from user code directly,
     * [NetworkAwareReconnector.onUserInitiated] is called first to cancel
     * any pending backoff timer so the user is never blocked.
     */
    suspend fun connect(): Boolean = withContext(connectDispatcher) {
        // If this is a direct user-driven call (not from the reconnector),
        // cancel any pending retry timer so we connect immediately.
        reconnector?.onUserInitiated()

        // Trust the JSch session over our state field — after a remote-side
        // EOF the JSch session tears down without our DISCONNECTED transition
        // firing, leaving _connectionState stuck at CONNECTED. If the session
        // is actually dead, fall through and reconnect.
        val sessionAlive = session?.isConnected == true
        if (_connectionState.value.isActive() && sessionAlive) {
            Logger.w("SSHConnection", "Connection already active: ${_connectionState.value}")
            return@withContext true
        }
        if (!sessionAlive && _connectionState.value.isActive()) {
            Logger.i("SSHConnection", "State was ${_connectionState.value} but JSch session is dead — reconnecting")
            _connectionState.value = ConnectionState.DISCONNECTED
        }

        connectJob?.cancel()
        connectJob = scope.launch(connectDispatcher) {
            try {
                _connectionState.value = ConnectionState.CONNECTING
                _errorMessage.value = null
                notifyListeners { onConnecting(id) }

                // Resolve linked identity if set (for effective username/credentials).
                // P1 fix: use safe-call instead of `profile.identityId!!`. Even
                // though we just null-checked on the previous line, the field
                // is a `var`/Room-loaded value and a stale flow emission could
                // (in theory) deliver a profile whose identityId became null
                // between the guard and the bang — easier to just read the
                // field once into a local val and route through that.
                val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
                Logger.d("SSHConnection", "Profile identityId: ${profile.identityId}")
                val identityId = profile.identityId
                resolvedIdentity = if (identityId != null) {
                    try {
                        val identity = app?.database?.identityDao()?.getIdentityById(identityId)
                        if (identity != null) {
                            Logger.i("SSHConnection", "Using identity '${identity.name}' (keyId=${identity.keyId}, authType=${identity.authType})")
                        } else {
                            Logger.w("SSHConnection", "Identity not found in DB for id: $identityId")
                        }
                        identity
                    } catch (e: Exception) {
                        Logger.w("SSHConnection", "Error loading linked identity", e)
                        null
                    }
                } else {
                    Logger.d("SSHConnection", "No identity linked to this connection")
                    null
                }

                // Use identity username if available and non-blank, otherwise profile username
                val effectiveUsername = loginUser

                // Issue #12 — wall-clock timing so a slow-connect report shows
                // exactly which phase ate the seconds (DNS, kex, auth, etc.).
                // Each step logs delta-since-previous; the connect-end log
                // includes total. Cheap enough to leave on permanently.
                val t0 = System.currentTimeMillis()
                var tPrev = t0
                fun stepDone(step: String) {
                    val now = System.currentTimeMillis()
                    Logger.i("SSHConnection", "TIMING ${profile.host}: $step took ${now - tPrev} ms (total ${now - t0} ms)")
                    tPrev = now
                }

                Logger.i("SSHConnection", "STEP 1: Starting connection to ${profile.host}:${profile.port} as $effectiveUsername")
                Logger.logHostEvent(profile.id, effectiveUsername, profile.host, profile.port, "INFO", "Connecting")

                // Execute port knock sequence if enabled
                Logger.d("SSHConnection", "STEP 2: Checking port knock configuration")
                executePortKnockIfEnabled()
                stepDone("port-knock")

                // Create JSch session with host key verification
                Logger.d("SSHConnection", "STEP 3: Creating JSch session")
                val jsch = JSch()

                // Set custom host key repository for database-backed verification
                Logger.d("SSHConnection", "STEP 4: Setting up host key verifier")
                jsch.hostKeyRepository = hostKeyVerifier

                // Configure host key changed callback
                hostKeyVerifier.setHostKeyChangedCallback { info ->
                    Logger.w("SSHConnection", "⚠️ Host key CHANGED verification triggered for ${info.hostname}")
                    val action = hostKeyChangedCallback?.invoke(info) ?: HostKeyAction.REJECT_CONNECTION
                    lastHostKeyDecision = action
                    action
                }

                // Configure new host key callback
                hostKeyVerifier.setNewHostKeyCallback { info ->
                    Logger.i("SSHConnection", "🆕 New host key verification triggered for ${info.hostname}")
                    val action = newHostKeyCallback?.invoke(info) ?: HostKeyAction.REJECT_CONNECTION
                    lastHostKeyDecision = action
                    action
                }

                // Routing & Forwarding — resolve the effective route (per-conn
                // route, global default, or legacy inline proxy) once, so both
                // jump-host and HTTP/SOCKS setup below read from it.
                resolveEffectiveRoute(app)
                stepDone("route-resolve")

                // Setup jump host if configured
                Logger.d("SSHConnection", "STEP 5: Checking jump host configuration")
                // Issue #12 — pass stepDone through so setupJumpHost emits
                // TIMING lines for its internal sub-phases (session-create,
                // config, auth-prep, connect, port-forward-setup). Without
                // this, a 13s jump-host connect showed up as a single opaque
                // "jump-host-setup" line with no way to tell whether the
                // bastion's kex, its auth, or the direct-tcpip channel to
                // the target was the culprit.
                val jumpHostPort = setupJumpHost(jsch) { step -> stepDone(step) }

                // Create main session - connect through jump host if configured
                Logger.d("SSHConnection", "STEP 6: Creating SSH session")
                // Resolved once here so the silent-retry path reuses the exact
                // same literal — re-passing profile.host would lose forced
                // ipv4/ipv6 resolution on the retry (K3).
                val resolvedTargetHost = if (jumpHostPort == null) {
                    resolveHostForIpMode(profile.host, profile.ipMode)
                } else {
                    null
                }
                val newSession = if (jumpHostPort != null) {
                    Logger.i("SSHConnection", "Connecting to target through jump host on localhost:$jumpHostPort as $effectiveUsername")
                    val tunnelSession = jsch.getSession(effectiveUsername, "localhost", jumpHostPort)
                    // Store the host key under the real target hostname (not localhost:ephemeralPort)
                    // so "Accept & save" persists across reconnects that use different tunnel ports.
                    tunnelSession.setHostKeyAlias(targetHostKeyAlias())
                    tunnelSession
                } else {
                    val resolved = resolvedTargetHost ?: profile.host
                    Logger.i("SSHConnection", "Direct connection to $resolved (host=${profile.host}, ipMode=${profile.ipMode}):${profile.port} as $effectiveUsername")
                    // Issue #12 — TimingSocketFactory logs DNS + per-address
                    // TCP connect timing and falls back across all resolved
                    // addresses (JSch's default path tries only the first).
                    // Not set on tunnel sessions above: those connect to
                    // localhost where neither timing nor fallback matters.
                    jsch.getSession(effectiveUsername, resolved, profile.port).also {
                        it.setSocketFactory(
                            TimingSocketFactory(profile.ipMode, profile.connectTimeout * 1000)
                        )
                    }
                }
                authDrop = AuthDropDetector()
                newSession.setLogger(authDrop)
                stepDone("dns+session-create")

                // Setup HTTP/SOCKS proxy if configured
                Logger.d("SSHConnection", "STEP 7: Checking proxy configuration")
                setupHttpSocksProxy(newSession)
                stepDone("http-socks-proxy-setup")

                // Configure session
                Logger.d("SSHConnection", "STEP 8: Configuring SSH session")
                configureSession(newSession)
                stepDone("configure-session")

                // Set timeout
                newSession.timeout = effectiveConnectTimeoutMs()
                Logger.d("SSHConnection", "Connection timeout set to ${effectiveConnectTimeoutMs() / 1000} seconds")

                // Wave 1.2 — env vars are applied at channel open (JSch's
                // setEnv lives on Channel, not Session). See openShellChannel().

                // Setup UserInfo for host key verification prompts
                Logger.d("SSHConnection", "STEP 8.5: Setting up UserInfo for host key prompts")
                setupUserInfo(newSession)
                stepDone("userinfo-setup")

                // Setup authentication BEFORE connecting
                Logger.i("SSHConnection", "STEP 9: Setting up authentication")
                val authMethod = resolvedIdentity?.authType ?: profile.authType
                Logger.logHostEvent(profile.id, effectiveUsername, profile.host, profile.port, "INFO", "Authenticating ($authMethod)")
                _connectionState.value = ConnectionState.AUTHENTICATING
                notifyListeners { onAuthenticating(id) }

                setupAuthentication(jsch, newSession)
                stepDone("auth-setup (key load/decrypt)")

                // Connect (this performs both connection AND authentication in one step).
                //
                // Issue #40: the very first connect() to a fresh host occasionally
                // fails with `java.io.IOException: End of IO Stream Read` thrown
                // from inside JSch's Session.connect(). The SSH server log shows
                // the password was accepted; the failure is on the JSch side
                // post-auth, before the session is fully marshalled. A second
                // attempt always succeeds because the host key is now in our
                // store so the kex phase finishes without the user dialog.
                //
                // Until the underlying race is rooted out, retry once silently
                // (after a short back-off) and only surface the error if the
                // second try also fails. Keeps the UX sane on first connect.
                Logger.i("SSHConnection", "STEP 10: Calling session.connect()")
                val activeSession = connectWithSilentRetry(jsch, newSession, jumpHostPort, effectiveUsername, resolvedTargetHost)
                session = activeSession
                stepDone("session.connect (TCP+kex+auth)")

                Logger.i("SSHConnection", "Successfully connected and authenticated to ${profile.host}")
                sessionStartMs = System.currentTimeMillis()
                Logger.logHostEvent(profile.id, effectiveUsername, profile.host, profile.port, "INFO", "Session started")

                // Issue #29 — apply port forwards parsed from `~/.ssh/config`
                // and stored in `advancedSettings` JSON. Without this, imported
                // configs with `LocalForward` / `RemoteForward` / `DynamicForward`
                // round-tripped fine but did nothing at connect time.
                applyAdvancedSettings(activeSession)
                stepDone("apply-advanced-settings")

                _connectionState.value = ConnectionState.CONNECTED
                hadSuccessfulConnect = true

                // First successful connect — create the reconnector and start
                // its network observer + poll loop. Subsequent successful
                // reconnects call onConnectionRestored() to reset the backoff.
                if (reconnector == null) {
                    val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
                    if (app != null) {
                        reconnector = NetworkAwareReconnector(
                            networkDetector = app.networkDetector,
                            scope = scope,
                            tag = "SSHConnection/${profile.id.take(8)}",
                            reconnect = { connect() },
                            enabled = { app.preferencesManager.isAutoReconnect() },
                        ).also { it.start() }
                    }
                } else {
                    reconnector?.onConnectionRestored()
                }

                notifyListeners { onConnected(id) }

                // Audit logging — best-effort, never break the SSH happy path.
                try {
                    val method = if (profile.keyId != null) "publickey" else "password"
                    app?.auditLogManager?.logAuthSuccess(profile, id, method)
                } catch (e: Exception) {
                    Logger.w("SSHConnection", "Audit log (authSuccess) failed: ${e.message}")
                }

                Logger.i("SSHConnection", "Connection complete to ${profile.host}")
                
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cooperative cancellation (activity torn down mid-connect) is
                // not a connection error — rethrow so the job actually cancels
                // instead of being reported to the user as a failure.
                throw e
            } catch (e: Exception) {
                Logger.e("SSHConnection", "Connection failed at some step", e)
                handleConnectionError(if (authDrop.dropped) AuthDroppedException(e) else e)
                return@launch
            }
        }

        connectJob?.join()
        return@withContext _connectionState.value == ConnectionState.CONNECTED
    }

    /**
     * Wrap [Session.connect] with a single silent retry on transient
     * post-auth IO errors (Issue #40). Returns the connected Session.
     *
     * The first attempt's `firstSession` is fully configured by the caller
     * (`configureSession`, `setupAuthentication`, `setupUserInfo`, etc.). The
     * retry creates a fresh session with the same configuration since JSch
     * sessions are not reusable after a failed `connect()`.
     */
    private suspend fun connectWithSilentRetry(
        jsch: JSch,
        firstSession: Session,
        jumpHostPort: Int?,
        effectiveUsername: String,
        resolvedTargetHost: String?
    ): Session {
        try {
            firstSession.connect()
            return firstSession
        } catch (e: java.io.IOException) {
            val msg = e.message.orEmpty()
            val isTransient = msg.contains("End of IO Stream Read", ignoreCase = true) ||
                              msg.contains("connection is closed by foreign host", ignoreCase = true)
            if (!isTransient) throw e
            Logger.w(
                "SSHConnection",
                "session.connect() hit transient IO error '$msg' — retrying once silently"
            )
        }

        // Brief back-off so any half-open server-side state can settle.
        delay(500)

        val retrySession = if (jumpHostPort != null) {
            jsch.getSession(effectiveUsername, "localhost", jumpHostPort).also {
                it.setHostKeyAlias(targetHostKeyAlias())
            }
        } else {
            // Issue #12 — same timing/fallback socket factory as the first
            // attempt so the retry path behaves identically. Reuse the host
            // literal resolved for the first attempt (forced ipv4/ipv6).
            jsch.getSession(effectiveUsername, resolvedTargetHost ?: profile.host, profile.port).also {
                it.setSocketFactory(
                    TimingSocketFactory(profile.ipMode, profile.connectTimeout * 1000)
                )
            }
        }
        setupHttpSocksProxy(retrySession)
        configureSession(retrySession)
        retrySession.timeout = effectiveConnectTimeoutMs()
        setupUserInfo(retrySession)
        retrySession.setLogger(authDrop)
        setupAuthentication(jsch, retrySession)
        retrySession.connect()
        Logger.i("SSHConnection", "Silent retry succeeded for ${profile.host}")
        return retrySession
    }

    /**
     * Host-key alias for the real target when connecting through a jump-host
     * tunnel. JSch appends "[host]:port" itself only when NO alias is set and
     * port != 22 — an explicit alias is used verbatim. A direct connect to a
     * non-22 target therefore stores under "[host]:port", so the tunnel path
     * must use the same form or the key lands under the bare hostname and the
     * user gets divergent known-hosts rows plus duplicate TOFU prompts (K2).
     */
    private fun targetHostKeyAlias(): String =
        if (profile.port != 22) "[${profile.host}]:${profile.port}" else profile.host

    /**
     * Issue #6 — pre-resolve [host] to a single literal address matching
     * the requested [mode] ("ipv4" / "ipv6"). On "auto" or DNS failure
     * the original host is returned verbatim. If no address of the
     * requested family is available we fall back to the other family
     * and surface a toast so the user knows ipMode was overridden.
     */
    private fun resolveHostForIpMode(host: String, mode: String): String {
        // Auto-detect when the host string is already a literal IP address:
        // ipv4 literal → force ipv4; ipv6 literal → force ipv6. This
        // prevents accidental AAAA lookups on "1.2.3.4" and the inverse on
        // bracketed IPv6 hosts, regardless of what mode the profile carries.
        val literalMode = literalIpMode(host)
        val effectiveMode = literalMode ?: mode
        if (effectiveMode == "auto") return host
        val all = try {
            java.net.InetAddress.getAllByName(host)
        } catch (e: Exception) {
            Logger.w("SSHConnection", "DNS lookup failed for $host (ipMode=$mode), passing through: ${e.message}")
            return host
        }
        val want4 = effectiveMode == "ipv4"
        all.firstOrNull { (it is java.net.Inet4Address) == want4 }
            ?.hostAddress?.let { return it }

        val fallback = all.firstOrNull()?.hostAddress ?: return host
        val msg = if (want4)
            context.getString(io.github.tabssh.R.string.ssh_ipv4_fallback_fmt, host)
        else
            context.getString(io.github.tabssh.R.string.ssh_ipv6_fallback_fmt, host)
        Logger.w("SSHConnection", msg)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        }
        return fallback
    }

    /**
     * Returns "ipv4" / "ipv6" if [host] is already a literal IP address of
     * the matching family, else null. Strips optional `[...]` brackets that
     * users sometimes paste around IPv6 literals. Uses InetAddresses-style
     * parsing via Inet4Address / Inet6Address to avoid accidental DNS.
     */
    private fun literalIpMode(host: String): String? {
        val stripped = host.trim().removePrefix("[").removeSuffix("]")
        if (stripped.isEmpty()) return null
        // Avoid InetAddresses.parseNumericAddress (API 29+); minSdk is 21.
        // IPv4 dotted-quad: four 0-255 octets separated by '.'.
        val v4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)){3}$")
        if (v4.matches(stripped)) return "ipv4"
        // IPv6: must contain ':' and parse via Inet6Address without triggering DNS.
        // java.net.InetAddress.getByName on a numeric literal does not resolve;
        // hostnames never contain ':' so this is safe.
        if (stripped.contains(':')) {
            return try {
                val addr = java.net.InetAddress.getByName(stripped)
                if (addr is java.net.Inet6Address) "ipv6" else null
            } catch (e: java.net.UnknownHostException) {
                Logger.w("SSHConnection", "literalIpMode failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }
        return null
    }

    /**
     * Wave 1.2 — apply per-host env vars from profile.envVars (multi-line
     * "KEY=value") to a channel. Comment lines beginning with `#` and blank
     * lines are skipped. Quoted values are unquoted. Invalid lines are
     * logged and skipped — never crash the connect.
     *
     * JSch puts `setEnv` on Channel (not Session). The server must list
     * each KEY in `AcceptEnv` in sshd_config or it's silently dropped.
     */
    private fun applyEnvVarsTo(channel: com.jcraft.jsch.Channel) {
        val raw = profile.envVars?.takeIf { it.isNotBlank() } ?: return
        var applied = 0
        raw.lineSequence().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
            val eq = trimmed.indexOf('=')
            if (eq <= 0) {
                Logger.w("SSHConnection", "envVars line ${idx + 1}: skipping malformed '$trimmed'")
                return@forEachIndexed
            }
            val key = trimmed.substring(0, eq).trim()
            var value = trimmed.substring(eq + 1).trim()
            if ((value.startsWith("\"") && value.endsWith("\"")) ||
                (value.startsWith("'") && value.endsWith("'"))) {
                value = value.substring(1, value.length - 1)
            }
            try {
                // JSch declares setEnv on ChannelSession, which is
                // package-private. Reflection resolves the method on the
                // concrete public subclass (ChannelShell/ChannelExec), but the
                // Method object still carries the package-private declaring
                // class, so invoke() throws IllegalAccessException unless the
                // access check is suppressed — without this every per-host env
                // var was silently dropped.
                val m = channel.javaClass.getMethod("setEnv", String::class.java, String::class.java)
                m.isAccessible = true
                m.invoke(channel, key, value)
                applied++
            } catch (e: Exception) {
                Logger.w("SSHConnection", "envVars setEnv($key) failed: ${e.message}")
            }
        }
        if (applied > 0) {
            Logger.i("SSHConnection", "Applied $applied env var(s) to ${profile.host}")
        }
    }

    private fun configureSession(session: Session) {
        // Configure SSH session properties
        val config = java.util.Properties()

        // Host key verification - use "ask" to trigger our custom verification
        config["StrictHostKeyChecking"] = "ask"
        
        // Compression
        if (profile.compression) {
            config["compression.s2c"] = "zlib,none"
            config["compression.c2s"] = "zlib,none"
        }
        
        // Keep-alive — JSch uses Session.setServerAliveInterval (ms) +
        // setServerAliveCountMax. The OpenSSH-style "ServerAliveInterval"
        // config keys do nothing on JSch. Set on Session below after
        // setConfig so the values stick.
        
        // Preferred algorithms (secure defaults) + Issue #12 fast-path
        // kex/host-key pinning — shared with the jump-host session.
        putPinnedAlgorithms(config)

        session.setConfig(config)

        // Keepalive — always on; interval uses per-host override when set,
        // otherwise falls back to the global preference (default 60 s).
        // Carrier NAT timeouts, cellular handoffs and Wi-Fi sleep all silently
        // kill idle TCP sockets; a tiny NOOP every N seconds is mandatory.
        val prefs = (context.applicationContext as? io.github.tabssh.TabSSHApplication)
            ?.preferencesManager
        val aliveIntervalMs = profile.serverAliveInterval
            ?.let { it.coerceAtLeast(5) * 1_000L }
            ?: prefs?.getServerAliveIntervalMs()
            ?: 60_000L
        session.serverAliveInterval = aliveIntervalMs.toInt()
        session.serverAliveCountMax = 3

        Logger.d("SSHConnection", "Session configured: compression=${profile.compression}, keepalive=${aliveIntervalMs / 1000}s")
    }

    /**
     * Algorithm preferences shared by the main session AND the jump-host
     * session (Issue #12 — the jump session previously used JSch's default
     * kex list, so a bastion hop still paid the slow
     * diffie-hellman-group-exchange-sha256 path the main session had been
     * pinned away from).
     */
    private fun putPinnedAlgorithms(config: java.util.Properties) {
        config["PreferredAuthentications"] = "publickey,keyboard-interactive,password"
        config["cipher.s2c"] = "aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes256-ctr,aes192-ctr,aes128-ctr"
        config["cipher.c2s"] = "aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes256-ctr,aes192-ctr,aes128-ctr"
        config["mac.s2c"] = "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512"
        config["mac.c2s"] = "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512"

        // Issue #12 — JSch's default kex list leads with
        // diffie-hellman-group-exchange-sha256, which forces the server to
        // generate or look up a Sophie Germain prime per connect. On many
        // servers this adds 5–20 s before the first prompt — the dominant
        // share of the "30 s to connect" report. Pin Curve25519/ECDH first
        // (sub-millisecond on both sides); fall back to fixed-group DH only
        // if the server doesn't speak ECDH. Same fix ConnectBot and JuiceSSH
        // apply by default. JSch falls through silently if the server lacks
        // the leading algorithms, so this is purely a fast-path hint.
        config["kex"] =
            "curve25519-sha256," +
                "curve25519-sha256@libssh.org," +
                "ecdh-sha2-nistp256," +
                "ecdh-sha2-nistp384," +
                "ecdh-sha2-nistp521," +
                "diffie-hellman-group14-sha256," +
                "diffie-hellman-group16-sha512," +
                "diffie-hellman-group18-sha512"
        // Issue #12 — same logic for server host keys: lead with ed25519 /
        // ecdsa (constant-time verify, no per-connect work) before rsa-sha2.
        // If we don't pin this, JSch may retry kex after the server rejects
        // its preferred host-key type, adding another full round-trip.
        config["server_host_key"] =
            "ssh-ed25519," +
                "ecdsa-sha2-nistp256," +
                "ecdsa-sha2-nistp384," +
                "ecdsa-sha2-nistp521," +
                "rsa-sha2-512," +
                "rsa-sha2-256"
    }

    /**
     * Issue #29 — apply post-connect directives from the per-host
     * `advancedSettings` JSON blob produced by `SSHConfigParser`. Today this
     * covers the three forward types — they round-tripped through import/
     * export but never actually fired at connect time.
     *
     * Format mirrors what the parser stores: each forward is the raw value
     * from the user's `~/.ssh/config`, e.g. `"8080 example.com:80"` for a
     * LocalForward or `"1080"` for a DynamicForward.
     */
    private fun applyAdvancedSettings(session: Session) {
        val raw = profile.advancedSettings?.takeIf { it.isNotBlank() } ?: return
        val json = try {
            org.json.JSONObject(raw)
        } catch (e: Exception) {
            Logger.w("SSHConnection", "advancedSettings is not valid JSON; skipping (${e.message})")
            return
        }

        applyForwardArray(json, "localForwards") { spec ->
            val (lp, rh, rp) = parseForwardSpec(spec) ?: return@applyForwardArray
            // Force bind to 127.0.0.1 — never expose forwarded ports on the
            // device's LAN interfaces. See PortForwardingManager for rationale.
            val assigned = session.setPortForwardingL("127.0.0.1", lp, rh, rp)
            Logger.i("SSHConnection", "advancedSettings: LocalForward 127.0.0.1:$lp -> $rh:$rp (assigned=$assigned)")
        }
        applyForwardArray(json, "remoteForwards") { spec ->
            val (rp, lh, lp) = parseForwardSpec(spec) ?: return@applyForwardArray
            // Server-side bind defaults to "localhost"; honour the remote
            // sshd's GatewayPorts policy rather than forcing wildcard.
            session.setPortForwardingR(null, rp, lh, lp)
            Logger.i("SSHConnection", "advancedSettings: RemoteForward $rp -> $lh:$lp")
        }
        applyForwardArray(json, "dynamicForwards") { spec ->
            // Accept bare "1080", IPv4 "127.0.0.1:1080", and IPv6 "[::1]:1080".
            val trimmed = spec.trim()
            val (bindAddr, port) = parseDynamicForwardSpec(trimmed) ?: run {
                Logger.w("SSHConnection", "advancedSettings: bad DynamicForward spec '$spec'")
                return@applyForwardArray
            }
            // SOCKS proxy — honour the caller's bind address so IPv6-only
            // environments work correctly with "[::1]:port".
            session.setPortForwardingL("$bindAddr:$port")
            Logger.i("SSHConnection", "advancedSettings: DynamicForward (SOCKS) on $bindAddr:$port")
        }
    }

    private inline fun applyForwardArray(
        json: org.json.JSONObject,
        key: String,
        body: (String) -> Unit
    ) {
        val arr = json.optJSONArray(key) ?: return
        for (i in 0 until arr.length()) {
            val spec = arr.optString(i)?.takeIf { it.isNotBlank() } ?: continue
            try {
                body(spec)
            } catch (e: Exception) {
                Logger.w("SSHConnection", "advancedSettings: $key entry '$spec' failed: ${e.message}")
            }
        }
    }

    /**
     * Parse `[bindAddr:]port` for DynamicForward. Returns (bindAddr, port).
     * Handles bare port, IPv4 address:port, and IPv6 [::1]:port forms.
     * Default bind address is 127.0.0.1 (loopback only).
     */
    private fun parseDynamicForwardSpec(spec: String): Pair<String, Int>? {
        // IPv6 bracketed form: "[::1]:1080"
        if (spec.startsWith("[")) {
            val closeBracket = spec.indexOf(']')
            if (closeBracket < 0) return null
            val addr = spec.substring(1, closeBracket)
            val rest = spec.substring(closeBracket + 1)
            val port = rest.removePrefix(":").toIntOrNull() ?: return null
            return Pair(addr, port)
        }
        // Bare port: "1080"
        val bare = spec.toIntOrNull()
        if (bare != null) return Pair("127.0.0.1", bare)
        // IPv4 with bind address: "127.0.0.1:1080"
        val lastColon = spec.lastIndexOf(':')
        if (lastColon > 0) {
            val port = spec.substring(lastColon + 1).toIntOrNull() ?: return null
            val addr = spec.substring(0, lastColon)
            return Pair(addr, port)
        }
        return null
    }

    /**
     * Parse OpenSSH forward spec: `"<localPart> <remotePart>"` where each
     * part is either `port`, `host:port`, or `[ipv6]:port`. Returns
     * (localPort, remoteHost, remotePort). For LocalForward the local part
     * may be just a port and the remote part is `host:port`; for
     * RemoteForward the meaning is mirrored but the structure is the same.
     */
    private fun parseForwardSpec(spec: String): Triple<Int, String, Int>? {
        val parts = spec.trim().split(Regex("\\s+"))
        if (parts.size < 2) return null
        val left  = parts[0]
        val right = parts[1]

        // Local side: bare port or [bindAddr:]port (we only care about the port).
        val localPort = parseDynamicForwardSpec(left)?.second ?: return null

        // Remote side: host:port or [ipv6host]:port.
        val (rhost, rport) = if (right.startsWith("[")) {
            val close = right.indexOf(']')
            if (close < 0) return null
            val h = right.substring(1, close)
            val p = right.substring(close + 1).removePrefix(":").toIntOrNull() ?: return null
            Pair(h, p)
        } else {
            val lastColon = right.lastIndexOf(':')
            if (lastColon <= 0) return null
            Pair(right.substring(0, lastColon), right.substring(lastColon + 1).toIntOrNull() ?: return null)
        }
        return Triple(localPort, rhost, rport)
    }

    private companion object {
        // Detached daemon-style scope for blocking JSch teardown. Independent of the
        // per-connection scope so a cancelled owner cannot stop a close from running.
        val teardownScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        const val TEARDOWN_TIMEOUT_MS = 5_000L

        // X11 target on the Android device. XServer-XSDL and Termux:X11 both
        // default to display :0 = TCP localhost:6000. If we ever expose this
        // per-host, it lands as columns on ConnectionProfile + a UI field.
        const val X11_DEFAULT_HOST = "localhost"
        const val X11_DEFAULT_PORT = 6000

        // Audit O8 — bulk-reconnect thread usage. Each connection used to
        // launch its blocking JSch handshake straight on Dispatchers.IO, so
        // a bulk reconnect of N tabs occupied N IO threads at once (the IO
        // pool grows to 64), starving every other IO consumer (see the
        // hostKeyDbDispatcher note in HostKeyVerifier for the DB casualty).
        // This shared app-wide view caps concurrent handshakes at 8 while
        // reusing the IO pool's threads — no new threads are created, and
        // disconnect/exec/SFTP stay on plain Dispatchers.IO so they never
        // queue behind a burst of slow handshakes.
        @OptIn(ExperimentalCoroutinesApi::class)
        val connectDispatcher = Dispatchers.IO.limitedParallelism(8)
    }

    /**
     * Apply per-channel forwarding flags before `channel.connect()`. Both
     * agent-forwarding (Wave 1.5) and X11-forwarding (Wave 2.X) need:
     *   1. The toggle to be on in `profile`.
     *   2. The session-level X11 host/port set BEFORE the channel hands its
     *      capability blob to the server.
     *   3. The channel-level `setXForwarding(true)` / `setAgentForwarding(true)`
     *      call BEFORE `channel.connect()` (JSch sends the cap during the
     *      channel-open exchange).
     *
     * X11 target is hardcoded to `localhost:6000` (matches XServer-XSDL and
     * Termux:X11 defaults on Android). If a setup step throws, we surface a
     * one-line error to the listener so the user notices instead of silently
     * losing the feature.
     *
     * `setAgentForwarding` / `setXForwarding` are defined on JSch's
     * `ChannelSession` parent — but that class is package-private, so we
     * dispatch on the concrete subclass here too.
     */
    private fun applyForwardingFlags(session: Session, channel: Channel) {
        val prefs = (context.applicationContext as? io.github.tabssh.TabSSHApplication)
            ?.preferencesManager
        // Per-host boolean fields default to false. When false, fall back to the
        // global preference so the user's default applies to all connections that
        // haven't been explicitly overridden in the per-host editor.
        val effectiveAgentForwarding = profile.agentForwarding
            || (prefs?.isAgentForwardingDefault() == true)
        val effectiveX11Forwarding = profile.x11Forwarding
            || (prefs?.isX11ForwardingDefault() == true)

        if (effectiveAgentForwarding) {
            try {
                when (channel) {
                    is ChannelShell -> channel.setAgentForwarding(true)
                    is ChannelExec -> channel.setAgentForwarding(true)
                }
                Logger.i("SSHConnection", "Enabled SSH agent forwarding for ${profile.host}")
            } catch (e: Exception) {
                Logger.w("SSHConnection", "SSH agent forwarding setup failed: ${e.message}")
                notifyListeners { onError(id, Exception("SSH agent forwarding setup failed: ${e.message}", e)) }
            }
        }
        if (effectiveX11Forwarding) {
            try {
                // Start a local proxy that accepts JSch's X11 connections and
                // relays them to Termux:X11 (Unix socket) or XServer XSDL (TCP).
                // Using port 0 here so the OS assigns a free port — avoids any
                // conflict with a locally running X server on the default :6000.
                val proxy = X11Proxy(onNoServer = {
                    // Non-fatal: session stays alive; user just won't see X windows.
                    // Emit to warnings flow so TabTerminalActivity can show a Snackbar.
                    // message is a compile-time constant passed to the
                    // Exception constructor, but the platform type is nullable;
                    // orEmpty() keeps the warning flow fed either way.
                    _warnings.tryEmit(X11NoServerException().message.orEmpty())
                })
                proxy.start()
                x11Proxy = proxy
                session.setX11Host(X11_DEFAULT_HOST)
                session.setX11Port(proxy.port)
                when (channel) {
                    is ChannelShell -> channel.setXForwarding(true)
                    is ChannelExec -> channel.setXForwarding(true)
                }
                Logger.i("SSHConnection", "Enabled X11 forwarding for ${profile.host} (proxy port: ${proxy.port})")
            } catch (e: Exception) {
                Logger.w("SSHConnection", "X11 forwarding setup failed: ${e.message}")
                x11Proxy?.stop()
                x11Proxy = null
                notifyListeners {
                    onError(id, Exception("X11 forwarding setup failed: ${e.message}", e))
                }
            }
        }
    }

    /**
     * Whether this connection's profile (or the global default) requests
     * X11 forwarding. Exposed so mosh's bootstrap-session retention
     * decision (SSHTab.connectMosh) can check without duplicating the
     * private eligibility computation inside [applyForwardingFlags].
     */
    fun wantsX11Forwarding(): Boolean {
        val prefs = (context.applicationContext as? io.github.tabssh.TabSSHApplication)?.preferencesManager
        return profile.x11Forwarding || (prefs?.isX11ForwardingDefault() == true)
    }

    /**
     * Open a throwaway exec channel purely to carry an `x11-req` channel
     * request on this session.
     *
     * Mosh normally hands off to the native mosh-client's own UDP transport
     * right after [io.github.tabssh.protocols.mosh.MoshHandoff.bootstrap]
     * finishes, so this bootstrap session would otherwise be disconnected
     * immediately — but RFC 4254 §6.3.1 requires an `x11-req` to be sent on
     * a session channel before the paired shell/exec/subsystem request, and
     * mosh carries no channel of its own to attach one to. Retaining this
     * session and opening a minimal exec channel here lets
     * [applyForwardingFlags] set up the X11 proxy exactly as it would for
     * an interactive shell; the remote `cat` just blocks on stdin so the
     * channel — and the X11 forwarding it carries — stays open for the
     * lifetime of the mosh tab. Caller (SSHTab) owns disconnecting this
     * SSHConnection when the tab closes.
     */
    suspend fun openX11CarrierChannel(): Channel? = withContext(Dispatchers.IO) {
        val currentSession = session
        if (currentSession == null || !currentSession.isConnected) {
            Logger.e("SSHConnection", "Cannot open X11 carrier channel: session not connected")
            return@withContext null
        }
        try {
            val exec = currentSession.openChannel("exec") as ChannelExec
            try {
                exec.setCommand("cat")
                applyForwardingFlags(currentSession, exec)
                exec.connect()
                openChannels.add(exec)
                Logger.i("SSHConnection", "Opened X11 carrier channel for ${profile.host}")
                return@withContext exec
            } catch (e: Exception) {
                // Same pre-tracking-failure case as openShellChannel — the
                // channel was allocated on the Session but not yet tracked
                // in openChannels, so disconnect it directly.
                try { exec.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
                throw e
            }
        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to open X11 carrier channel", e)
            return@withContext null
        }
    }

    /**
     * Setup UserInfo for handling host key verification prompts
     * This is required for JSch to work with StrictHostKeyChecking="ask"
     */
    private fun setupUserInfo(session: Session) {
        session.setUserInfo(object : com.jcraft.jsch.UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
            override fun getPassword(): String? {
                Logger.d("SSHConnection", "UserInfo.getPassword() called, returning cached password: ${cachedPassword != null}")
                return cachedPassword
            }

            override fun promptYesNo(message: String): Boolean {
                Logger.i("SSHConnection", "UserInfo.promptYesNo called: $message")

                // This is called by JSch for host key verification when StrictHostKeyChecking="ask"
                // Our HostKeyRepository.check() should handle this, but JSch may still call this
                // for certain edge cases

                // Check if this is a host key prompt
                if (message.contains("authenticity", ignoreCase = true) ||
                    message.contains("fingerprint", ignoreCase = true) ||
                    message.contains("RSA key", ignoreCase = true) ||
                    message.contains("ECDSA key", ignoreCase = true) ||
                    message.contains("ED25519", ignoreCase = true)) {

                    // Issues #33 / #34: HostKeyRepository.check() already showed
                    // the proper dialog (with the real key type and SHA-256
                    // fingerprint) and captured the user's decision in
                    // lastHostKeyDecision. JSch then asks us to confirm via
                    // promptYesNo for any check() result of NOT_INCLUDED. If we
                    // also fired a callback here we would show a SECOND dialog
                    // — and worse, that one stuffs JSch's raw "authenticity..."
                    // text into the fingerprint field with `keyType = unknown`,
                    // which is exactly what the user reported as #34.
                    //
                    // Instead, silently honour the decision check() already
                    // captured. If check() never ran (e.g. some unusual JSch
                    // path), default to REJECT for safety.
                    val decision = lastHostKeyDecision
                    Logger.i(
                        "SSHConnection",
                        "Host key prompt suppressed — using check() decision: $decision"
                    )
                    return decision == HostKeyAction.ACCEPT_NEW_KEY ||
                           decision == HostKeyAction.ACCEPT_ONCE
                }

                // For other prompts, accept if they seem like continuation prompts
                val shouldAccept = message.contains("continue connecting", ignoreCase = true)
                Logger.d("SSHConnection", "Non-host-key prompt, accepting: $shouldAccept")
                return shouldAccept
            }

            override fun getPassphrase(): String? {
                // Return passphrase for encrypted SSH keys if we have one stored
                Logger.d("SSHConnection", "UserInfo.getPassphrase() called, hasPassphrase=${cachedPassphrase != null}")
                return cachedPassphrase
            }

            override fun promptPassphrase(message: String): Boolean {
                Logger.d("SSHConnection", "UserInfo.promptPassphrase called: $message, hasPassphrase=${cachedPassphrase != null}")
                return cachedPassphrase != null
            }

            override fun promptPassword(message: String): Boolean {
                Logger.d("SSHConnection", "UserInfo.promptPassword called: $message, hasPassword=${cachedPassword != null}")
                // Return true if we have a password to provide
                return cachedPassword != null
            }

            override fun showMessage(message: String) {
                // Intentionally silent. This callback receives the SSH_MSG_USERAUTH_BANNER
                // (MOTD / legal banner). The banner text is already rendered to the user via
                // the shell channel, and it bypasses the debug-log sanitizer so logging here
                // leaks unredacted hostnames, IPs, and org-specific policy text.
            }

            // UIKeyboardInteractive — required for JSch to complete challenge-response auth.
            // Without this implementation JSch cannot drive the keyboard-interactive exchange
            // even when the server offers it. For password-style challenges we return the
            // cached password; for banner-only exchanges (empty prompt array) we return an
            // empty array so the handshake can complete without user interaction.
            override fun promptKeyboardInteractive(
                destination: String,
                name: String,
                instruction: String,
                prompt: Array<String>,
                echo: BooleanArray
            ): Array<String>? {
                Logger.d(
                    "SSHConnection",
                    "UIKeyboardInteractive: destination=$destination name=$name " +
                        "prompts=${prompt.toList()} echo=${echo.toList()}"
                )
                if (prompt.isEmpty()) {
                    Logger.d("SSHConnection", "Keyboard-interactive: banner/info only, returning empty array")
                    return arrayOf()
                }
                val pw = cachedPassword
                if (pw != null) {
                    Logger.d("SSHConnection", "Keyboard-interactive: returning cached password for ${prompt.size} prompt(s)")
                    return Array(prompt.size) { pw }
                }
                Logger.w("SSHConnection", "Keyboard-interactive: no cached credential, cancelling challenge")
                return null
            }
        })

        Logger.d("SSHConnection", "UserInfo configured for host key prompts")
    }

    /**
     * Execute port knock sequence if enabled
     */
    private suspend fun executePortKnockIfEnabled() {
        // Check global default setting
        val app = context.applicationContext as? io.github.tabssh.TabSSHApplication ?: run {
            Logger.w("SSHConnection", "executePortKnockIfEnabled: applicationContext is not TabSSHApplication, skipping")
            return
        }
        val globalDefault = app.preferencesManager.isPortKnockEnabledDefault()
        
        // Check per-connection override (null = use global default)
        val knockEnabled = profile.portKnockEnabled ?: globalDefault
        
        if (!knockEnabled || profile.portKnockSequence == null) {
            Logger.d("SSHConnection", "Port knocking disabled or no sequence configured")
            return
        }
        
        try {
            val knocker = io.github.tabssh.network.portknock.PortKnocker()
            val sequence = knocker.parseKnockSequence(profile.portKnockSequence)
            
            if (sequence.isEmpty()) {
                Logger.w("SSHConnection", "Empty knock sequence")
                return
            }
            
            Logger.i("SSHConnection", "Executing port knock sequence on ${profile.host}")
            val success = knocker.executeKnockSequence(
                profile.host,
                sequence,
                profile.portKnockDelayMs
            )
            
            if (success) {
                Logger.i("SSHConnection", "Port knock sequence completed successfully")
                // Small delay to allow firewall to open port
                delay(500)
            } else {
                Logger.w("SSHConnection", "Port knock sequence failed")
            }
            
        } catch (e: Exception) {
            Logger.e("SSHConnection", "Error executing port knock", e)
            // Don't fail connection on knock failure - proceed anyway
        }
    }

    // --- Routing & Forwarding: effective route accessors ---
    // Both jump-host and HTTP/SOCKS setup read THESE instead of the legacy
    // profile.proxy* columns, so a reusable NetworkRoute (or the global default)
    // drives connection routing. Values are null until resolveEffectiveRoute()
    // runs and only when a route actually applies.

    /** Legacy-style proxy type string ("HTTP"/"SOCKS4"/"SOCKS5"/"SSH") for the resolved route. */
    private val effectiveProxyType: String?
        get() = resolvedRoute?.let {
            when (it.routeType) {
                NetworkRouteType.JUMP_HOST -> "SSH"
                NetworkRouteType.PROXY_HTTP -> "HTTP"
                NetworkRouteType.PROXY_SOCKS4 -> "SOCKS4"
                NetworkRouteType.PROXY_SOCKS5 -> "SOCKS5"
                NetworkRouteType.TOR -> "SOCKS5"
            }
        }

    /** Human-readable resolved route for error reports ("None" when connecting directly). */
    private fun describeEffectiveRoute(): String {
        val type = effectiveProxyType ?: return profile.proxyType ?: "None"
        val host = effectiveProxyHost ?: return type
        return "$type via $host:${effectiveProxyPort ?: ""}"
    }

    /**
     * Connect/handshake budget in milliseconds. A connection through built-in Tor has to build a circuit
     * to the destination before the first byte flows, which routinely takes longer than the 15 second
     * default, so it gets at least [TOR_MIN_CONNECT_TIMEOUT_MS].
     */
    private fun effectiveConnectTimeoutMs(): Int {
        val base = profile.connectTimeout * 1000
        return if (resolvedRoute?.builtInTor == true) maxOf(base, TOR_MIN_CONNECT_TIMEOUT_MS) else base
    }

    private val effectiveProxyHost: String?
        get() = resolvedRoute?.let { if (it.builtInTor) "127.0.0.1" else it.host }

    private val effectiveProxyPort: Int?
        get() = resolvedRoute?.let { if (it.builtInTor) resolvedTorPort else it.port }

    private val effectiveProxyUsername: String?
        get() = resolvedRoute?.username

    private val effectiveProxyAuthType: String?
        get() = resolvedRoute?.authType

    private val effectiveProxyKeyId: String?
        get() = resolvedRoute?.keyId

    /**
     * Resolve which NetworkRoute (if any) governs this connection, following
     * the precedence: an explicit per-connection route_id wins; the sentinel
     * "DIRECT" forces a direct connection; a null route_id inherits the global
     * default route preference. As a back-compat backstop, a profile that still
     * carries legacy inline proxy columns and has no route_id yet is routed
     * through a route synthesized from those columns (so upgrades keep working
     * even before the one-time data migration runs). A built-in Tor route
     * starts the embedded tor process and captures its loopback SOCKS port.
     */
    private suspend fun resolveEffectiveRoute(
        app: io.github.tabssh.TabSSHApplication?
    ) = withContext(Dispatchers.IO) {
        val routeDao = app?.database?.networkRouteDao()
        val perConn = profile.routeId

        // The global default route preference, consulted only when the
        // connection carries no explicit per-connection route_id. Captured up
        // front so the legacy backstop below can distinguish "user set a global
        // default" (a deliberate routing intent that must win) from "no routing
        // intent anywhere" (the only case where legacy inline columns apply).
        val defaultId: String? = if (perConn.isNullOrBlank()) {
            io.github.tabssh.storage.preferences.PreferenceManager(context)
                .getDefaultRouteId()
        } else {
            null
        }

        val chosen: NetworkRoute? = when {
            perConn == NetworkRoute.DIRECT -> null
            !perConn.isNullOrBlank() -> routeDao?.getById(perConn)
            else -> {
                if (!defaultId.isNullOrBlank() && defaultId != NetworkRoute.DIRECT) {
                    routeDao?.getById(defaultId)
                } else {
                    null
                }
            }
        }

        if (!perConn.isNullOrBlank() && perConn != NetworkRoute.DIRECT && chosen == null) {
            // Falling back to a direct connection here would silently bypass the route the user picked.
            Logger.e("SSHConnection", "Selected network route $perConn does not exist; aborting connect")
            throw IllegalStateException("The network route selected for this connection no longer exists. Pick a route again in the connection settings.")
        }
        Logger.i(
            "SSHConnection",
            "Route resolved: perConnection=${perConn ?: "none"}, default=${defaultId ?: "none"}, " +
                "chosen=${chosen?.let { "${it.routeType} enabled=${it.enabled} builtInTor=${it.builtInTor}" } ?: "none"}"
        )

        // Back-compat backstop: synthesize a route from the legacy inline proxy
        // columns ONLY for a profile with no routing intent at any level — no
        // per-connection route_id AND no global default preference set. If a
        // global default exists (including DIRECT or a route since deleted),
        // that intent wins and stale legacy proxy config is never resurfaced.
        val effective = chosen ?: run {
            if (perConn.isNullOrBlank() && defaultId.isNullOrBlank() &&
                !profile.proxyType.isNullOrBlank()
            ) {
                NetworkRoute.fromLegacyProfileProxy(profile)
            } else {
                null
            }
        }

        if (effective?.builtInTor == true &&
            !io.github.tabssh.protocols.tor.TorNativeClient.isAvailable(context)
        ) {
            throw IllegalStateException("Built-in Tor is not bundled for this device")
        }
        resolvedRoute = effective?.takeIf { it.enabled || it.builtInTor }

        val route = resolvedRoute
        if (route != null && route.builtInTor) {
            try {
                resolvedTorPort = io.github.tabssh.protocols.tor.TorManager
                    .getInstance(context).acquireUsage(torUsageOwner)
                Logger.i("SSHConnection", "Built-in Tor ready on loopback SOCKS port $resolvedTorPort")
            } catch (e: Exception) {
                // A built-in Tor route is an explicit user privacy choice. If tor
                // fails to start we must NOT silently fall back to a direct
                // connection — that would route the session outside Tor while
                // the UI still shows a Tor route selected. Fail the connect and
                // surface the reason instead.
                Logger.e("SSHConnection", "Failed to start built-in Tor; aborting connect", e)
                resolvedRoute = null
                resolvedTorPort = 0
                throw e
            }
        }
        Unit
    }

    /**
     * Setup SSH jump host (bastion) connection if configured
     * Returns local port number for forwarding, or null if no jump host
     */
    private suspend fun setupJumpHost(
        jsch: JSch,
        stepDone: (String) -> Unit = {}
    ): Int? = withContext(Dispatchers.IO) {
        val jumpHostAddr = effectiveProxyHost
        if (effectiveProxyType != "SSH" || jumpHostAddr == null) {
            return@withContext null
        }

        // Tracks the jump session from the moment it is created so the catch
        // block can tear it down. Previously the catch only touched
        // `jumpHostSession`, which is assigned AFTER jumpSession.connect()
        // succeeds — so a failure during connect()/auth leaked the half-open
        // session (and its allocated JSch channel slot).
        var pendingSession: Session? = null

        try {
            // Issue #12 — register jump host with the sanitizer BEFORE the
            // first log line mentions it so it renders as jump{N} rather
            // than sharing the server{N} pool with the target host.
            Logger.registerJumpHost(jumpHostAddr)

            Logger.i("SSHConnection", "Setting up SSH jump host: $jumpHostAddr:${effectiveProxyPort}")

            val jumpHost = jumpHostAddr
            val jumpPort = effectiveProxyPort ?: 22
            val jumpUsername = effectiveProxyUsername ?: profile.username

            // Create jump host session
            val jumpSession = jsch.getSession(jumpUsername, jumpHost, jumpPort)
            pendingSession = jumpSession
            // Issue #12 — jump connect gets the same DNS/TCP timing +
            // multi-address fallback as direct connects. ipMode "auto":
            // the profile's ipMode governs the TARGET host; the bastion
            // hostname is resolved on its own, so resolver order applies.
            jumpSession.setSocketFactory(
                TimingSocketFactory("auto", profile.connectTimeout * 1000)
            )
            stepDone("jump-session-create")

            // Configure jump host session
            val config = java.util.Properties()
            config["StrictHostKeyChecking"] = "ask"
            // Issue #12 — the jump session previously ran with JSch's
            // default algorithm lists, so the bastion hop still paid the
            // slow group-exchange kex the main session was pinned past.
            putPinnedAlgorithms(config)
            jumpSession.setConfig(config)
            jumpSession.timeout = profile.connectTimeout * 1000
            stepDone("jump-config")

            // Authenticate to jump host. Reusable route rows store the key mode
            // as "KEY"; legacy inline proxy rows use "PUBLIC_KEY". Normalize
            // both through AuthType so either persisted form loads the key.
            when {
                AuthType.fromString(effectiveProxyAuthType) == AuthType.PUBLIC_KEY -> {
                    val jumpKeyId = effectiveProxyKeyId
                        ?: throw SSHException("Jump host is configured for key authentication but has no key selected")
                    Logger.d("SSHConnection", "Jump host: Using public key authentication")
                    // Load the JSch-compatible private-key bytes; PKCS#8 DER
                    // from retrievePrivateKey().encoded is not accepted here.
                    val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
                        ?: throw SSHException("applicationContext is not TabSSHApplication")
                    val jschBytes = app.keyStorage.getJSchBytesWithFallback(jumpKeyId)
                        ?: throw SSHException("Jump host key not found: $jumpKeyId")
                    val passphraseBytes = app.securePasswordManager
                        .retrievePassword("key_passphrase_$jumpKeyId")
                        ?.toByteArray()
                    val certificateBytes = app.database.keyDao().getKeyById(jumpKeyId)
                        ?.certificate?.takeIf { it.isNotBlank() }
                        ?.toByteArray(Charsets.US_ASCII)
                    try {
                        jsch.addIdentity(jumpKeyId, jschBytes, certificateBytes, passphraseBytes)
                    } finally {
                        // JSch parses/copies these synchronously; scrub all
                        // plaintext credential material on success or failure.
                        jschBytes.fill(0)
                        passphraseBytes?.fill(0)
                        certificateBytes?.fill(0)
                    }
                }
                effectiveProxyAuthType.isNullOrBlank() ||
                    effectiveProxyAuthType.equals(AuthType.PASSWORD.name, ignoreCase = true) -> {
                    Logger.d("SSHConnection", "Jump host: Using password authentication")
                    // Use same password as main connection for jump host
                    val password = getPasswordForAuthentication()
                    if (password != null) {
                        jumpSession.setPassword(password)
                    }
                }
                else -> {
                    Logger.w("SSHConnection", "Jump host: Unsupported auth type ${effectiveProxyAuthType}, using password")
                    val password = getPasswordForAuthentication()
                    if (password != null) {
                        jumpSession.setPassword(password)
                    }
                }
            }
            stepDone("jump-auth-prep")

            // Connect to jump host
            jumpSession.connect()
            jumpHostSession = jumpSession
            stepDone("jump-connect (TCP+kex+auth)")

            Logger.i("SSHConnection", "Jump host connected successfully")

            // Setup port forwarding through jump host
            // Forward a random local port to the target host's SSH port.
            // Bind explicitly to 127.0.0.1 — the tunnel is only consumed by
            // the next JSch session on this device; exposing it on the LAN
            // would let nearby devices use this host as an SSH relay to the
            // target through the jump host without authenticating to us.
            val localPort = jumpSession.setPortForwardingL(
                "127.0.0.1",
                // 0 = random available port
                0,
                profile.host,
                profile.port
            )

            jumpHostLocalPort = localPort
            stepDone("jump-port-forward-setup")

            Logger.i("SSHConnection", "Jump host port forwarding established: localhost:$localPort -> ${profile.host}:${profile.port}")

            return@withContext localPort

        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to setup jump host", e)
            // Disconnect the session whether or not it reached the
            // jumpHostSession assignment — pendingSession is set as soon as it
            // is created, so a failure during connect()/auth no longer leaks it.
            try { pendingSession?.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
            jumpHostSession = null
            throw SSHException("Jump host setup failed: ${e.message}", e)
        }
    }

    /**
     * Setup HTTP/SOCKS proxy if configured (for non-SSH proxies)
     */
    private fun setupHttpSocksProxy(session: Session) {
        val proxyType = effectiveProxyType ?: return
        val proxyHost = effectiveProxyHost ?: return
        val proxyPort = effectiveProxyPort ?: return
        val proxyUsername = effectiveProxyUsername

        when (proxyType.uppercase()) {
            "HTTP" -> {
                Logger.i("SSHConnection", "Setting up HTTP proxy: $proxyHost:$proxyPort")
                val proxy = ProxyHTTP(proxyHost, proxyPort)
                proxyUsername?.let { username ->
                    // Password not commonly used for HTTP proxies
                    proxy.setUserPasswd(username, "")
                }
                session.setProxy(proxy)
            }
            "SOCKS4" -> {
                Logger.i("SSHConnection", "Setting up SOCKS4 proxy: $proxyHost:$proxyPort")
                val proxy = ProxySOCKS4(proxyHost, proxyPort)
                proxyUsername?.let { username ->
                    proxy.setUserPasswd(username, "")
                }
                session.setProxy(proxy)
            }
            "SOCKS5" -> {
                Logger.i("SSHConnection", "Setting up SOCKS5 proxy: $proxyHost:$proxyPort")
                val proxy = ProxySOCKS5(proxyHost, proxyPort)
                proxyUsername?.let { username ->
                    proxy.setUserPasswd(username, "")
                }
                session.setProxy(proxy)
            }
            else -> {
                // SSH jump host or unknown - ignore (SSH jump host handled separately)
                Logger.d("SSHConnection", "Proxy type $proxyType not applicable for HTTP/SOCKS setup")
            }
        }
    }

    /**
     * Setup authentication credentials BEFORE connecting
     * JSch requires credentials to be configured before calling session.connect()
     *
     * Authentication priority:
     * 1. If identity is explicitly linked (identityId set) → use identity's credentials
     * 2. Else if identity exists matching username → use that identity (SSH config import convenience)
     * 3. Else if connection has its own credentials → use those
     * 4. Else let SSH negotiate (publickey agent, keyboard-interactive, etc.)
     */
    private suspend fun setupAuthentication(jsch: JSch, session: Session) = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
        keyOfferedToServer = false

        // Wave 1.5 runtime wiring — when agent forwarding is enabled we
        // populate JSch's identity repository up-front with every stored
        // key the user has unlocked. JSch services agent-forwarded sign
        // requests from the same identity list it uses for direct auth,
        // so addIdentity() is the whole runtime hookup. Done before the
        // per-connection key path so the connection's own key gets added
        // on top (and a second addIdentity for the same name is a no-op).
        val appForAgent = context.applicationContext as? io.github.tabssh.TabSSHApplication
        val effectiveAgentForwardingForAuth = profile.agentForwarding
            || (appForAgent?.preferencesManager?.isAgentForwardingDefault() == true)
        if (effectiveAgentForwardingForAuth && appForAgent != null) {
            populateAgentIdentities(jsch, appForAgent)
        }

        // Use already-resolved identity from connect()
        val linkedIdentity = resolvedIdentity
        Logger.d("SSHConnection", "setupAuthentication: linkedIdentity=${linkedIdentity?.name}, identity.keyId=${linkedIdentity?.keyId}, profile.keyId=${profile.keyId}")

        // Gather available credentials — identity overrides connection-level values
        val effectiveKeyId: String? = linkedIdentity?.keyId ?: profile.keyId
        Logger.d("SSHConnection", "setupAuthentication: effectiveKeyId=$effectiveKeyId")

        // Identity password: try SecurePasswordManager first, fall back to legacy plaintext in DB
        val identityPassword: String? = if (linkedIdentity != null) {
            app?.securePasswordManager?.retrievePassword("identity_${linkedIdentity.id}")
                // legacy plaintext fallback
                ?: linkedIdentity.password
        } else null
        val effectivePassword: String? = identityPassword ?: getPasswordForAuthentication()

        // ALWAYS cache password first so it's available for fallback if key auth fails
        if (effectivePassword != null) {
            cachedPassword = effectivePassword
            session.setPassword(effectivePassword)
            // Never log anything derived from the password — the length alone
            // narrows a brute-force search and belongs to the credential.
            Logger.d("SSHConnection", "Auth: Password cached for fallback")
        }

        // Priority 1: SSH key (if available and retrievable, and not overridden to keyboard-interactive)
        // When the target explicitly requests keyboard-interactive auth, skip publickey even if an
        // identity key is configured — some servers drop keyboard-interactive from the offered-methods
        // list after a failed publickey attempt, leaving no viable auth path.
        // Use the identity's authType when one is linked; fall back to the connection-level authType.
        val effectiveAuthTypeName = linkedIdentity?.authType?.name ?: profile.authType
        if (effectiveKeyId != null && effectiveAuthTypeName != AuthType.KEYBOARD_INTERACTIVE.name) {
            Logger.i("SSHConnection", "Auth: Attempting SSH key authentication with keyId=$effectiveKeyId")

            // Try to retrieve passphrase if key is encrypted (non-blocking)
            cachedPassphrase = app?.securePasswordManager?.retrievePassword("key_passphrase_$effectiveKeyId")
            if (cachedPassphrase != null) {
                Logger.d("SSHConnection", "Auth: Retrieved passphrase for encrypted key")
            }

            val jschBytes = getJSchBytes(effectiveKeyId)
            if (jschBytes != null) {
                // Track passphrase ByteArray so we can scrub it on every exit path.
                var passphraseBytes: ByteArray? = null
                try {
                    Logger.d("SSHConnection", "Loaded key material for authentication, size=${jschBytes.size} bytes")
                    passphraseBytes = cachedPassphrase?.toByteArray()

                    // Wave 2.2 — if an OpenSSH user certificate is attached to this
                    // key, pass the cert PEM as the public-key portion so the server
                    // validates against the CA-signed cert instead of the bare key.
                    val storedKeyForCert = app?.database?.keyDao()?.getKeyById(effectiveKeyId)
                    val cert = storedKeyForCert?.certificate?.takeIf { it.isNotBlank() }
                    val pubKeyBytes: ByteArray? = cert?.toByteArray(Charsets.US_ASCII)

                    // Use the byte-array addIdentity variant for both the cert and no-cert
                    // paths. This eliminates the cacheDir temp file that was previously
                    // written for the no-cert case. The cert path has exercised this
                    // variant in production since Wave 2.2, confirming JSch 2.27.7
                    // handles it correctly on all supported Android versions.
                    jsch.addIdentity(
                        "tabssh-$effectiveKeyId",
                        jschBytes,
                        pubKeyBytes,
                        passphraseBytes
                    )
                    if (cert != null) {
                        Logger.i("SSHConnection", "Auth: SSH key + certificate added to JSch (keyId=$effectiveKeyId, cert=${cert.length} bytes)")
                    } else {
                        Logger.i("SSHConnection", "Auth: SSH key added to JSch (keyId=$effectiveKeyId)")
                    }
                    keyOfferedToServer = true
                    return@withContext
                } catch (e: Exception) {
                    Logger.e("SSHConnection", "Auth: Failed to add SSH key to JSch", e)
                    // Fall through to password auth
                } finally {
                    // Zero the plaintext jschBytes and passphrase — JSch has already
                    // parsed and copied what it needs (or the addIdentity call failed
                    // and we're not using them). Leaving plaintext key material on the
                    // heap extends the window an attacker has to scrape it from a
                    // memory dump.
                    jschBytes.fill(0)
                    passphraseBytes?.fill(0)
                }
            } else {
                // Key ID is set on the profile/identity but doesn't resolve to
                // a stored key. Common shape: connection imported from a
                // `~/.ssh/config` file via `SSHConfigParser` carries
                // `host.identityFileStr.hashCode().toString()` as a placeholder
                // keyId that was never bound to a real key. Without surfacing
                // this, the auth chain falls through to password → keyboard-
                // interactive → "Auth cancel" with no UX clue.
                Logger.w("SSHConnection", "No key material for keyId=$effectiveKeyId — stored key missing")
                if (profile.authType == AuthType.PUBLIC_KEY.name && effectivePassword == null) {
                    val msg = "Configured SSH key (id=$effectiveKeyId) is missing from the keystore. " +
                        "Re-import the key in Identities, or change this connection's auth type to Password."
                    _errorMessage.value = msg
                }
            }
            Logger.w("SSHConnection", "Auth: SSH key failed, falling back to password")
        } else {
            Logger.d("SSHConnection", "Auth: No SSH key ID configured")
        }

        // Priority 2: Password (if stored)
        if (effectivePassword != null) {
            // Cache for UserInfo callbacks
            cachedPassword = effectivePassword
            session.setPassword(effectivePassword)
            Logger.i("SSHConnection", "Auth: password set on session")
            return@withContext
        }

        // Priority 3: Keyboard-interactive fallback
        Logger.i("SSHConnection", "Auth: no credentials found, using keyboard-interactive")
        // JSch will negotiate; host-key UserInfo is already set on the session — don't replace it here
    }

    /**
     * Get password for authentication from secure storage
     */
    private suspend fun getPasswordForAuthentication(): String? = withContext(Dispatchers.IO) {
        return@withContext try {
            // Try to get from secure storage first
            val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
            if (app != null) {
                val storedPassword = app.securePasswordManager.retrievePassword(profile.id)
                if (storedPassword != null) {
                    Logger.d("SSHConnection", "Retrieved stored password for ${profile.id}")
                    return@withContext storedPassword
                }
            }
            
            Logger.d("SSHConnection", "No stored password found for ${profile.id}")
            null
            
        } catch (e: Exception) {
            Logger.e("SSHConnection", "Error retrieving password", e)
            null
        }
    }
    
    /**
     * Retrieve JSch-native bytes for a keyId.
     * Delegates to [KeyStorage.getJSchBytesWithFallback] which handles both
     * the fast-path (bytes cached at import/generate time) and the fallback
     * (reconstruct from stored PKCS#8 DER for pre-cache legacy keys).
     */
    private suspend fun getJSchBytes(keyId: String): ByteArray? {
        val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
        if (app == null) {
            Logger.e("SSHConnection", "getJSchBytes: Application context is null")
            return null
        }
        Logger.d("SSHConnection", "getJSchBytes: Looking up key $keyId")
        return app.keyStorage.getJSchBytesWithFallback(keyId)
    }

    /**
     * Wave 1.5 runtime wiring — load every stored key the user has into
     * JSch's identity repository so agent-forwarded sign requests can be
     * serviced. Skips encrypted keys with no stored passphrase (those
     * would throw on first sign and JSch reports the failure as a
     * generic auth error).
     *
     * The intent of "agent forwarding" on Android is *not* to bridge to
     * a system ssh-agent (there isn't one) — it's to let the remote host
     * sign with the user's TabSSH-stored keys when it hops to a further
     * host. Same end-user effect, no socket plumbing.
     */
    private suspend fun populateAgentIdentities(
        jsch: JSch,
        app: io.github.tabssh.TabSSHApplication
    ) = withContext(Dispatchers.IO) {
        val keys = try {
            app.database.keyDao().getAllKeys().first()
        } catch (e: Exception) {
            Logger.w("SSHConnection", "Agent forwarding: failed to enumerate keys: ${e.message}")
            return@withContext
        }
        var added = 0
        for (key in keys) {
            var bytes: ByteArray? = null
            var passphrase: ByteArray? = null
            try {
                bytes = getJSchBytes(key.keyId) ?: continue
                passphrase = app.securePasswordManager
                    .retrievePassword("key_passphrase_${key.keyId}")
                    ?.toByteArray()
                jsch.addIdentity("tabssh-agent-${key.keyId}", bytes, null, passphrase)
                added++
            } catch (e: Exception) {
                Logger.d("SSHConnection", "Agent forwarding: skipping key ${key.keyId}: ${e.message}")
            } finally {
                // Scrub plaintext key + passphrase from the heap; JSch has copied
                // what it needs into its own identity store.
                bytes?.fill(0)
                passphrase?.fill(0)
            }
        }
        Logger.i("SSHConnection", "Agent forwarding: loaded $added/${keys.size} stored keys into JSch identity repository")
    }

    /**
     * Open a shell channel for terminal access.
     *
     * @param forceShell When true, always opens a ChannelShell regardless of
     *   [ConnectionProfile.remoteCommand]. Used for post-init reconnects (e.g.
     *   SourceForge: `create` runs as exec, then we reopen as a plain shell).
     */
    suspend fun openShellChannel(forceShell: Boolean = false): Channel? = withContext(Dispatchers.IO) {
        val currentSession = session
        if (currentSession == null || !currentSession.isConnected) {
            Logger.e("SSHConnection", "Cannot open shell channel: session not connected")
            return@withContext null
        }

        try {
            // Issue #163 — always open a NEW channel on each call. Previous
            // implementation cached and returned the existing shellChannel,
            // which made "open the same profile in two tabs" silently share
            // one stream pair. With the cache gone each tab gets its own
            // ChannelShell on the same Session (multiplexing).

            // Issue #37 — open a `ChannelExec` instead of `ChannelShell` when
            // a RemoteCommand is set. Required for SourceForge-style hosts
            // (`create`), forced-`command="..."` jails in authorized_keys,
            // SFTP-only accounts (`internal-sftp`), gateway/menu hosts.
            //
            // PTY allocation for exec channels is controlled by the `requestTTY`
            // key in `advancedSettings` (populated by SSHConfigParser from ~/.ssh/config
            // or set manually). Semantics match OpenSSH: "yes"/"force" → PTY allocated;
            // "no"/"auto"/absent → no PTY (exec channels are non-interactive by default).
            //
            // We branch with two parallel blocks rather than a generic
            // `ChannelSession` variable because that class is package-private
            // in JSch (see field declaration above).
            val remoteCmd = if (forceShell) null
                           else profile.remoteCommand?.trim()?.takeIf { it.isNotEmpty() }

            if (remoteCmd != null) {
                val exec = currentSession.openChannel("exec") as ChannelExec
                try {
                exec.setCommand(remoteCmd)
                // Respect RequestTTY from advancedSettings (set via ~/.ssh/config import or manual edit).
                // Semantics mirror OpenSSH: "force"/"yes" → allocate PTY; "no" → never; "auto" → no PTY
                // for exec channels (same as OpenSSH default). Absent value defaults to "auto".
                val requestTTY = try {
                    profile.advancedSettings
                        ?.takeIf { it.isNotBlank() }
                        ?.let { org.json.JSONObject(it).optString("requestTTY", "auto") }
                        ?: "auto"
                } catch (e: Exception) { Logger.d("SSHConnection", "openShellChannel failed: ${e.javaClass.simpleName}: ${e.message}"); "auto" }
                if (requestTTY == "yes" || requestTTY == "force") {
                    exec.setPty(true)
                    exec.setPtyType(profile.terminalType)
                }
                // Will be updated by terminal
                exec.setPtySize(80, 24, 0, 0)
                applyEnvVarsTo(exec)
                applyForwardingFlags(currentSession, exec)
                // JSch requires getInputStream/getOutputStream to be called BEFORE
                // connect() to set up the piped stream infrastructure; accessing them
                // after connect() triggers a warning and may return stale references.
                // Capture the pre-connect refs so getInputStream()/getOutputStream()
                // below never has to touch the channel again.
                val execIn  = exec.inputStream
                val execOut = exec.outputStream
                exec.connect()
                shellChannel = exec
                shellChannelRawIn = execIn
                shellChannelRawOut = execOut
                openChannels.add(exec)
                Logger.i("SSHConnection", "Opened exec channel: ${Logger.commandForLogging(remoteCmd)} (pty=$requestTTY)")
                return@withContext exec
                } catch (e: Exception) {
                    // Channel was opened (allocated on the Session) but not yet
                    // tracked in openChannels — disconnect it directly so it
                    // doesn't linger attached to the Session.
                    try { exec.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
                    throw e
                }
            }

            // Default path — login shell.
            val shell = currentSession.openChannel("shell") as ChannelShell
            try {
                shell.setPtyType(profile.terminalType)
                // Will be updated by terminal
                shell.setPtySize(80, 24, 0, 0)
                // Wave 1.2: per-host env vars before channel.connect()
                applyEnvVarsTo(shell)
                applyForwardingFlags(currentSession, shell)
                // JSch requires getInputStream/getOutputStream to be called BEFORE
                // connect() — accessing after connect() triggers a warning and may
                // return stale references. Capture the pre-connect refs so callers
                // read them via getInputStream()/getOutputStream() below without
                // touching the channel a second time.
                val shellIn  = shell.inputStream
                val shellOut = shell.outputStream
                shell.connect()

                shellChannel = shell
                shellChannelRawIn = shellIn
                shellChannelRawOut = shellOut
                openChannels.add(shell)
                Logger.d("SSHConnection", "Shell channel opened (total open: ${openChannels.size})")
                return@withContext shell
            } catch (e: Exception) {
                // Same pre-tracking-failure case as the exec branch above —
                // explicitly disconnect to release the Session slot.
                try { shell.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
                throw e
            }

        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to open shell channel", e)
            return@withContext null
        }
    }

    /**
     * Issue #37 — Resize PTY on whichever channel kind we currently hold.
     *
     * Both `ChannelShell` and `ChannelExec` inherit `setPtySize` from the
     * package-private `ChannelSession`. We can't write the call generically
     * against `ChannelSession`, so dispatch on the public concrete type.
     */
    private fun resizeActiveChannelPty(cols: Int, rows: Int) {
        when (val ch = shellChannel) {
            is ChannelShell -> ch.setPtySize(cols, rows, 0, 0)
            is ChannelExec -> ch.setPtySize(cols, rows, 0, 0)
            // null or some other channel kind we don't manage
            else -> {}
        }
    }

    /**
     * Issue #163 — per-tab PTY resize. Each tab holds its own [Channel];
     * call this with the tab's channel so its dimensions don't bleed onto
     * sibling tabs sharing the same Session.
     */
    fun resizePtyOf(channel: Channel, cols: Int, rows: Int) {
        try {
            when (channel) {
                is ChannelShell -> channel.setPtySize(cols, rows, 0, 0)
                is ChannelExec -> channel.setPtySize(cols, rows, 0, 0)
                else -> {}
            }
        } catch (e: Exception) {
            Logger.w("SSHConnection", "resizePtyOf failed: ${e.message}")
        }
    }

    /**
     * Issue #163 — close ONE tab's channel without tearing down the Session
     * that sibling tabs are still using. Caller (SSHTab) invokes this on
     * tab close. The Session lives until [disconnect] runs.
     */
    fun closeChannel(channel: Channel) {
        if (openChannels.remove(channel)) {
            // Snapshot exit-status BEFORE disconnect — once shellChannel
            // is repointed (or nulled), the reconnect-dialog gate has no
            // way to see the value. JSch sets exitStatus when the remote
            // sends SSH_MSG_CHANNEL_REQUEST exit-status, which arrives
            // before close on a clean `exit`.
            val exit = try { channel.exitStatus } catch (_: Exception) { -1 }
            if (exit >= 0) lastShellExitStatus = exit
            // channel.disconnect() writes a close packet under the session write
            // lock and blocks on a stalled socket. Callers include the main
            // thread (tab onDisconnected), so run it on the teardown scope.
            teardownScope.launch {
                try { channel.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
            }
            // Keep the legacy [shellChannel] pointer pointing at SOMETHING
            // valid if it was the one we just closed — pick any remaining
            // open channel or null out.
            if (shellChannel === channel) {
                shellChannel = openChannels.toList().firstOrNull()
                // The cached pre-connect streams belong to the channel we just
                // closed. Drop them so getInputStream()/getOutputStream() fall
                // back to the (possibly new) shellChannel's own accessors — the
                // JSch warning may return on that fallback path, but preventing
                // a stale-stream read is more important than log noise.
                shellChannelRawIn = null
                shellChannelRawOut = null
            }
            Logger.d("SSHConnection", "Channel closed (remaining: ${openChannels.size}, exit=$exit)")
        }
    }

    /**
     * Issue #163 — true if the underlying JSch Session is still up. Tabs
     * use this to distinguish "my shell exited, session is fine" (don't
     * cascade to wrapper-level disconnect) from "session died, everything
     * is gone" (cascade so the global notification fires).
     */
    fun isSessionAlive(): Boolean = session?.isConnected == true

    /**
     * Health-check entry point called by [io.github.tabssh.services.SSHConnectionService]
     * every 30 s from its monitoring loop.
     *
     * Detects sessions that died silently — JSch keepalive timeout, remote EOF
     * after screen lock, NAT expiry — without going through [handleConnectionError].
     * When the JSch session is dead but our state still reports an active value
     * (CONNECTED / CONNECTING / AUTHENTICATING), this method:
     *   1. Transitions state to DISCONNECTED and fires the onDisconnected listeners
     *      so the service notification updates immediately.
     *   2. Arms [NetworkAwareReconnector] via [NetworkAwareReconnector.onConnectionLost]
     *      so it applies exponential backoff and network gating before the next attempt.
     *
     * Safe to call from any thread — all state writes are coroutine-safe StateFlow
     * assignments and the listener list is a CopyOnWriteArrayList.
     */
    fun triggerReconnectIfDead() {
        // Never connected yet, or already in a terminal / reconnecting state.
        if (!hadSuccessfulConnect) return
        if (!_connectionState.value.isActive()) return
        // JSch session is still alive — nothing to do.
        if (session?.isConnected == true) return
        Logger.w(
            "SSHConnection",
            "Health check: JSch session is dead but state=${_connectionState.value} " +
                "for ${profile.host}:${profile.port} — transitioning to DISCONNECTED"
        )
        _connectionState.value = ConnectionState.DISCONNECTED
        notifyListeners { onDisconnected(id) }
        reconnector?.onConnectionLost()
            ?: Logger.w(
                "SSHConnection",
                "Health check: reconnector is null for ${profile.host} — session will not auto-reconnect"
            )
    }
    
    /**
     * Execute a command on the remote server and return output
     * @param command The command to execute
     * @param timeoutMs Timeout in milliseconds (default: 30 seconds)
     * @return Command output as string
     */
    suspend fun executeCommand(
        command: String,
        timeoutMs: Long = 30000,
        onOutput: ((String) -> Unit)? = null,
        failOnTimeout: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        if (!isConnected()) {
            throw IllegalStateException("Not connected to SSH server")
        }
        
        val currentSession = session ?: throw IllegalStateException("Session is null")

        // Channel leak fix: previously `channel.disconnect()` was only on the
        // happy path inside the try{}. Any exception during connect()/read()
        // left the JSch channel open on the Session until the session itself
        // tore down — under sustained errors (timeouts, etc.) the per-session
        // channel limit was reachable.
        var channel: ChannelExec? = null
        try {
            // Local val alias: the lambda passed to the reader below needs a
            // stable reference — a captured `var` cannot be smart-cast.
            val exec = currentSession.openChannel("exec") as ChannelExec
            channel = exec
            exec.setCommand(command)

            val inputStream = exec.inputStream
            val errorStream = exec.errStream

            exec.connect(timeoutMs.toInt())

            val output = StringBuilder()

            // ExecOutputReader polls available() and suspends while idle so
            // the timeout stays cancellable — a plain blocking read() has no
            // suspension point, so withTimeoutOrNull could never interrupt a
            // dead socket that stops delivering data mid-read.
            val finished = ExecOutputReader.readUntilClosed(inputStream, { exec.isClosed }, output, timeoutMs, onOutput)
            if (!finished) {
                Logger.w("SSHConnection", "executeCommand: no output for ${timeoutMs}ms: ${Logger.commandForLogging(command)}")
                if (failOnTimeout) throw CommandIdleTimeoutException(output.toString(), timeoutMs)
            }

            // Drain stderr after stdout EOF (channel is closed by remote at this point)
            val errorOutput = StringBuilder()
            val buffer = ByteArray(4096)
            while (errorStream.available() > 0) {
                val n = errorStream.read(buffer)
                if (n > 0) errorOutput.append(String(buffer, 0, n, Charsets.UTF_8))
            }

            val exitStatus = exec.exitStatus
            if (exitStatus != 0 && errorOutput.isNotEmpty()) {
                Logger.w("SSHConnection", "Command '${Logger.commandForLogging(command)}' exit $exitStatus — stderr: $errorOutput")
            }

            output.toString()

        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to execute command: ${Logger.commandForLogging(command)}", e)
            throw e
        } finally {
            try { channel?.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
        }
    }
    
    /**
     * Open an SFTP channel for file operations
     */
    suspend fun openSftpChannel(): ChannelSftp? = withContext(Dispatchers.IO) {
        val currentSession = session
        if (currentSession == null || !currentSession.isConnected) {
            Logger.e("SSHConnection", "Cannot open SFTP channel: session not connected")
            return@withContext null
        }
        
        try {
            if (sftpChannel?.isConnected == true) {
                return@withContext sftpChannel
            }
            
            val channel = currentSession.openChannel("sftp") as ChannelSftp
            try {
                channel.connect()
            } catch (e: Exception) {
                // connect() failed — channel was allocated on the Session
                // but never assigned to sftpChannel, so callers can't reach
                // it for cleanup. Disconnect directly to release the slot.
                try { channel.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
                throw e
            }

            sftpChannel = channel
            Logger.d("SSHConnection", "SFTP channel opened")
            return@withContext channel

        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to open SFTP channel", e)
            return@withContext null
        }
    }

    /**
     * Open a fresh, dedicated SFTP channel that is NOT cached in [sftpChannel].
     * The caller owns it and MUST disconnect it when done.
     *
     * [openSftpChannel] returns one shared channel for the whole connection.
     * JSch's ChannelSftp is not thread-safe, so concurrent transfers sharing
     * that single channel corrupt each other. Long-running transfers each take
     * their own channel via this method (SSH multiplexes channels over the one
     * session) so they can run in parallel without stepping on one another.
     */
    suspend fun openDedicatedSftpChannel(): ChannelSftp? = withContext(Dispatchers.IO) {
        val currentSession = session
        if (currentSession == null || !currentSession.isConnected) {
            Logger.e("SSHConnection", "Cannot open dedicated SFTP channel: session not connected")
            return@withContext null
        }

        try {
            val channel = currentSession.openChannel("sftp") as ChannelSftp
            try {
                channel.connect()
            } catch (e: Exception) {
                try { channel.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) }
                throw e
            }
            Logger.d("SSHConnection", "Dedicated SFTP channel opened")
            channel
        } catch (e: Exception) {
            Logger.e("SSHConnection", "Failed to open dedicated SFTP channel", e)
            null
        }
    }

    /**
     * Zero in-memory credential caches without disconnecting. Called by
     * [SSHSessionManager.clearCachedCredentials] when the app moves to the
     * background or a biometric-lock event fires. JSch holds its own copy of
     * the password so live sessions are unaffected; next authentication prompt
     * (e.g. after a reconnect) will re-fetch from [SecurePasswordManager].
     */
    internal fun clearCachedCredentials() {
        cachedPassword = null
        cachedPassphrase = null
        Logger.d("SSHConnection", "Credential cache cleared for ${profile.host}")
    }

    /**
     * Disconnect from the SSH server.
     *
     * Runs on [Dispatchers.IO] via `withContext`: JSch channel teardown,
     * session close, and jump-host cleanup are all blocking socket I/O.
     * Making the function `suspend` enforces the dispatcher at the type-system
     * level — a future Main-thread caller will not compile without wrapping in
     * a launch or withContext, preventing silent ANR regressions.
     */
    /**
     * Run a blocking JSch call off the caller's thread and wait at most
     * [timeoutMs] for it. withTimeout cannot interrupt a blocking call (it only
     * throws after the call returns), so the work runs in its own job and the
     * caller abandons the wait instead.
     */
    private suspend fun runTeardownBounded(label: String, timeoutMs: Long = TEARDOWN_TIMEOUT_MS, block: () -> Unit) {
        val job = teardownScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.d("SSHConnection", "$label suppressed: ${e.message}")
            }
        }
        if (withTimeoutOrNull(timeoutMs) { job.join() } == null) {
            Logger.w("SSHConnection", "$label timed out after ${timeoutMs}ms; abandoning")
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        Logger.i("SSHConnection", "Disconnecting from ${profile.host}")
        val effectiveUser = loginUser
        val duration = if (sessionStartMs > 0) {
            val secs = (System.currentTimeMillis() - sessionStartMs) / 1000
            when {
                secs < 60   -> "${secs}s"
                secs < 3600 -> "${secs / 60}m ${secs % 60}s"
                else        -> "${secs / 3600}h ${(secs % 3600) / 60}m"
            }
        } else null
        val msg = if (duration != null) "Session ended (duration: $duration)" else "Session ended"
        Logger.logHostEvent(profile.id, effectiveUser, profile.host, profile.port, "INFO", msg)
        sessionStartMs = 0

        connectJob?.cancel()
        reconnector?.cancel()
        reconnector = null
        hadSuccessfulConnect = false
        releaseTorUsage()

        // Issue #163 — close every channel a tab opened against this session,
        // not just the legacy single shellChannel pointer. Snapshot the
        // most-recent shell exit-status before disconnecting so the
        // reconnect-dialog gate can still distinguish clean exit (0) from
        // abrupt drop (-1) after this method returns.
        run {
            val exit = try { shellChannel?.exitStatus ?: -1 } catch (_: Exception) { -1 }
            if (exit >= 0) lastShellExitStatus = exit
        }
        val channelsToClose = openChannels.toList()
        openChannels.clear()
        if (channelsToClose.isNotEmpty()) {
            runTeardownBounded("channel disconnect") {
                channelsToClose.forEach { ch -> try { ch.disconnect() } catch (swallowed: Exception) { io.github.tabssh.utils.logging.Logger.d("SSHConnection", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed) } }
            }
        }
        shellChannel = null
        shellChannelRawIn = null
        shellChannelRawOut = null
        // Drop the cached counting-stream wrappers so the next session
        // starts with fresh references and no stale raw-stream pointers.
        countedInRef = null
        countedInWrap = null
        countedOutRef = null
        countedOutWrap = null

        sftpChannel?.let { sftp -> runTeardownBounded("sftp disconnect") { sftp.disconnect() } }
        sftpChannel = null

        // Stop X11 proxy before closing the session so any in-flight relay
        // threads see a closed socket rather than hanging on reads.
        x11Proxy?.stop()
        x11Proxy = null

        // JSch's disconnect() can block indefinitely on a blackholed or
        // half-closed socket (e.g. remote dropped the connection without a
        // clean FIN). Bound it so a hung teardown can't hang the caller —
        // the session reference is still cleared either way.
        val sessionToClose = session
        session = null
        if (sessionToClose != null) {
            runTeardownBounded("session disconnect") { sessionToClose.disconnect() }
        }

        // Disconnect jump host session if active
        if (jumpHostSession != null) {
            Logger.i("SSHConnection", "Disconnecting jump host session")
            try {
                if (jumpHostLocalPort > 0) {
                    jumpHostSession?.delPortForwardingL(jumpHostLocalPort)
                }
            } catch (e: Exception) {
                Logger.w("SSHConnection", "Failed to remove port forwarding", e)
            }
            val jumpToClose = jumpHostSession
            jumpHostSession = null
            jumpHostLocalPort = 0
            if (jumpToClose != null) {
                runTeardownBounded("jump host session disconnect") { jumpToClose.disconnect() }
            }
        }

        cachedPassword = null
        cachedPassphrase = null

        _connectionState.value = ConnectionState.DISCONNECTED
        _errorMessage.value = null

        notifyListeners { onDisconnected(id) }
    }
    
    private fun handleConnectionError(error: Exception) {
        // Build detailed error information
        val errorInfo = buildDetailedErrorInfo(error)

        Logger.e("SSHConnection", "Connection failed: ${errorInfo.userMessage}", error)
        val effectiveUser = loginUser
        val hostLogLevel = if (errorInfo.errorType.contains("AUTH", ignoreCase = true)) "WARN" else "ERROR"
        Logger.logHostEvent(profile.id, effectiveUser, profile.host, profile.port, hostLogLevel, "Connection failed: ${errorInfo.userMessage}")
        sessionStartMs = 0

        _connectionState.value = ConnectionState.ERROR
        _errorMessage.value = errorInfo.userMessage
        _detailedError.value = errorInfo
        notifyListeners { onError(id, error) }

        if (!hadSuccessfulConnect) releaseTorUsage()

        // Auth-fail markers JSch actually emits — substring matches on
        // "password" / "publickey" alone caught unrelated kex failures.
        val isAuthError = isAuthRejection(error.message)

        // Audit logging — best-effort, fire-and-forget so a logging failure
        // never interferes with error reporting or reconnect logic. Only real
        // authentication rejections are recorded — timeouts, DNS failures and
        // other transport errors used to flood the audit log as fake auth
        // failures (K4).
        if (isAuthError) {
            try {
                val app = context.applicationContext as? io.github.tabssh.TabSSHApplication
                val audit = app?.auditLogManager
                if (audit != null) {
                    scope.launch(Dispatchers.IO) {
                        try {
                            audit.logAuthFailure(profile, id, "unknown", error.message ?: "")
                        } catch (e: Exception) {
                            Logger.w("SSHConnection", "Audit log (authFailure) failed: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                Logger.w("SSHConnection", "Audit log (authFailure) dispatch failed: ${e.message}")
            }
        }

        if (isAuthError) {
            Logger.i("SSHConnection", "Auth error — not retrying")
            return
        }
        if (!hadSuccessfulConnect) {
            Logger.i("SSHConnection", "Initial connect failed — not auto-retrying")
            return
        }

        // Delegate reconnection to NetworkAwareReconnector which handles:
        //  - exponential backoff (5 s → … → 5 min cap)
        //  - pausing when the device is offline (no wasted retries)
        //  - immediate wake when the network link returns
        //  - 5-minute fallback poll for missed network callbacks
        reconnector?.onConnectionLost()
            ?: Logger.w("SSHConnection", "reconnector is null after successful connect — this is a bug")
    }

    private fun releaseTorUsage() {
        io.github.tabssh.protocols.tor.TorManager.getInstance(context)
            .releaseUsage(torUsageOwner)
        resolvedTorPort = 0
    }
    
    /**
     * Build detailed error information with diagnostics and solutions
     */
    private fun buildDetailedErrorInfo(error: Exception): SSHConnectionErrorInfo {
        return classifyError(error, error, depth = 0)
    }

    /**
     * Dispatches [effective] through the classifier `when`. [original] is the
     * outermost exception actually thrown by JSch (kept for the technical
     * details / "exception" field so the UI still shows what JSch reported),
     * while [effective] is the exception currently being matched — it starts
     * as [original] and becomes `.cause` on each unwrap so a JSch-wrapped
     * `SocketTimeoutException`/`UnknownHostException`/etc. reaches its real
     * branch instead of falling into the generic JSchException `else`.
     * [depth] bounds the unwrap to guard against a pathological cyclic cause
     * chain.
     */
    private fun classifyError(effective: Exception, original: Exception, depth: Int): SSHConnectionErrorInfo {
        return when (effective) {
            is AuthDroppedException -> SSHConnectionErrorInfo(
                errorType = "Connection Closed",
                userMessage = "${profile.host}:${profile.port} closed the connection before sign-in finished",
                technicalDetails = buildString {
                    appendLine("Target: $loginUser@${profile.host}:${profile.port}")
                    appendLine("Message: ${effective.message}")
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Try again; the server may be busy or the network unstable",
                    "• Check the server's LoginGraceTime and MaxStartups settings"
                ),
                exception = original
            )

            is SocketTimeoutException -> SSHConnectionErrorInfo(
                errorType = "Connection Timeout",
                userMessage = "Connection to ${profile.host}:${profile.port} timed out after ${profile.connectTimeout}s",
                technicalDetails = buildString {
                    appendLine("Exception: ${effective.javaClass.simpleName}")
                    appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                    appendLine("Timeout: ${profile.connectTimeout}s")
                    appendLine("Proxy: ${describeEffectiveRoute()}")
                    if (profile.portKnockEnabled == true) {
                        // The knock sequence is the shared secret that opens the
                        // firewall — report only that knocking is configured.
                        appendLine("Port Knock: Enabled")
                    }
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Check if the server is running and accessible",
                    "• Verify the hostname/IP address is correct",
                    "• Ensure port ${profile.port} is not blocked by firewall",
                    "• Try increasing connection timeout in settings",
                    "• Check your network connection",
                    "• If using port knocking, verify the sequence is correct"
                ),
                exception = original
            )

            is UnknownHostException -> SSHConnectionErrorInfo(
                errorType = "Unknown Host",
                userMessage = "Cannot resolve hostname: ${profile.host}",
                technicalDetails = buildString {
                    appendLine("Exception: ${effective.javaClass.simpleName}")
                    appendLine("Hostname: ${profile.host}")
                    appendLine("Port: ${profile.port}")
                    appendLine("Message: ${effective.message}")
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Check if the hostname is spelled correctly",
                    "• Try using IP address instead of hostname",
                    "• Verify DNS settings on your device",
                    "• Check if you have internet connectivity",
                    "• Test the hostname in a browser or ping tool"
                ),
                exception = original
            )

            is ConnectException -> SSHConnectionErrorInfo(
                errorType = "Connection Refused",
                userMessage = "Server at ${profile.host}:${profile.port} refused connection",
                technicalDetails = buildString {
                    appendLine("Exception: ${effective.javaClass.simpleName}")
                    appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                    appendLine("Message: ${effective.message}")
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Verify SSH server is running on port ${profile.port}",
                    "• Check if firewall is blocking the connection",
                    "• Ensure the port number is correct (default: 22)",
                    "• Server may not be accepting connections",
                    "• Try connecting from another device to verify server status"
                ),
                exception = original
            )

            is java.net.NoRouteToHostException -> SSHConnectionErrorInfo(
                errorType = "No Route To Host",
                userMessage = "No route to ${profile.host}:${profile.port} — the network can't reach this host",
                technicalDetails = buildString {
                    appendLine("Exception: ${effective.javaClass.simpleName}")
                    appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                    appendLine("Message: ${effective.message}")
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Check the host is reachable from this network (VPN, routing, firewall)",
                    "• Verify the IP address/subnet is correct",
                    "• Try switching between WiFi and mobile data",
                    "• If the host is on a private network, confirm the VPN is connected"
                ),
                exception = original
            )

            is SocketException -> SSHConnectionErrorInfo(
                errorType = "Network Error",
                userMessage = "Network error: ${effective.message}",
                technicalDetails = buildString {
                    appendLine("Exception: ${effective.javaClass.simpleName}")
                    appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                    appendLine("Message: ${effective.message}")
                    appendLine("\nStack Trace:")
                    appendLine(original.stackTraceToString())
                },
                possibleSolutions = listOf(
                    "• Check your network connection",
                    "• Try switching between WiFi and mobile data",
                    "• Server may have dropped the connection",
                    "• Check if there's a network proxy interfering",
                    "• Restart your network connection"
                ),
                exception = original
            )

            is JSchException -> {
                val msg = effective.message ?: "Unknown SSH error"
                when {
                    msg.contains("HostKey has been changed", ignoreCase = true) ||
                    msg.contains("host key", ignoreCase = true) ||
                    msg.contains("UnknownHostKey", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Host Key Mismatch",
                        userMessage = "The host key for ${profile.host}:${profile.port} does not match the saved key",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• This can mean the server was reinstalled — or a man-in-the-middle attack",
                            "• Verify the new host key out-of-band before trusting it",
                            "• If expected, remove the old saved key and reconnect",
                            "• Do not proceed if you cannot verify the change"
                        ),
                        exception = original
                    )

                    msg.contains("Too many authentication failures", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Too Many Authentication Failures",
                        userMessage = "Server closed the connection after too many failed authentication attempts",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Auth Type: ${profile.authType}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• The server has a MaxAuthTries limit — wait before retrying",
                            "• Remove unused keys from your SSH agent/app to reduce offered keys",
                            "• Verify the correct key or password is being used",
                            "• Check server logs for the exact rejection reason"
                        ),
                        exception = original
                    )

                    msg.contains("session is down", ignoreCase = true) ||
                    msg.contains("channel is not opened", ignoreCase = true) ||
                    msg.contains("SSH_MSG_DISCONNECT", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Session Closed",
                        userMessage = "The server closed the SSH session",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Server may have an idle timeout or ClientAliveInterval limit",
                            "• Check server logs for why the session was terminated",
                            "• Server may be under load, restarting, or shutting down",
                            "• Try reconnecting"
                        ),
                        exception = original
                    )

                    msg.contains("invalid privatekey", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Wrong Key Passphrase",
                        userMessage = "The passphrase for this SSH key appears to be incorrect",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("SSH Key ID: ${profile.keyId ?: "None"}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Re-enter the key passphrase and try again",
                            "• Verify this is the correct key for this connection",
                            "• Re-import the key if the passphrase was recently changed"
                        ),
                        exception = original
                    )

                    msg.contains("Auth cancel", ignoreCase = true) ||
                    msg.contains("no methods available", ignoreCase = true) -> {
                    // The usual cause: the server refused the stored key and the connection has no saved password
                    // to fall back on, so every other method the server offered had nothing to send.
                    val keyRefused = keyOfferedToServer && cachedPassword == null
                    SSHConnectionErrorInfo(
                        errorType = if (keyRefused) "SSH Key Rejected" else "Unsupported Auth Method",
                        userMessage = if (keyRefused) {
                            "The server refused this connection's SSH key, and no password is saved to fall back on"
                        } else {
                            "The server does not accept any authentication method this app offered"
                        },
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Auth Type: ${profile.authType}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = if (keyRefused) listOf(
                            "• Add this key's public half to ~/.ssh/authorized_keys for ${loginUser} on the server",
                            "• Or pick the key the server already trusts in this connection's auth settings",
                            "• Or save a password for this connection so it can fall back to it"
                        ) else listOf(
                            "• Check server's sshd_config: AuthenticationMethods, PubkeyAuthentication, PasswordAuthentication",
                            "• Try a different auth type (key vs password vs keyboard-interactive)",
                            "• Verify the account allows the auth method configured here"
                        ),
                        exception = original
                    )
                    }

                    msg.contains("Auth fail", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Authentication Failed",
                        userMessage = "Authentication failed for ${loginUser}@${profile.host}",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Auth Type: ${profile.authType}")
                            appendLine("Message: ${effective.message}")
                            if (profile.authType == AuthType.PUBLIC_KEY.name) {
                                appendLine("SSH Key ID: ${profile.keyId ?: "None"}")
                            }
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = if (profile.authType == AuthType.PUBLIC_KEY.name) {
                            listOf(
                                "• Verify the SSH key is correct and authorized on server",
                                "• Check ~/.ssh/authorized_keys on the server",
                                "• Ensure the private key matches the public key on server",
                                "• Try using password authentication instead",
                                "• Check if key passphrase is correct (if encrypted)",
                                "• Server may require specific key types (RSA/ECDSA/Ed25519)"
                            )
                        } else {
                            listOf(
                                "• Check username and password are correct",
                                "• Verify the user account exists on the server",
                                "• Account may be locked or disabled",
                                "• Try SSH key authentication instead",
                                "• Check server logs for authentication errors",
                                "• Server may require different auth method (keyboard-interactive)"
                            )
                        },
                        exception = original
                    )

                    msg.contains("Connection refused", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Connection Refused",
                        userMessage = "Server at ${profile.host}:${profile.port} refused connection",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Verify SSH server is running: sudo systemctl status sshd",
                            "• Check if firewall is blocking port ${profile.port}",
                            "• Ensure the port number is correct (default: 22)",
                            "• Server may not be accepting connections",
                            "• Check server's sshd_config: AllowUsers, DenyUsers, etc."
                        ),
                        exception = original
                    )

                    // Compensator for the missing .cause unwrap on older JSch
                    // builds where the wrapped UnknownHostException never
                    // surfaces as a real .cause — JSch's own wrapped message
                    // still names the class, so this substring match is the
                    // one reliable signal in that case. Cause-unwrapping
                    // above (see classifyError's else branch) now handles
                    // this correctly whenever a real .cause is present; this
                    // stays as a fallback for when it isn't.
                    msg.contains("UnknownHostException", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Unknown Host",
                        userMessage = "Cannot resolve hostname: ${profile.host}",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Hostname: ${profile.host}")
                            appendLine("Port: ${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Check if the hostname is spelled correctly",
                            "• Try using IP address instead of hostname",
                            "• Verify DNS settings on your device",
                            "• Check if you have internet connectivity"
                        ),
                        exception = original
                    )

                    msg.contains("Algorithm", ignoreCase = true) -> SSHConnectionErrorInfo(
                        errorType = "Algorithm Mismatch",
                        userMessage = "Server and client don't have compatible algorithms",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Server may be using outdated/deprecated algorithms",
                            "• Try enabling legacy algorithms in Settings → Security",
                            "• Update the SSH server to support modern algorithms",
                            "• Check server's sshd_config: Ciphers, MACs, KexAlgorithms",
                            "• Consider upgrading server SSH version"
                        ),
                        exception = original
                    )

                    else -> {
                        // Nothing in this JSchException's own message matched a
                        // known pattern — unwrap one more level of .cause (if
                        // any) and re-dispatch through the same classifier
                        // before giving up to the generic "SSH Error" bucket,
                        // so a JSch-wrapped SocketTimeoutException/
                        // UnknownHostException/etc. reaches its real branch.
                        val nextCause = effective.cause as? Exception
                        if (depth < 5 && nextCause != null && nextCause !== effective) {
                            classifyError(nextCause, original, depth + 1)
                        } else {
                            SSHConnectionErrorInfo(
                                errorType = "SSH Error",
                                userMessage = msg,
                                technicalDetails = buildString {
                                    appendLine("Exception: ${effective.javaClass.simpleName}")
                                    appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                                    appendLine("Message: ${effective.message}")
                                    appendLine("\nStack Trace:")
                                    appendLine(original.stackTraceToString())
                                },
                                possibleSolutions = listOf(
                                    "• Check all connection parameters are correct",
                                    "• Try connecting with ssh command line to verify server",
                                    "• Check server logs: /var/log/auth.log or /var/log/secure",
                                    "• Enable debug logging in app settings for more details",
                                    "• Report this issue if problem persists"
                                ),
                                exception = original
                            )
                        }
                    }
                }
            }

            is SSHException -> {
                val msg = effective.message ?: "Unknown SSH connection error"
                if (msg.contains("Jump host", ignoreCase = true) || msg.contains("Proxy", ignoreCase = true)) {
                    SSHConnectionErrorInfo(
                        errorType = "Proxy / Jump Host Failed",
                        userMessage = msg,
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Proxy: ${describeEffectiveRoute()}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nCaused by:")
                            effective.cause?.let {
                                appendLine(it.javaClass.simpleName + ": " + it.message)
                            }
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Verify the jump host / proxy is reachable and its credentials are correct",
                            "• Check the jump host's own SSH key is authorized",
                            "• Confirm the proxy type and address are configured correctly",
                            "• Try connecting to the jump host directly to isolate the failure"
                        ),
                        exception = original
                    )
                } else {
                    SSHConnectionErrorInfo(
                        errorType = "SSH Connection Error",
                        userMessage = msg,
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nCaused by:")
                            effective.cause?.let {
                                appendLine(it.javaClass.simpleName + ": " + it.message)
                            }
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Review connection settings for errors",
                            "• Check server accessibility",
                            "• Try connecting with standard SSH tools to verify",
                            "• Check app permissions and network settings",
                            "• Enable debug logging for more details"
                        ),
                        exception = original
                    )
                }
            }

            else -> {
                // No direct match on this exception — try unwrapping one more
                // level of .cause and re-dispatching before giving up to the
                // generic "Unknown Error" bucket. This is what lets a
                // JSch-wrapped SocketTimeoutException (message:
                // "Session.connect: java.net.SocketTimeoutException: Read
                // timed out") reach the real "Connection Timeout" branch
                // above instead of landing here.
                val nextCause = effective.cause as? Exception
                if (depth < 5 && nextCause != null && nextCause !== effective) {
                    classifyError(nextCause, original, depth + 1)
                } else {
                    SSHConnectionErrorInfo(
                        errorType = "Unknown Error",
                        userMessage = effective.message ?: "An unexpected error occurred",
                        technicalDetails = buildString {
                            appendLine("Exception: ${effective.javaClass.simpleName}")
                            appendLine("Target: ${loginUser}@${profile.host}:${profile.port}")
                            appendLine("Message: ${effective.message}")
                            appendLine("\nStack Trace:")
                            appendLine(original.stackTraceToString())
                        },
                        possibleSolutions = listOf(
                            "• Try restarting the app",
                            "• Check device has sufficient memory",
                            "• Clear app cache if problem persists",
                            "• Report this error to developers with debug logs",
                            "• Try a different connection method"
                        ),
                        exception = original
                    )
                }
            }
        }
    }
    
    /**
     * Get input stream for shell channel
     */
    /**
     * Push a new PTY size to the remote shell. Called whenever the local
     * terminal view resizes (rotation, IME show/hide, font-size change).
     * Without this, the remote sees the initial 80×24 forever and lines
     * wrap at column 80 even when the local view is ~55 columns wide —
     * which is what "terminal reports 80 cols but actual is closer to 55"
     * looked like in the wild.
     */
    fun resizePty(cols: Int, rows: Int) {
        try {
            // Issue #37 — dispatch on the concrete channel subtype since the
            // shared parent (ChannelSession) is package-private in JSch.
            resizeActiveChannelPty(cols, rows)
            Logger.d("SSHConnection", "Pushed PTY size to remote: ${cols}x${rows}")
        } catch (e: Exception) {
            Logger.w("SSHConnection", "setPtySize failed: ${e.message}")
        }
    }

    // Cached counting wrappers around the active shellChannel streams.
    // Recreated whenever shellChannel changes so the underlying JSch pipe
    // is always the live one. Wrapping at this single accessor point is
    // sufficient because every shell I/O path in the app goes through
    // getInputStream()/getOutputStream() (Termux bridge, SSHTab, exec).
    // The two wrappers below are read and written from different threads (the
    // terminal read pump and the input writer), so the transferred-byte
    // counter is bumped via StateFlow.update — a plain `value = value + n`
    // read-modify-write loses increments under that interleaving.
    private var countedInRef: InputStream? = null
    private var countedInWrap: InputStream? = null
    private var countedOutRef: OutputStream? = null
    private var countedOutWrap: OutputStream? = null

    @Synchronized
    fun getInputStream(): InputStream? {
        // Prefer the pre-connect raw ref captured in openShellChannel; fall back
        // to the channel accessor only if the ref hasn't been set yet (defensive
        // — every openShellChannel path stores it).
        val raw = shellChannelRawIn ?: shellChannel?.inputStream ?: return null
        if (countedInRef !== raw) {
            countedInRef = raw
            countedInWrap = object : InputStream() {
                override fun read(): Int {
                    val b = raw.read()
                    if (b >= 0) _bytesTransferred.update { it + 1L }
                    return b
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = raw.read(b, off, len)
                    if (n > 0) _bytesTransferred.update { it + n.toLong() }
                    return n
                }
                override fun available(): Int = raw.available()
                override fun close() = raw.close()
            }
        }
        return countedInWrap
    }

    /**
     * Get output stream for shell channel
     */
    @Synchronized
    fun getOutputStream(): OutputStream? {
        // Same pre-connect ref preference as getInputStream() above.
        val raw = shellChannelRawOut ?: shellChannel?.outputStream ?: return null
        if (countedOutRef !== raw) {
            countedOutRef = raw
            countedOutWrap = object : OutputStream() {
                override fun write(b: Int) {
                    raw.write(b)
                    _bytesTransferred.update { it + 1L }
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    raw.write(b, off, len)
                    if (len > 0) _bytesTransferred.update { it + len.toLong() }
                }
                override fun flush() = raw.flush()
                override fun close() = raw.close()
            }
        }
        return countedOutWrap
    }

    /**
     * Last exit status reported by the remote shell channel, or -1 if
     * unknown / not yet reported. JSch fills this in from the SSH
     * "exit-status" message when the remote shell terminates cleanly
     * (e.g. user typed `exit`/`logout` → bash sends 0). For sudden
     * disconnects (network drop, server kill) the channel tears down
     * without an exit-status message and JSch leaves the field at -1,
     * which is exactly the discriminator the UI wants for "clean exit
     * vs unexpected disconnect — should we offer reconnect?".
     */
    fun getShellExitStatus(): Int {
        if (intentionalClose) return 0
        val live = try { shellChannel?.exitStatus ?: -1 } catch (e: Exception) { Logger.d("SSHConnection", "getShellExitStatus failed: ${e.javaClass.simpleName}: ${e.message}"); -1 }
        return if (live >= 0) live else lastShellExitStatus
    }

    /**
     * Signal that this disconnect is intentional (user-initiated from the
     * notification shade or a similar explicit action). After this call,
     * [getShellExitStatus] returns 0 so [TabTerminalActivity] closes the
     * tab cleanly instead of showing the reconnect dialog.
     */
    fun markIntentionalClose() {
        intentionalClose = true
        lastShellExitStatus = 0
    }
    
    /**
     * Check if connection is active
     */
    fun isConnected(): Boolean = session?.isConnected == true && _connectionState.value.isConnected()
    
    /**
     * Get connection statistics
     */
    fun getConnectionStats(): ConnectionStats {
        val currentSession = session
        return ConnectionStats(
            serverVersion = currentSession?.serverVersion ?: "Unknown",
            clientVersion = currentSession?.clientVersion ?: "Unknown",
            bytesTransferred = _bytesTransferred.value,
            isConnected = isConnected()
        )
    }
    
    /**
     * Add connection listener
     */
    fun addConnectionListener(listener: ConnectionListener) {
        listeners.add(listener)
    }
    
    /**
     * Remove connection listener
     */
    fun removeConnectionListener(listener: ConnectionListener) {
        listeners.remove(listener)
    }
    
    private inline fun notifyListeners(action: ConnectionListener.() -> Unit) {
        listeners.forEach { it.action() }
    }
}

/**
 * Connection statistics data class
 */
data class ConnectionStats(
    val serverVersion: String,
    val clientVersion: String,
    val bytesTransferred: Long,
    val isConnected: Boolean
)

/**
 * SSH-specific exception
 */
class SSHException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Interface for connection events
 */
interface ConnectionListener {
    fun onConnecting(connectionId: String) {}
    fun onAuthenticating(connectionId: String) {}
    fun onConnected(connectionId: String) {}
    fun onDisconnected(connectionId: String) {}
    fun onError(connectionId: String, error: Exception) {}
    fun onDataReceived(connectionId: String, data: ByteArray) {}
}

/** A command printed nothing for [idleMs]; [partialOutput] is what it had produced by then. */
class CommandIdleTimeoutException(val partialOutput: String, val idleMs: Long) :
    Exception("No output for ${idleMs / 1000}s")
