package io.github.tabssh.hypervisor.console.rfb

import io.github.tabssh.R
import io.github.tabssh.hypervisor.console.ConsoleAuthException
import io.github.tabssh.hypervisor.console.ConsoleDisconnectClassifier
import io.github.tabssh.hypervisor.console.ConsoleDisconnectReason
import io.github.tabssh.hypervisor.console.ConsoleProtocolException
import io.github.tabssh.hypervisor.console.ConsoleTlsException
import io.github.tabssh.hypervisor.console.rfb.PixelFormat.Companion.toBytes
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * RFB 3.8 client state machine.
 *
 * Runs entirely on a dedicated background thread. Callers post pointer/key
 * events from any thread via the send* methods (internally synchronized on
 * the output stream).
 *
 * Lifecycle:
 *   1. Construct with the transport streams (from ConsoleWebSocketClient).
 *   2. Set [listener] before calling [start].
 *   3. [start] spawns the reader thread; returns immediately.
 *   4. [stop] tears down the thread and closes streams.
 *
 * The framebuffer is an ARGB_8888 IntArray maintained here and exposed
 * to the listener via [RfbListener.onFramebufferUpdate] with the dirty
 * rectangle — the listener (VncView) copies the updated region.
 */
class RfbClient(
    private val inputStream: InputStream,
    private val outputStream: OutputStream,
    /** VNC password for SECURITY_VNC_AUTH / VeNCrypt Vnc/Plain sub-types; null means None-only connections. */
    private val vncPassword: String? = null,
    /** Underlying TCP socket; required for VeNCrypt TLS upgrade (stream replacement). */
    private val rawSocket: Socket? = null,
    /** Hostname used for TLS SNI during VeNCrypt handshake. */
    private val tlsHost: String? = null,
    /** Port used for TLS SNI hint (informational); not sent over the wire. */
    private val tlsPort: Int = 5900,
    /** Whether to verify the server certificate during VeNCrypt TLS upgrade. */
    private val tlsVerify: Boolean = false,
    /** Username for VeNCrypt Plain sub-types. */
    private val vncUsername: String? = null,
    /**
     * The security type the user demanded for this host, as stored on
     * `VncHost.securityType`: `"auto"`, `"none"`, `"vnc_auth"`,
     * `"vencrypt_tls_none"`, or `"vencrypt_x509_none"`.
     *
     * `"auto"` (the default) keeps the built-in preference order — VeNCrypt,
     * then None, then VNC auth. Any other value restricts the handshake to
     * exactly that type and fails with a clear message when the server does
     * not offer it, rather than silently negotiating something the user did
     * not ask for.
     */
    private val securityType: String = SECURITY_PREF_AUTO,
    /**
     * When true, operate in text-console mode:
     *  - ClientInit shared-flag = 0 (exclusive access) instead of 1 (shared)
     *  - Support ExtendedDesktopSize for client-initiated resize
     *
     * The encodings advertised are the same full [PREFERRED_ENCODINGS] list
     * as GUI mode — consoleMode does not currently restrict which pixel
     * encodings are negotiated. Whether it should (e.g. to save CPU on a
     * text-only console) is a deliberately deferred user decision, not a
     * bug.
     */
    val consoleMode: Boolean = false
) {
    companion object {
        private const val TAG = "RfbClient"

        /**
         * Values of `VncHost.securityType`, written by the security-type
         * dropdown in `VncHostEditActivity` and honoured by [authenticate].
         */
        const val SECURITY_PREF_AUTO = "auto"
        const val SECURITY_PREF_NONE = "none"
        const val SECURITY_PREF_VNC_AUTH = "vnc_auth"
        const val SECURITY_PREF_VENCRYPT_TLS_NONE = "vencrypt_tls_none"
        const val SECURITY_PREF_VENCRYPT_X509_NONE = "vencrypt_x509_none"

        /**
         * If this many milliseconds pass without receiving a FramebufferUpdate,
         * the keepalive thread sends a non-incremental FBUR so the server always
         * has an outstanding request.
         *
         * QEMU discards (rather than queues) stale FBURs on some builds: after
         * responding to the initial FBUR with the first framebuffer dump, it
         * waits for the NEXT FBUR before queuing subsequent dirty-region updates.
         * When the client's FBUR loop only fires after receiving an update, a
         * static screen (no server-side changes) means no FBUR is ever re-sent —
         * so QEMU has no pending request when keyboard input later makes the
         * framebuffer dirty, and the update is silently dropped.  The keepalive
         * ensures a FBUR is always outstanding.
         */
        private const val KEEPALIVE_MS = 2_000L

        /**
         * Upper bound on every length-prefixed blob the server can make us
         * allocate: failure-reason strings, the desktop name, ServerCutText,
         * and cursor bitmaps.  The server is untrusted (IDEA.md § Trust
         * boundaries) and each of these is a plain U32/U16 off the wire, so
         * without a cap a single hostile field is an out-of-memory kill.
         * 16 MB is far above any legitimate value.
         */
        private const val MAX_BLOB_BYTES = 16 * 1024 * 1024

        /** Cap for U32-prefixed failure-reason strings during the handshake. */
        private const val MAX_REASON_LEN = 64 * 1024

        /**
         * Largest framebuffer we will allocate, in pixels.  Dimensions arrive as
         * U16 pairs, so a hostile 65535×65535 resize would overflow Int and
         * produce a negative allocation size.  64 megapixels covers any real
         * display (8K is 33 Mpx).
         */
        private const val MAX_FB_PIXELS = 64 * 1024 * 1024

        internal fun isIpAddressLiteral(host: String): Boolean {
            val address = host.removeSurrounding("[", "]")
            if (address.contains(':')) {
                return runCatching {
                    java.net.InetAddress.getByName(address) is java.net.Inet6Address
                }.getOrDefault(false)
            }
            val octets = address.split('.')
            return octets.size == 4 && octets.all { octet ->
                octet.isNotEmpty() && octet.length <= 3 && octet.all(Char::isDigit) &&
                    octet.toIntOrNull()?.let { it in 0..255 } == true
            }
        }

        /**
         * Encodings advertised to the server, in preference order.
         *
         * Both GUI and console-mode connections use this list.  The only
         * behavioural difference between the two modes is the ClientInit
         * shared-flag (0 = exclusive for [consoleMode], 1 = shared otherwise).
         *
         * ENC_EXTENDED_DESKTOP_SIZE is always advertised so the server knows
         * we understand client-initiated resize.  We do NOT send
         * SetDesktopSize immediately on connect; instead we wait for the
         * server to send an unsolicited ExtendedDesktopSize rect (reason=0)
         * which confirms it supports the extension.  See [sendSetDesktopSize].
         */
        private val PREFERRED_ENCODINGS = intArrayOf(
            // ── Pixel encodings (preference order) ───────────────────────────
            // ZRLE is listed before Tight so that QEMU/Proxmox use ZRLE.
            // QEMU's Tight encoder follows the original Tight spec (always emits
            // a FilterID byte after the compression-control byte, even for
            // BasicCompression compTypes 0x0–0x3 where the TigerVNC extension
            // omits it). Our Tight decoder follows the TigerVNC convention; on
            // QEMU it reads that FilterID=0x00 as compact_len=0, consuming zero
            // compressed bytes and leaving the entire payload in the stream →
            // stream desync → screen frozen. ZRLE is fully spec-compliant and
            // works correctly with both QEMU and TigerVNC.
            // preferred: works with QEMU and TigerVNC
            RfbConstants.ENC_ZRLE,
            // TigerVNC / libvirt; QEMU uses ZRLE above
            RfbConstants.ENC_TIGHT,
            RfbConstants.ENC_ZLIB,
            RfbConstants.ENC_HEXTILE,
            // compact RRE fallback
            RfbConstants.ENC_CORRE,
            RfbConstants.ENC_COPY_RECT,
            RfbConstants.ENC_RRE,
            RfbConstants.ENC_RAW,
            // ── Desktop resize ────────────────────────────────────────────────
            // standard -308 (IANA)
            RfbConstants.ENC_EXTENDED_DESKTOP_SIZE,
            // QEMU alias -52
            RfbConstants.ENC_QEMU_EXTENDED_DESKTOP_SIZE,
            // legacy server-side resize
            RfbConstants.ENC_DESKTOP_SIZE,
            // ── Cursor ───────────────────────────────────────────────────────
            // RGBA cursor
            RfbConstants.ENC_CURSOR_WITH_ALPHA,
            // 1-bit-mask cursor
            RfbConstants.ENC_CURSOR,
            // X11 1-bit cursor (legacy)
            RfbConstants.ENC_XCURSOR,
            // pointer position updates
            RfbConstants.ENC_POINTER_POS,
            // ── Control flow / sync ──────────────────────────────────────────
            // consume fence messages
            RfbConstants.ENC_FENCE,
            // end-of-update marker
            RfbConstants.ENC_LAST_RECT,
            // advertise CU support
            RfbConstants.ENC_CONTINUOUS_UPDATES,
            // ── Metadata ─────────────────────────────────────────────────────
            // desktop name changes
            RfbConstants.ENC_DESKTOP_NAME,
            // QEMU LED state (pseudo-rect)
            RfbConstants.ENC_LED_STATE
        )
    }

    var listener: RfbListener? = null

    /**
     * Session-end hook for the tab close-policy gate. Fired exactly once when
     * the reader loop ends for any reason OTHER than a user-initiated [stop]
     * (stop() clears `running` first, so its EOF/interrupt never reaches this).
     * Lives on the client — not the view listener — because view-level
     * listeners are detached whenever the tab's page is recycled, and a
     * disconnect while unbound must still reach the owning tab.
     */
    @Volatile var onSessionEnded: ((ConsoleDisconnectReason, String) -> Unit)? = null

    /**
     * True only while the event loop is blocked reading the NEXT message-type
     * byte — the sole stream position where a server EOF is an orderly close.
     * Written by the reader thread, read by the same thread in the catch
     * handler; volatile for visibility if the thread is ever swapped.
     */
    @Volatile private var atMessageBoundary = false

    /** One-shot latch so [onSessionEnded] can never fire twice. */
    private val sessionEndFired = AtomicBoolean(false)

    /**
     * When false, [sendSetDesktopSize] is a no-op. Set to false for servers
     * (e.g. Proxmox vncproxy) that close the WebSocket after rejecting a
     * SetDesktopSize request with ExtendedDesktopSize status=3. Automatically
     * flipped to false when the server returns a non-zero status code for a
     * client-initiated resize so we never hammer a server that can't resize.
     */
    var canRequestResize: Boolean = true

    /**
     * Server-class profile, populated during [serverInit] from the ServerInit
     * desktop name.  Defaults to an UNKNOWN profile with spec-default
     * capabilities for the period between construction and successful
     * handshake.  Read by [sendSetDesktopSize] and the keepalive loop; do
     * not mutate after [serverInit] returns.
     */
    var serverProfile: VncServerProfile = VncServerProfile.detect("")
        private set

    /**
     * Set to true the first time the server sends an unsolicited
     * ExtendedDesktopSize rectangle (reason=0, status=0).  Until this flag
     * is set, [sendSetDesktopSize] is a no-op — sending SetDesktopSize before
     * the server signals support causes QEMU to reject it and close the
     * connection (observed: reason=1 status=3 → EOF).
     */
    private var serverSupportsExtendedDesktopSize = false

    /**
     * Set to true the first time the server advertises [RfbConstants.ENC_CONTINUOUS_UPDATES]
     * as a pseudo-rect, and we have replied with EnableContinuousUpdates for the
     * full framebuffer.  Guards against re-enabling on every subsequent advertisement
     * (TigerVNC re-sends the capability inside each FramebufferUpdate when the
     * server is configured to do so).
     */
    private var continuousUpdatesEnabled = false

    /**
     * Set to true when we just received an ExtendedDesktopSize rejection.
     * When the server closes the connection in that window (QEMU behaviour),
     * we treat it as a clean disconnect rather than a protocol error so the
     * UI does not show a red error banner.
     */
    @Volatile private var pendingResizeRejection = false

    /** True from sending SetDesktopSize until the server answers it. */
    @Volatile private var resizeAwaitingReply = false

    /**
     * True when a connection that closes now was closed over a resize: one was refused, or one was never answered.
     * [canRequestResize] cannot tell, since it is also off from the start for servers known to refuse resizes.
     */
    val closedByResize: Boolean get() = pendingResizeRejection || resizeAwaitingReply

    /**
     * Minor version of the RFB protocol agreed with this server during [handshake].
     * 3 = RFB 3.3 (U32 security type, no SecurityResult for None)
     * 7 = RFB 3.7 (type list, no SecurityResult for None)
     * 8 = RFB 3.8 (type list, SecurityResult always present)
     * Defaults to 8; overwritten during [handshake] from the server's greeting.
     */
    private var negotiatedMinor = 8

    private var din = DataInputStream(inputStream.buffered(65536))
    private var dout = DataOutputStream(outputStream)

    // guards all writes to dout
    private val outLock = Any()

    private val running = AtomicBoolean(false)
    private var readerThread: Thread? = null
    private var keepaliveThread: Thread? = null

    /**
     * When true, all FramebufferUpdateRequests are suspended (both the reader
     * thread's ~60fps incremental driver and the keepalive thread) without
     * tearing down the transport. RFB is request-driven, so once no FBUR is
     * outstanding the server stops sending FramebufferUpdates and the reader
     * thread blocks harmlessly on the next read — no pipe writes, no busy loop.
     * Used to hold a connection open while the app is backgrounded. See
     * [pause] / [resume].
     */
    private val paused = AtomicBoolean(false)

    /**
     * Timestamp (epoch ms) of the most recent FramebufferUpdate received from
     * the server, or 0 before the first update arrives.  Written only on the
     * reader thread; read from the keepalive thread — AtomicLong for visibility.
     */
    private val lastUpdateTimeMs = AtomicLong(0L)

    // Framebuffer state (mutated only on reader thread; shared to listener via callbacks).
    // The dimensions are also read from the UI thread by sendPointerEvent, the
    // width/height properties and the re-attach path, so they must be volatile
    // for those readers to see a desktop resize at all.
    @Volatile private var fbWidth = 0

    @Volatile private var fbHeight = 0
    private var framebuffer = IntArray(0)
    private var desktopName = ""

    /**
     * Current framebuffer geometry and pixels, exposed read-only so a re-attaching
     * activity can rebuild its VncView from an already-connected (paused) client
     * without waiting for a fresh [RfbListener.onConnected] — which never fires
     * again on a session that is resumed rather than reconnected. Read on the UI
     * thread during handoff; the reader thread is paused at that point.
     */
    val framebufferWidth: Int get() = fbWidth
    val framebufferHeight: Int get() = fbHeight
    val framebufferPixels: IntArray get() = framebuffer
    val serverDesktopName: String get() = desktopName
    private lateinit var decoder: RfbDecoder
    private lateinit var pixelFormat: PixelFormat

    // Software cursor (optional; composited by VncView)
    var cursorPixels: IntArray? = null
        private set
    var cursorMask: ByteArray? = null
        private set
    var cursorW = 0
        private set
    var cursorH = 0
        private set
    var cursorHotX = 0
        private set
    var cursorHotY = 0
        private set

    // ── Lifecycle ─────────────────────────────────────────────────────────

    /** Start the RFB handshake + event loop on a background thread. */
    fun start() {
        if (!running.compareAndSet(false, true)) return
        readerThread = Thread(::runProtocol, "RfbClient-reader").also {
            it.isDaemon = true
            it.start()
        }
        keepaliveThread = Thread(::keepaliveLoop, "RfbClient-keepalive").also {
            it.isDaemon = true
            it.start()
        }
    }

    /** Tear down the reader thread and close the transport streams. */
    fun stop() {
        running.set(false)
        readerThread?.interrupt()
        readerThread = null
        keepaliveThread?.interrupt()
        keepaliveThread = null
        try {
            inputStream.close()
        } catch (swallowed: Exception) {
            io.github.tabssh.utils.logging.Logger.d("RfbClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
        }
        try {
            outputStream.close()
        } catch (swallowed: Exception) {
            io.github.tabssh.utils.logging.Logger.d("RfbClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
        }
        // decoder is only initialized after serverInit() completes; guard against
        // stop() being called during or before the handshake (e.g. user backs out
        // before the connection completes) to prevent UninitializedPropertyAccessException.
        if (::decoder.isInitialized) decoder.reset()
    }

    /**
     * Suspend framebuffer streaming while keeping the TCP transport open.
     *
     * Sets [paused] so both FBUR drivers stop issuing requests; the server
     * drains any outstanding request, sends its last update, then goes quiet.
     * The reader thread blocks on the next read until [resume] is called.
     *
     * No-op if the client is not running. Note: a paused-but-open socket is
     * still subject to Android Doze — the caller must hold wake/wifi locks to
     * keep it alive in the background.
     */
    fun pause() {
        if (!running.get()) return
        if (paused.compareAndSet(false, true)) {
            Logger.d(TAG, "RFB paused — framebuffer-update requests suspended")
        }
    }

    /**
     * Resume framebuffer streaming after a [pause].
     *
     * Clears [paused] and sends one non-incremental FramebufferUpdateRequest so
     * the server repaints the full screen (repairing any pixels that changed
     * while paused); the reader thread then re-enters the normal incremental
     * loop. No-op if not running or not currently paused.
     */
    fun resume() {
        if (!running.get()) return
        if (!paused.compareAndSet(true, false)) return
        Logger.d(TAG, "RFB resumed — requesting full framebuffer refresh")
        // resume() is called on the main thread (TabManager.reclaimOne from
        // onResume). For a direct-TCP transport the synchronous socket write
        // raised NetworkOnMainThreadException before any bytes went out and the
        // catch swallowed it, so the view kept the stale parked framebuffer
        // until the server happened to push an update. Send from a worker
        // thread instead; sendUpdateRequest serializes on outLock.
        Thread {
            try {
                if (fbWidth > 0 && fbHeight > 0) {
                    sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
                    lastUpdateTimeMs.set(System.currentTimeMillis())
                }
            } catch (e: Exception) {
                if (running.get()) Logger.w(TAG, "RFB resume refresh failed: ${e.message}")
            }
        }.apply {
            name = "RfbClient-resume"
            isDaemon = true
            start()
        }
    }

    /** True while [pause] is in effect. */
    val isPaused: Boolean get() = paused.get()

    // ── Protocol state machine ────────────────────────────────────────────

    private fun runProtocol() {
        try {
            handshake()
            authenticate()
            serverInit()
            sendSetPixelFormat()
            sendSetEncodings()
            sendFullUpdateRequest()
            // RfbClient is on the app-log chatter denylist (its I-level output is
            // per-rect render detail), so the one moment a user needs in their own
            // log — the console actually came up — goes through event().
            Logger.event(TAG, "VNC console ready: ${desktopName.ifEmpty { "(unnamed)" }} $fbWidth×$fbHeight")
            eventLoop()
        } catch (e: InterruptedException) {
            Logger.d(TAG, "RFB reader interrupted")
        } catch (e: Exception) {
            if (running.get()) {
                if (pendingResizeRejection &&
                    (e is java.io.EOFException || e is java.io.IOException)
                ) {
                    // Server closed the connection immediately after rejecting our
                    // SetDesktopSize request (QEMU behaviour).  This is not a
                    // protocol error from the user's perspective — the session
                    // simply ended because the server doesn't support resize.
                    Logger.event(TAG, "VNC console ended: server rejected the resize and closed the session")
                    listener?.onDisconnected(uiText(R.string.err_vnc_closed_resize))
                    // For the tab gate this is still ERROR: the user did not ask
                    // for the session to end, so offer reconnect, never auto-close.
                    fireSessionEnded(ConsoleDisconnectReason.ERROR, uiText(R.string.err_vnc_closed_resize))
                } else {
                    val reason = ConsoleDisconnectClassifier.classifyRfb(atMessageBoundary, e)
                    if (reason == ConsoleDisconnectReason.CLEAN) {
                        Logger.event(TAG, "VNC console closed by server")
                        listener?.onDisconnected(uiText(R.string.err_vnc_closed))
                        fireSessionEnded(ConsoleDisconnectReason.CLEAN, uiText(R.string.err_vnc_closed))
                    } else {
                        // TabSSHApplication.get() is the documented last-resort
                        // Context accessor (see its companion object) — RfbClient
                        // has no Context of its own to feed ConsoleErrorClassifier,
                        // and threading one through this class's constructor purely
                        // for an error-message fallback isn't worth the churn.
                        // ConsoleErrorClassifier (not the generic ThrowableMapper)
                        // is used here so a VNC-specific timeout/refused/TLS/auth
                        // failure gets the same structured classification as the
                        // SSH connection error path (item 4), not just a mapped
                        // generic message.
                        Logger.e(TAG, "RFB protocol error", e)
                        val friendly = io.github.tabssh.hypervisor.console.ConsoleErrorClassifier.classify(
                            io.github.tabssh.TabSSHApplication.get(),
                            "VNC",
                            e
                        ).userMessage
                        listener?.onError(uiText(R.string.err_vnc_lost, friendly))
                        fireSessionEnded(ConsoleDisconnectReason.ERROR, friendly)
                    }
                }
            }
        } finally {
            running.set(false)
        }
    }

    /** Invoke [onSessionEnded] at most once per client instance. */
    private fun fireSessionEnded(reason: ConsoleDisconnectReason, detail: String) {
        if (sessionEndFired.compareAndSet(false, true)) {
            onSessionEnded?.invoke(reason, detail)
        }
    }

    // ── Handshake ────────────────────────────────────────────────────────

    private fun handshake() {
        // Server sends "RFB XXX.YYY\n"
        val serverVersion = ByteArray(12)
        din.readFully(serverVersion)
        val verStr = String(serverVersion, Charsets.US_ASCII).trim()
        Logger.i(TAG, "Server RFB version: $verStr")
        if (!verStr.startsWith("RFB ")) {
            throw java.io.IOException(
                uiText(R.string.err_vnc_not_rfb, verStr)
            )
        }

        // Parse the server's minor version to handle protocol differences:
        //   3.3 — server sends U32 security type (no client choice)
        //   3.7 — client chooses; no SecurityResult after None auth
        //   3.8 — client chooses; SecurityResult after all auth types
        // RFC 6143 §7.1.1: a client must never request a version higher than
        // the server offered, and any version other than 3.3/3.7/3.8 "should be
        // interpreted as 3.3 since they do not implement the different
        // handshake in 3.7 or 3.8".  Clamping (the old coerceIn(3,8)) mapped a
        // 3.4/3.5/3.6 server onto the 3.7+ security-type-list handshake, which
        // desyncs the stream on the very first security byte.
        val serverMinorRaw = verStr.substringAfterLast(".").trimStart('0').toIntOrNull() ?: 3
        negotiatedMinor = when {
            serverMinorRaw >= 8 -> 8
            serverMinorRaw == 7 -> 7
            else -> 3
        }

        val response = "RFB 003.%03d\n".format(negotiatedMinor)
        synchronized(outLock) {
            dout.write(response.toByteArray(Charsets.US_ASCII))
            dout.flush()
        }
        Logger.d(TAG, "Negotiated RFB 3.$negotiatedMinor")
    }

    // ── Security ─────────────────────────────────────────────────────────

    private fun authenticate() {
        // RFB 3.3: server selects the security type and sends it as a U32;
        // the client has no choice. Delegate to authenticateRfb33().
        if (negotiatedMinor <= 3) {
            authenticateRfb33()
            return
        }

        // RFB 3.7+ : server sends U8 count + list of available types.
        val numTypes = din.readUnsignedByte()
        if (numTypes == 0) {
            throw Exception(uiText(R.string.err_vnc_rejected, readReasonString()))
        }
        val types = ByteArray(numTypes)
        din.readFully(types)
        Logger.d(TAG, "Security types offered: ${types.map { it.toInt() and 0xFF }}")

        // TigerVNC's default VeNCrypt sub-type (TLSVnc/TLSNone/TLSPlain) runs TLS
        // with anonymous Diffie-Hellman — no certificate. Android's TLS provider
        // ships no anonymous cipher suites, so those sub-types can never complete
        // here; committing to security type 19 would fail the whole session with
        // "Unable to parse TLS packet header". When the platform has no anonymous
        // suite and the server also offers a non-VeNCrypt type we can satisfy,
        // take that instead of a guaranteed failure. X509 sub-types use real
        // certificates and are unaffected — servers configured for them advertise
        // VeNCrypt alone, so this branch does not downgrade them.
        val anonTlsUsable = platformSupportsAnonTls()
        val hasPlainFallback = types.contains(RfbConstants.SECURITY_NONE.toByte()) ||
            (types.contains(RfbConstants.SECURITY_VNC_AUTH.toByte()) && vncPassword != null)
        val preferVeNCrypt = rawSocket != null && (anonTlsUsable || !hasPlainFallback)
        val autoNegotiate = securityType == SECURITY_PREF_AUTO
        if (autoNegotiate && !preferVeNCrypt &&
            types.contains(RfbConstants.SECURITY_VENCRYPT.toByte()) && rawSocket != null
        ) {
            Logger.event(
                TAG,
                "VNC server offers VeNCrypt over anonymous TLS, which Android cannot negotiate — " +
                    "continuing with the server's unencrypted security type instead"
            )
        }

        // Prefer VeNCrypt (when rawSocket is available), then None, then VNC Auth.
        // VeNCrypt requires RFB 3.7+, which is already satisfied here.
        // A securityType other than "auto" pins the choice instead: the user
        // asked for one specific type, so anything else is an error rather
        // than a silent downgrade.
        val chosen = when (securityType) {
            SECURITY_PREF_NONE -> requireOffered(types, RfbConstants.SECURITY_NONE, "None")

            SECURITY_PREF_VNC_AUTH -> {
                if (vncPassword == null) {
                    throw ConsoleAuthException(uiText(R.string.err_vnc_auth_selected_no_password))
                }
                requireOffered(types, RfbConstants.SECURITY_VNC_AUTH, "VNC Auth")
            }

            SECURITY_PREF_VENCRYPT_TLS_NONE, SECURITY_PREF_VENCRYPT_X509_NONE -> {
                if (rawSocket == null) {
                    throw Exception(
                        uiText(R.string.err_vnc_vencrypt_no_tls)
                    )
                }
                requireOffered(types, RfbConstants.SECURITY_VENCRYPT, "VeNCrypt")
            }

            else -> when {
                types.contains(RfbConstants.SECURITY_VENCRYPT.toByte()) && preferVeNCrypt ->
                    RfbConstants.SECURITY_VENCRYPT

                types.contains(RfbConstants.SECURITY_NONE.toByte()) -> RfbConstants.SECURITY_NONE

                types.contains(RfbConstants.SECURITY_VNC_AUTH.toByte()) && vncPassword != null ->
                    RfbConstants.SECURITY_VNC_AUTH

                types.contains(RfbConstants.SECURITY_VNC_AUTH.toByte()) ->
                    throw ConsoleAuthException(
                        uiText(R.string.err_vnc_password_required)
                    )

                else -> throw Exception(uiText(R.string.err_vnc_no_security_type, types.map { it.toInt() and 0xFF }))
            }
        }
        Logger.d(TAG, "Chose security type: $chosen")
        synchronized(outLock) {
            dout.writeByte(chosen)
            dout.flush()
        }

        when (chosen) {
            // SecurityResult follows (see below)
            RfbConstants.SECURITY_NONE -> Unit

            RfbConstants.SECURITY_VNC_AUTH -> {
                // Read 16-byte DES challenge, encrypt with bit-reversed password key.
                val challenge = ByteArray(16)
                din.readFully(challenge)
                val password = vncPassword
                    ?: throw ConsoleAuthException(uiText(R.string.err_vnc_vncauth_no_password))
                val response = vncDesEncrypt(password, challenge)
                synchronized(outLock) {
                    dout.write(response)
                    dout.flush()
                }
            }

            // VeNCrypt owns its own version/sub-type acknowledgements, but the
            // sub-type's authentication still ends with the standard U32
            // SecurityResult (rfbproto §VeNCrypt: "both sides can continue with
            // the SecurityResult message").  Reading a single byte here left
            // three bytes of the result word in the stream, so ServerInit was
            // parsed from the wrong offset on every VeNCrypt connection.
            RfbConstants.SECURITY_VENCRYPT -> authenticateVeNCrypt()
        }

        // SecurityResult (U32): 0 = OK, anything else = failure.
        // RFB 3.8: always present (including after None auth).
        // RFB 3.7: only present for auth types other than None.
        val expectSecurityResult = negotiatedMinor >= 8 || chosen != RfbConstants.SECURITY_NONE
        if (expectSecurityResult) {
            val result = din.readInt()
            if (result != 0) {
                // RFC 6143 §7.1.3 / Appendix A: the failure reason string is a
                // 3.8-only addition.  A 3.3/3.7 server just closes the socket
                // after the failure word, so reading a reason there blocks
                // until the read times out instead of reporting the failure.
                val detail = if (negotiatedMinor >= 8) readReasonString() else "server closed connection"
                throw ConsoleAuthException(uiText(R.string.err_vnc_auth_failed, detail))
            }
            Logger.d(TAG, "Authentication OK")
        } else {
            Logger.d(TAG, "Authentication OK (RFB 3.7 None — no SecurityResult)")
        }
    }

    /**
     * Return [type] if the server offered it, otherwise fail with a message
     * naming both what the host demanded and what the server actually offers.
     *
     * Used only on the non-"auto" [securityType] paths, where falling back to
     * a different type would defeat the point of the user having picked one.
     */
    private fun requireOffered(types: ByteArray, type: Int, label: String): Int {
        if (!types.contains(type.toByte())) {
            throw Exception(
                uiText(R.string.err_vnc_security_not_offered, label, types.map { it.toInt() and 0xFF })
            )
        }
        return type
    }

    /**
     * Read a U32-length-prefixed failure reason string.
     *
     * The length is server-supplied and untrusted (IDEA.md § Trust boundaries),
     * so it is bounded before allocating — an unbounded U32 here is a trivial
     * out-of-memory vector on a connection that has not authenticated yet.
     */
    private fun readReasonString(): String {
        val len = din.readInt()
        if (len <= 0 || len > MAX_REASON_LEN) return "(no reason given)"
        val buf = ByteArray(len)
        din.readFully(buf)
        return String(buf, Charsets.UTF_8)
    }

    /**
     * Skip exactly [n] bytes, or throw.
     *
     * [DataInputStream.skipBytes] is allowed to skip fewer bytes than asked
     * (it never blocks past what is buffered), and its return value was being
     * discarded everywhere — a short skip silently desyncs the whole session.
     */
    private fun skipFully(n: Int) {
        if (n <= 0) return
        var left = n
        while (left > 0) {
            val skipped = din.skipBytes(left)
            if (skipped > 0) {
                left -= skipped
                continue
            }
            // skipBytes() returned 0: fall back to a blocking read so we make
            // progress instead of spinning, and surface a real EOF.
            if (din.read() < 0) {
                throw java.io.EOFException(
                    uiText(R.string.err_vnc_stream_ended, n, left)
                )
            }
            left--
        }
    }

    /**
     * Allocate a framebuffer for [w]×[h], rejecting server-supplied dimensions
     * that would overflow or exhaust memory.
     */
    private fun allocFramebuffer(w: Int, h: Int): IntArray {
        val px = w.toLong() * h.toLong()
        if (w <= 0 || h <= 0 || px > MAX_FB_PIXELS) {
            throw java.io.IOException(
                uiText(R.string.err_vnc_fb_too_large, w, h, px, MAX_FB_PIXELS)
            )
        }
        return IntArray(px.toInt())
    }

    /**
     * RFB 3.3 security handshake.
     *
     * In protocol version 3.3 the server (not the client) selects the security
     * type and sends it as a single U32.  The client has no choice; it simply
     * performs the indicated auth.
     *
     * Types defined in RFB 3.3:
     *   0 — Connection failed; server sends U32 reason-length + reason bytes.
     *   1 — None; no auth, no SecurityResult.
     *   2 — VncAuth; 16-byte DES challenge + SecurityResult (U32, 0=OK).
     */
    private fun authenticateRfb33() {
        val secType = din.readInt()
        Logger.d(TAG, "RFB 3.3 security type: $secType")
        // In 3.3 the server dictates the type, but the user's non-auto pin must
        // still be honoured: accepting whatever arrived let a 3.3 server (or a
        // MITM downgrading to 3.3) demand VNC Auth from a host pinned to None
        // and silently receive the password-derived response. secType 0 is the
        // server's own rejection and falls through so its reason is reported.
        if (secType != 0 && securityType != SECURITY_PREF_AUTO) {
            val pinnedType = when (securityType) {
                SECURITY_PREF_NONE -> RfbConstants.SECURITY_NONE

                SECURITY_PREF_VNC_AUTH -> RfbConstants.SECURITY_VNC_AUTH

                // VeNCrypt pins can never be satisfied by a 3.3 server.
                else -> -1
            }
            if (secType != pinnedType) {
                throw Exception(
                    uiText(R.string.err_vnc_rfb33_pinned, securityType, secType)
                )
            }
        }
        when (secType) {
            0 -> {
                // Connection failed — server reason follows
                val reasonLen = din.readInt()
                val reason = if (reasonLen > 0 && reasonLen < 65536) {
                    ByteArray(reasonLen).also { din.readFully(it) }
                } else {
                    ByteArray(0)
                }
                throw Exception(uiText(R.string.err_vnc_rejected_33, String(reason)))
            }

            RfbConstants.SECURITY_NONE -> {
                // No auth; RFB 3.3 None carries no SecurityResult.
                Logger.d(TAG, "RFB 3.3 authentication OK (None)")
            }

            RfbConstants.SECURITY_VNC_AUTH -> {
                val challenge = ByteArray(16)
                din.readFully(challenge)
                val response = vncDesEncrypt(
                    vncPassword ?: throw ConsoleAuthException(
                        uiText(R.string.err_vnc_rfb33_no_password)
                    ),
                    challenge
                )
                synchronized(outLock) {
                    dout.write(response)
                    dout.flush()
                }
                // RFB 3.3 VncAuth does send a U32 SecurityResult.
                val result = din.readInt()
                if (result != 0) throw ConsoleAuthException(uiText(R.string.err_vnc_rfb33_auth_failed))
                Logger.d(TAG, "RFB 3.3 VncAuth OK")
            }

            else -> throw ConsoleAuthException(
                uiText(R.string.err_vnc_rfb33_type, secType)
            )
        }
    }

    /**
     * VeNCrypt handshake (security type 19, RFB 3.8 extension).
     * Negotiates a TLS-based sub-type, upgrades the stream, then performs
     * secondary auth (None / VNC DES challenge / Plain credentials).
     * On return, [din] and [dout] are already rewrapped around the TLS socket.
     */
    private fun authenticateVeNCrypt() {
        // Version exchange: server sends major (u8) + minor (u8)
        val major = din.readUnsignedByte()
        val minor = din.readUnsignedByte()
        Logger.d(TAG, "VeNCrypt version offered: $major.$minor")
        if (major != 0 || minor != 2) {
            throw Exception(uiText(R.string.err_vnc_vencrypt_version, major, minor))
        }
        // Client sends back 0x00 0x02 (the only version we support)
        synchronized(outLock) {
            dout.writeByte(0)
            dout.writeByte(2)
            dout.flush()
        }

        // Post-version acknowledgement. rfbproto: "server sends one byte
        // response which indicates if everything is OK. Non-zero value means
        // failure ... Zero value means success" — the inverse of the
        // post-sub-type byte below, and the inverse of what this used to test,
        // which rejected every conforming VeNCrypt server.
        val versionOk = din.readUnsignedByte()
        if (versionOk != 0) throw Exception(uiText(R.string.err_vnc_vencrypt_rejected, versionOk))

        // Server sends sub-type count (u8) then list of u32 sub-types
        val subTypeCount = din.readUnsignedByte()
        val subTypes = IntArray(subTypeCount) { din.readInt() }
        Logger.d(TAG, "VeNCrypt sub-types offered: ${subTypes.toList()}")

        // Preference order: X509None > TLSNone > X509Vnc > TLSVnc > X509Plain > TLSPlain,
        // unless the host pinned one specific sub-type, in which case only that one
        // is acceptable.
        val preferenceOrder = when (securityType) {
            SECURITY_PREF_VENCRYPT_TLS_NONE -> listOf(RfbConstants.VENCRYPT_TLS_NONE)

            SECURITY_PREF_VENCRYPT_X509_NONE -> listOf(RfbConstants.VENCRYPT_X509_NONE)

            else -> listOf(
                RfbConstants.VENCRYPT_X509_NONE,
                RfbConstants.VENCRYPT_TLS_NONE,
                RfbConstants.VENCRYPT_X509_VNC,
                RfbConstants.VENCRYPT_TLS_VNC,
                RfbConstants.VENCRYPT_X509_PLAIN,
                RfbConstants.VENCRYPT_TLS_PLAIN
            )
        }
        val chosen = preferenceOrder.firstOrNull { subTypes.contains(it) }
            ?: throw Exception(uiText(R.string.err_vnc_vencrypt_no_subtype, subTypes.toList()))
        Logger.d(TAG, "Chose VeNCrypt sub-type: $chosen")

        // Send chosen sub-type as u32
        synchronized(outLock) {
            dout.writeInt(chosen)
            dout.flush()
        }

        // Post-sub-type acknowledgement, sent only for the TLS and X509
        // sub-types — which is every sub-type in preferenceOrder above.
        // rfbproto reads "non-one value means failure", but TigerVNC's
        // CSecurityTLS::processMsg treats only 0 as failure; follow TigerVNC,
        // the reference VeNCrypt implementation, so a server that answers with
        // some other non-zero value still connects.
        val accepted = din.readUnsignedByte()
        if (accepted == 0) throw Exception(uiText(R.string.err_vnc_vencrypt_subtype_rejected, chosen))

        // TLS* sub-types (as opposed to X509*) carry no certificate: the session
        // key comes from anonymous Diffie-Hellman, so the handshake needs an
        // anon suite explicitly enabled.
        val anonymous = chosen == RfbConstants.VENCRYPT_TLS_NONE ||
            chosen == RfbConstants.VENCRYPT_TLS_VNC ||
            chosen == RfbConstants.VENCRYPT_TLS_PLAIN

        // Upgrade to TLS
        val sslSocket = upgradeTls(anonymous)

        // Replace streams — all subsequent RFB traffic goes over TLS
        synchronized(outLock) {
            din = DataInputStream(sslSocket.inputStream.buffered(65536))
            dout = DataOutputStream(sslSocket.outputStream)
        }

        // Secondary authentication
        when (chosen) {
            RfbConstants.VENCRYPT_TLS_NONE,
            RfbConstants.VENCRYPT_X509_NONE -> {
                // No secondary auth; SecurityResult follows
            }

            RfbConstants.VENCRYPT_TLS_VNC,
            RfbConstants.VENCRYPT_X509_VNC -> {
                // VNC DES challenge auth
                val challenge = ByteArray(16)
                din.readFully(challenge)
                val response = vncDesEncrypt(
                    vncPassword ?: throw ConsoleAuthException(uiText(R.string.err_vnc_vencrypt_no_password)),
                    challenge
                )
                synchronized(outLock) {
                    dout.write(response)
                    dout.flush()
                }
            }

            RfbConstants.VENCRYPT_TLS_PLAIN,
            RfbConstants.VENCRYPT_X509_PLAIN -> {
                // Plain credentials: 4-byte username length + bytes, 4-byte password length + bytes
                val user = (vncUsername ?: "").toByteArray(Charsets.UTF_8)
                val pass = (vncPassword ?: "").toByteArray(Charsets.UTF_8)
                synchronized(outLock) {
                    dout.writeInt(user.size)
                    dout.write(user)
                    dout.writeInt(pass.size)
                    dout.write(pass)
                    dout.flush()
                }
            }
        }
    }

    /**
     * Cipher suites this platform can offer for a certificate-less (anonymous
     * Diffie-Hellman) TLS handshake — what VeNCrypt's TLSNone/TLSVnc/TLSPlain
     * sub-types require. Empty on every current Android release; queried rather
     * than assumed so a provider that does ship them is used automatically.
     */
    private fun anonTlsCipherSuites(): List<String> = try {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, null, null)
        ctx.socketFactory.supportedCipherSuites.filter { it.contains("_anon_") }
    } catch (e: Exception) {
        Logger.d(TAG, "Anonymous TLS suite probe failed: ${e.message}")
        emptyList()
    }

    /** True when at least one anonymous-DH suite is available for VeNCrypt TLS sub-types. */
    private fun platformSupportsAnonTls(): Boolean = anonTlsCipherSuites().isNotEmpty()

    /**
     * Wrap [rawSocket] with TLS. Uses a permissive trust manager when [tlsVerify]
     * is false. [anonymous] selects the certificate-less VeNCrypt TLS* mode, which
     * needs an anonymous-DH suite enabled on the socket.
     */
    private fun upgradeTls(anonymous: Boolean): SSLSocket {
        val socket = rawSocket ?: throw Exception(uiText(R.string.err_vnc_no_raw_socket))
        val anonSuites = if (anonymous) anonTlsCipherSuites() else emptyList()
        if (anonymous && anonSuites.isEmpty()) {
            throw ConsoleTlsException(
                uiText(R.string.err_vnc_anon_tls_only)
            )
        }
        val trustManagers: Array<TrustManager> = if (tlsVerify) {
            // Use the platform default trust store
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
            )
            tmf.init(null as java.security.KeyStore?)
            tmf.trustManagers
        } else {
            // Accept all certificates (caller opted out of verification)
            arrayOf(object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            })
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustManagers, null)
        val sf = ctx.socketFactory
        val sslSocket = sf.createSocket(socket, tlsHost ?: socket.inetAddress.hostAddress, tlsPort, true) as SSLSocket
        sslSocket.useClientMode = true
        // Same rationale as the plaintext RFB socket in VncDirectConnector —
        // key/pointer events are small and latency-sensitive, so Nagle's
        // algorithm on the TLS-wrapped socket would reintroduce the same
        // stutter/dropped-keystroke behavior the plaintext fix addresses.
        sslSocket.tcpNoDelay = true
        if (tlsHost != null) {
            val params = sslSocket.sslParameters
            if (!isIpAddressLiteral(tlsHost)) {
                params.serverNames = listOf(javax.net.ssl.SNIHostName(tlsHost))
            }
            // RFC 6125 / endpoint identification. Without this, the JSSE
            // SSLSocket only verifies the cert chain — the hostname in the
            // certificate's subjectAltName is NOT checked, leaving a MITM
            // hole when tlsVerify is on. Only enable when the caller
            // opted into verification (when tlsVerify is false the trust
            // manager already accepts everything anyway).
            if (tlsVerify) {
                params.endpointIdentificationAlgorithm = "HTTPS"
            }
            sslSocket.sslParameters = params
        } else if (tlsVerify) {
            val params = sslSocket.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            sslSocket.sslParameters = params
        }
        if (anonSuites.isNotEmpty()) {
            // Anon suites are supported-but-disabled by default; add them to
            // whatever the platform already enables rather than replacing the list.
            sslSocket.enabledCipherSuites = (sslSocket.enabledCipherSuites.toList() + anonSuites)
                .distinct()
                .toTypedArray()
        }
        sslSocket.startHandshake()
        Logger.d(TAG, "VeNCrypt TLS handshake complete; cipher=${sslSocket.session.cipherSuite}")
        return sslSocket
    }

    /**
     * Encrypt a 16-byte VNC DES challenge.
     *
     * VNC DES uses a non-standard key schedule where the bits within each byte
     * of the password are reversed before passing to DES. The password is
     * zero-padded or truncated to 8 bytes. The challenge is split into two
     * 8-byte blocks each encrypted independently (ECB mode, no padding).
     */
    private fun vncDesEncrypt(password: String, challenge: ByteArray): ByteArray {
        // Build 8-byte key: take up to 8 chars, zero-pad, reverse bits in each byte
        val raw = password.toByteArray(Charsets.ISO_8859_1)
        val key = ByteArray(8) { i -> if (i < raw.size) reverseBits(raw[i]) else 0 }

        val keySpec = javax.crypto.spec.DESKeySpec(key)
        val keyFactory = javax.crypto.SecretKeyFactory.getInstance("DES")
        val secretKey = keyFactory.generateSecret(keySpec)
        val cipher = javax.crypto.Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey)
        return cipher.doFinal(challenge)
    }

    /** Reverse the bit order within a single byte (VNC DES key requirement). */
    private fun reverseBits(b: Byte): Byte {
        var x = b.toInt() and 0xFF
        var r = 0
        repeat(8) {
            r = (r shl 1) or (x and 1)
            x = x ushr 1
        }
        return r.toByte()
    }

    // ── Server init ──────────────────────────────────────────────────────

    private fun serverInit() {
        // ClientInit: shared flag.  Console mode requests exclusive access (0)
        // so the text session is not corrupted by another viewer's pointer events.
        synchronized(outLock) {
            dout.writeByte(if (consoleMode) 0 else 1)
            dout.flush()
        }

        // ServerInit: width, height, pixel-format (16 bytes), name-length, name
        fbWidth = din.readUnsignedShort()
        fbHeight = din.readUnsignedShort()
        val serverFmt = PixelFormat.readFrom(din)
        Logger.i(TAG, "Server framebuffer: $fbWidth×$fbHeight bpp=${serverFmt.bitsPerPixel}/depth=${serverFmt.depth}")

        // ServerInit's name-length is a U32 straight off the wire; without a cap
        // a hostile server allocates up to 2 GB before we have decoded a pixel.
        val nameLen = din.readInt()
        if (nameLen < 0 || nameLen > MAX_BLOB_BYTES) {
            throw java.io.IOException(
                uiText(R.string.err_vnc_name_length_init, nameLen)
            )
        }
        val nameBytes = ByteArray(nameLen)
        din.readFully(nameBytes)
        val name = String(nameBytes, Charsets.UTF_8)
        desktopName = name
        Logger.i(TAG, "Desktop name: $name")

        // Build the server-class profile from the desktop name.  The profile
        // is the single source of truth for vendor-specific protocol quirks
        // (resize suppression, FBUR keepalive, TightPng support).  See
        // [VncServerProfile] for the detection table and rationale.
        serverProfile = VncServerProfile.detect(name)
        Logger.i(
            TAG,
            "Server profile: vendor=${serverProfile.vendor}, " +
                "suppressResize=${serverProfile.suppressClientResize}"
        )

        if (serverProfile.suppressClientResize) {
            // Vendor known to reject SetDesktopSize (QEMU std-vga, Proxmox
            // vncproxy, etc.) — pre-emptively disable client-initiated resize
            // so the viewport-autodetect path becomes a clean no-op and we
            // render at the server's native resolution from the first frame.
            canRequestResize = false
        }

        framebuffer = allocFramebuffer(fbWidth, fbHeight)
        pixelFormat = PixelFormat.PREFERRED
        decoder = RfbDecoder(pixelFormat)

        listener?.onConnected(fbWidth, fbHeight, name, framebuffer)
    }

    // ── Client messages ───────────────────────────────────────────────────

    private fun sendSetPixelFormat() {
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_SET_PIXEL_FORMAT)
            // 3 bytes padding
            dout.write(ByteArray(3))
            dout.write(PixelFormat.PREFERRED.toBytes())
            dout.flush()
        }
    }

    private fun sendSetEncodings() {
        val encodings = PREFERRED_ENCODINGS
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_SET_ENCODINGS)
            // padding
            dout.writeByte(0)
            dout.writeShort(encodings.size)
            for (enc in encodings) dout.writeInt(enc)
            dout.flush()
        }
    }

    /**
     * Request the server to resize its framebuffer (RFB extension, message
     * type 251 / [RfbConstants.C2S_SET_DESKTOP_SIZE]).
     *
     * Only sent after the server has confirmed support by sending an
     * unsolicited ExtendedDesktopSize rectangle (reason=0) — i.e. after
     * [serverSupportsExtendedDesktopSize] is true.  Sending unconditionally
     * causes servers that do not support it (or QEMU before it emits the
     * initial rect) to reject the request and close the connection.
     *
     * The server acknowledges via an ENC_EXTENDED_DESKTOP_SIZE pseudo-rect.
     */
    fun sendSetDesktopSize(width: Int, height: Int) {
        if (!serverSupportsExtendedDesktopSize) {
            Logger.d(TAG, "SetDesktopSize deferred — waiting for server capability signal")
            return
        }
        if (!canRequestResize) {
            Logger.d(TAG, "SetDesktopSize suppressed — canRequestResize=false")
            return
        }
        resizeAwaitingReply = true
        synchronized(outLock) {
            // SetDesktopSize message type
            dout.writeByte(RfbConstants.C2S_SET_DESKTOP_SIZE)
            // padding
            dout.writeByte(0)
            dout.writeShort(width)
            dout.writeShort(height)
            // number-of-screens and its padding are ONE byte each, not two.
            // Writing shorts here put two extra bytes on the wire, so the
            // server resumed parsing inside our screen descriptor and closed
            // the session ("invalid pixel format" in the TigerVNC log).
            dout.writeByte(1)
            dout.writeByte(0)
            // Screen descriptor: id, x, y, width, height, flags
            dout.writeInt(0)
            dout.writeShort(0)
            dout.writeShort(0)
            dout.writeShort(width)
            dout.writeShort(height)
            dout.writeInt(0)
            dout.flush()
        }
        Logger.d(TAG, "SetDesktopSize sent: $width×$height")
    }

    /**
     * Send EnableContinuousUpdates (RFB extension, message type 150) for the
     * given region.  Sent automatically once after the server advertises
     * [RfbConstants.ENC_CONTINUOUS_UPDATES]; safe to call again to disable
     * (enable=false) before requesting a different region.
     */
    fun sendEnableContinuousUpdates(enable: Boolean, x: Int, y: Int, w: Int, h: Int) {
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_ENABLE_CONTINUOUS_UPDATES)
            dout.writeByte(if (enable) 1 else 0)
            dout.writeShort(x)
            dout.writeShort(y)
            dout.writeShort(w)
            dout.writeShort(h)
            dout.flush()
        }
        Logger.d(TAG, "EnableContinuousUpdates enable=$enable region=$w×$h@($x,$y)")
    }

    /**
     * Re-register the continuous-updates region after a desktop resize.
     *
     * The region is in framebuffer coordinates and the server keeps whatever
     * was registered before the resize.  Left stale, a shrink makes the server
     * encode rects outside its own framebuffer and drop the connection
     * ("Pixel buffer request … exceeds framebuffer" in TigerVNC).  No-op when
     * continuous updates were never enabled.
     */
    private fun rearmContinuousUpdates() {
        if (!continuousUpdatesEnabled || fbWidth <= 0 || fbHeight <= 0) return
        try {
            sendEnableContinuousUpdates(true, 0, 0, fbWidth, fbHeight)
        } catch (e: Exception) {
            Logger.w(TAG, "EnableContinuousUpdates re-arm after resize failed: ${e.message}")
        }
    }

    private fun sendFullUpdateRequest() {
        // Seed the keepalive timer so the 2-second window starts from first
        // request, not from object construction.
        lastUpdateTimeMs.set(System.currentTimeMillis())
        sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
    }

    private fun sendUpdateRequest(x: Int, y: Int, w: Int, h: Int, incremental: Boolean) {
        Logger.d(TAG, "FBUR: ${if (incremental) "incr" else "full"} $w×$h@($x,$y)")
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_FRAMEBUFFER_UPDATE_REQUEST)
            dout.writeByte(if (incremental) 1 else 0)
            dout.writeShort(x)
            dout.writeShort(y)
            dout.writeShort(w)
            dout.writeShort(h)
            dout.flush()
        }
    }

    /**
     * Runs on [keepaliveThread] alongside the reader thread.
     *
     * Every [KEEPALIVE_MS] / 2 milliseconds, checks whether the server has
     * been quiet for [KEEPALIVE_MS].  If so, sends a non-incremental
     * FramebufferUpdateRequest so the server always has an outstanding FBUR.
     *
     * This is necessary for QEMU-based servers that discard (rather than
     * queue) FBURs: after answering the initial FBUR with the first screen
     * dump, QEMU waits for the next FBUR before delivering dirty-region
     * updates triggered by keyboard input.  Without a keepalive, a static
     * screen means no FBUR is ever re-sent — keyboard input changes the
     * framebuffer but QEMU has no pending request and silently drops the
     * update.
     *
     * The keepalive sends a full (non-incremental) request rather than an
     * incremental one so any missed pixels are also repaired.
     */
    private fun keepaliveLoop() {
        val halfInterval = KEEPALIVE_MS / 2
        try {
            // Give the handshake + first update time to arrive before we
            // start monitoring.  This avoids a spurious keepalive during the
            // initial connection setup where lastUpdateTimeMs = 0.
            Thread.sleep(KEEPALIVE_MS)
        } catch (_: InterruptedException) {
            return
        }

        while (running.get()) {
            // Suspend keepalive FBURs while paused so the server stays quiet.
            if (paused.get()) {
                try {
                    Thread.sleep(halfInterval)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }
            val last = lastUpdateTimeMs.get()
            val now = System.currentTimeMillis()
            if (last > 0 && now - last >= KEEPALIVE_MS && fbWidth > 0 && fbHeight > 0) {
                try {
                    sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
                    // Advance the timer so we don't spam if the server is genuinely
                    // silent (e.g. static console with no input).
                    lastUpdateTimeMs.compareAndSet(last, System.currentTimeMillis())
                } catch (e: Exception) {
                    if (running.get()) Logger.w(TAG, "FBUR keepalive send failed: ${e.message}")
                    break
                }
            }
            try {
                Thread.sleep(halfInterval)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    // ── Event loop ────────────────────────────────────────────────────────

    private fun eventLoop() {
        while (running.get()) {
            // A clean server shutdown can only surface as EOF on this read —
            // the gap between messages. Mark the boundary so runProtocol()'s
            // catch can tell orderly EOF apart from a mid-message drop.
            atMessageBoundary = true
            val msgType = din.readUnsignedByte()
            atMessageBoundary = false
            when (msgType) {
                // ── RFC 6143 core messages ──────────────────────────────────
                RfbConstants.S2C_FRAMEBUFFER_UPDATE -> handleFramebufferUpdate()

                RfbConstants.S2C_SET_COLOUR_MAP_ENTRIES -> skipColourMap()

                RfbConstants.S2C_BELL -> listener?.onBell()

                RfbConstants.S2C_SERVER_CUT_TEXT -> handleServerCutText()

                // ── UltraVNC / PalmVNC resize (type 4 / 15) ────────────────
                RfbConstants.S2C_ULTRAVNC_RESIZE -> handleUltraVncResize()

                15 -> skipPalmVncResize()

                // ── TigerVNC extensions ─────────────────────────────────────
                RfbConstants.S2C_END_OF_CONTINUOUS_UPDATES -> {
                    // Zero payload; just acknowledges end of continuous-update stream.
                    Logger.d(TAG, "EndOfContinuousUpdates")
                }

                RfbConstants.S2C_FENCE -> handleServerFence()

                // ── xvp power-control extension (type 250) ──────────────────
                RfbConstants.S2C_XVP -> handleXvp()

                // ── gii General Input Interface (type 253) ──────────────────
                RfbConstants.S2C_GII -> handleGii()

                // ── QEMU extended messages (type 255) ───────────────────────
                RfbConstants.S2C_QEMU_EXT -> handleQemuExt()

                // ── QEMU/vendor notification (type 0xE0 = 224) ──────────────
                // Observed on QEMU-based VPS hosts (e.g. SSDnodes).  Appears
                // once per session immediately after the first FramebufferUpdate
                // that contains the EDS rejection + vendor pseudo-encoding flood.
                // The exact QEMU sub-system that generates this type is
                // unidentified; empirically it carries zero payload — treating it
                // as such keeps the stream in sync and allows the session to live.
                // If this assumption is wrong, the next read will desync and log
                // a different unknown-type error, at which point the payload
                // structure can be determined from that log.
                0xE0 -> Logger.d(TAG, "Vendor msg 0xE0 (224) — zero payload, continuing")

                // ── Unknown ─────────────────────────────────────────────────
                else -> handleUnknownServerMessage(msgType)
            }
        }
    }

    /**
     * RFB server messages carry no length prefix — there is no safe way to skip
     * an unknown message's payload without knowing its exact size.  Any message
     * type that reaches this handler is one we have no formula for; proceeding
     * would read from an unknown stream position, producing garbage or hanging.
     *
     * If this fires on a real session, the message type should be looked up in
     * the IANA RFB registry and a proper handler added to [eventLoop].
     *
     * Note: 0xB9 (185) and 0xCC (204) observed on QEMU/Proxmox are NOT genuine
     * top-level messages — they are bytes from unread FramebufferUpdate payloads
     * caused by stream desync.  The root cause was QEMU sending ExtendedDesktopSize
     * with encoding 0xFFFFFFCC (-52) instead of the standard -308; that is now
     * handled explicitly in [handleFramebufferUpdate].
     *
     * 0x80 (128) seen from libvirt QEMU sessions is likewise NOT genuine — it is
     * a stray byte from a Tight rectangle whose payload was not consumed because
     * the old-style palette filterId (≥ 0x80) was unrecognised.  That is now
     * handled in [RfbDecoder.decodeTight]; fixing the Tight decoder prevents 0x80
     * from ever reaching this handler.
     *
     * 0xE0 (224) IS a genuine top-level message from some QEMU-based VPS hosts
     * (observed on SSDnodes).  It is handled as zero-payload in [eventLoop] to
     * keep the session alive rather than closing it here.
     */
    private fun handleUnknownServerMessage(msgType: Int) {
        val hex = msgType.toString(16).uppercase().padStart(2, '0')
        Logger.e(TAG, "Unrecognised server message type $msgType (0x$hex) — closing session to avoid stream desync")
        running.set(false)
        throw java.io.IOException(uiText(R.string.err_vnc_unknown_message, hex))
    }

    private fun handleFramebufferUpdate() {
        // Reset the keepalive timer: the server is alive and responding.
        lastUpdateTimeMs.set(System.currentTimeMillis())
        // padding
        skipFully(1)
        val numRects = din.readUnsignedShort()
        Logger.d(TAG, "FBU: numRects=${if (numRects == 0xFFFF) "unlimited(0xFFFF)" else "$numRects"}")

        // numRects == 0xFFFF means "unlimited"; stop on ENC_LAST_RECT instead
        var i = 0
        while (i < numRects || numRects == 0xFFFF) {
            val rx = din.readUnsignedShort()
            val ry = din.readUnsignedShort()
            val rw = din.readUnsignedShort()
            val rh = din.readUnsignedShort()
            val encoding = din.readInt()

            when (encoding) {
                // no data; update is complete
                RfbConstants.ENC_LAST_RECT -> break

                RfbConstants.ENC_DESKTOP_SIZE -> {
                    // Server-side resize. rfbproto: the new framebuffer size is
                    // carried in the pseudo-rectangle's WIDTH and HEIGHT fields;
                    // x/y are unused. Reading rx/ry instead resized the
                    // framebuffer to the rect origin — normally 0×0, which then
                    // failed every later rect bounds check.
                    Logger.i(TAG, "DesktopSize pseudo-rect: $rw×$rh (was $fbWidth×$fbHeight)")
                    fbWidth = rw
                    fbHeight = rh
                    framebuffer = allocFramebuffer(fbWidth, fbHeight)
                    listener?.onDesktopResize(fbWidth, fbHeight, framebuffer)
                    rearmContinuousUpdates()
                    sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
                }

                RfbConstants.ENC_EXTENDED_DESKTOP_SIZE,
                RfbConstants.ENC_QEMU_EXTENDED_DESKTOP_SIZE -> {
                    // Both -308 (standard IANA) and -52 (QEMU internal alias 0xFFFFFFCC) use
                    // identical wire format.  QEMU sends -52 regardless of which value the
                    // client advertised; both must be handled to prevent stream desync.
                    //
                    // Payload: U8 numScreens + 3 bytes padding + 16 bytes per screen.
                    //   Screen: U32 id + U16 x + U16 y + U16 w + U16 h + U32 flags = 16 bytes
                    // rx = reason: 0=server-initiated, 1=this client, 2=other client
                    // ry = status: 0=OK, 1=prohibited, 2=out of resources, 3=invalid layout
                    // rw/rh = new framebuffer dimensions (only valid when ry==0)
                    // numScreens is U8 (1 byte) per rfbproto spec, NOT U16.
                    // The old U16 read accidentally consumed 2 bytes (num+1 padding byte),
                    // misreading the screen count and leaving the stream mis-aligned.
                    val numScreens = din.readUnsignedByte()
                    // 3 bytes padding (total 4 incl. numScreens)
                    skipFully(3)
                    // screen descriptors: U32 id + U16 x + U16 y + U16 w + U16 h + U32 flags
                    skipFully(numScreens * 16)
                    // Reason 1 answers this client's request
                    if (rx == 1) resizeAwaitingReply = false
                    if (ry == 0) {
                        pendingResizeRejection = false
                        if (rw > 0 && rh > 0) {
                            Logger.i(TAG, "ExtendedDesktopSize: $rw×$rh (reason=$rx status=OK)")
                            val sizeChanged = rw != fbWidth || rh != fbHeight
                            fbWidth = rw
                            fbHeight = rh
                            if (sizeChanged) {
                                // Dimensions changed: allocate a fresh framebuffer, notify the
                                // view, and request a full (non-incremental) repaint.
                                // When the size is unchanged (QEMU/Proxmox sends EDS as a
                                // capability signal in every FramebufferUpdate response), we
                                // skip the non-incremental FBUR — the incremental request at
                                // the bottom of handleFramebufferUpdate() drives the next frame,
                                // avoiding the feedback loop that produced ~50 EDS per second.
                                framebuffer = allocFramebuffer(fbWidth, fbHeight)
                                listener?.onDesktopResize(fbWidth, fbHeight, framebuffer)
                                rearmContinuousUpdates()
                                sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
                            }
                        }
                        if (rx == 0 && !serverSupportsExtendedDesktopSize) {
                            // Server-initiated first announcement → server supports EDS.
                            // Fire the callback so VncConsoleChannel can send the desired size.
                            serverSupportsExtendedDesktopSize = true
                            Logger.i(TAG, "Server confirmed ExtendedDesktopSize support")
                            listener?.onExtendedDesktopSizeReady()
                        } else if (rx == 0) {
                            serverSupportsExtendedDesktopSize = true
                        }
                    } else {
                        Logger.w(TAG, "ExtendedDesktopSize rejected: reason=$rx status=$ry — disabling resize")
                        canRequestResize = false
                        pendingResizeRejection = true
                        // Some servers (QEMU ≤ 9.x) close the connection after sending the
                        // rejection.  pendingResizeRejection lets runProtocol() treat the
                        // resulting EOF as a clean disconnect rather than a protocol error.
                    }
                }

                RfbConstants.ENC_CURSOR -> {
                    // Software cursor (RichCursor): rw×rh pixels + 1-bit mask
                    handleCursor(rx, ry, rw, rh)
                }

                RfbConstants.ENC_CURSOR_WITH_ALPHA -> {
                    // RGBA cursor with pre-multiplied alpha (4 bytes per pixel).
                    handleCursorWithAlpha(rx, ry, rw, rh)
                }

                RfbConstants.ENC_XCURSOR -> {
                    // Legacy X11 XCursor: 6-byte color header + two 1-bit masks.
                    // Obsolete format; consume the data but do not render.
                    if (rw > 0 && rh > 0) {
                        // primary + secondary colors (2×RGB)
                        skipFully(6)
                        val maskBytes = ((rw + 7) / 8) * rh
                        // AND mask
                        skipFully(maskBytes)
                        // XOR mask
                        skipFully(maskBytes)
                    }
                    Logger.d(TAG, "XCursor $rw×$rh (not rendered)")
                }

                RfbConstants.ENC_POINTER_POS -> {
                    // Pointer position update: no payload, rx/ry = pointer coords.
                    Logger.d(TAG, "PointerPos: ($rx,$ry)")
                }

                RfbConstants.ENC_FENCE -> {
                    // Inline fence inside FramebufferUpdate: U32 flags + U8 length + data.
                    // Echo back so the server unblocks its update queue.
                    handleInlineFence()
                }

                RfbConstants.ENC_DESKTOP_NAME -> {
                    // DesktopName: U32 name-length + UTF-8 name bytes.
                    val nameLen = din.readInt()
                    if (nameLen < 0 || nameLen > 1_048_576) {
                        throw java.io.IOException(
                            uiText(R.string.err_vnc_name_length, nameLen)
                        )
                    }
                    if (nameLen > 0) {
                        val nameBytes = ByteArray(nameLen)
                        din.readFully(nameBytes)
                        val newName = String(nameBytes, Charsets.UTF_8)
                        Logger.d(TAG, "DesktopName: $newName")
                        // Notify the UI so it can refresh title bars / tabs /
                        // notification text without requiring a reconnect.
                        try {
                            listener?.onDesktopNameChanged(newName)
                        } catch (e: Exception) {
                            Logger.w(TAG, "listener.onDesktopNameChanged threw: ${e.message}")
                        }
                    }
                }

                RfbConstants.ENC_LED_STATE -> {
                    // QEMU LED state: 1 byte bitmask (bit2=Caps, bit1=Num, bit0=Scroll).
                    // Delivered as a 1×1 pseudo-rect in FramebufferUpdate.
                    val ledState = din.readUnsignedByte()
                    Logger.d(TAG, "LedState: 0x${ledState.toString(16).uppercase().padStart(2, '0')}")
                }

                in RfbConstants.ENC_COMPRESS_LEVEL_0..RfbConstants.ENC_COMPRESS_LEVEL_9 -> {
                    // Compression level hint (-256 to -247): zero payload.
                    Logger.d(TAG, "CompressionLevel hint: $encoding")
                }

                in RfbConstants.ENC_QUALITY_LEVEL_0..RfbConstants.ENC_QUALITY_LEVEL_9 -> {
                    // JPEG quality level hint (-32 to -23): zero payload.
                    Logger.d(TAG, "QualityLevel hint: $encoding")
                }

                RfbConstants.ENC_CONTINUOUS_UPDATES -> {
                    // ContinuousUpdates capability advertisement: zero payload.
                    // The server is telling us it understands EnableContinuousUpdates;
                    // opt in for the full framebuffer so subsequent updates stream
                    // without per-frame FBUR round-trips.  Only send once — re-sending
                    // on every advertisement would flood the back-channel for no gain.
                    Logger.d(TAG, "ContinuousUpdates capability signal")
                    if (!continuousUpdatesEnabled && fbWidth > 0 && fbHeight > 0) {
                        try {
                            sendEnableContinuousUpdates(true, 0, 0, fbWidth, fbHeight)
                            continuousUpdatesEnabled = true
                        } catch (e: Exception) {
                            Logger.w(TAG, "EnableContinuousUpdates send failed: ${e.message}")
                        }
                    }
                }

                else -> {
                    val hexEnc = (encoding.toLong() and 0xFFFFFFFFL).toString(16).uppercase()
                    // Only the encodings that RfbDecoder.decodeRect() explicitly
                    // handles carry real pixel data. Everything else — negative
                    // pseudo-encodings, QEMU vendor encodings such as 0x6000
                    // (24576), or any other unrecognised value — is treated as a
                    // capability-signal advertisement with zero payload.
                    // Calling the decoder on an unrecognised encoding with fake
                    // dimensions (e.g. 16384×8192) would compute a 512 MB skip
                    // that blocks the reader thread forever.
                    if (encoding in RfbDecoder.PIXEL_ENCODINGS) {
                        // Zero-area rectangles are legal and are NOT special-cased:
                        // every reference client (TigerVNC TightDecoder, noVNC
                        // tight.js) parses the encoding's payload in full
                        // regardless of the rect area — Tight's control byte and
                        // Fill's TPIXEL, ZRLE/ZLIB's U32 length and its
                        // compressed bytes — so hand the rect to the decoder
                        // unconditionally. Hand-rolling a partial drain here
                        // (control byte only, no Fill pixel) desynced the stream
                        // on any server that sent a zero-area Fill rect.
                        Logger.d(TAG, "Decoding rect enc=0x$hexEnc at ($rx,$ry) $rw×$rh")
                        decoder.decodeRect(din, framebuffer, fbWidth, fbHeight, rx, ry, rw, rh, encoding)
                        if (rw > 0 && rh > 0) {
                            listener?.onFramebufferUpdate(rx, ry, rw, rh, framebuffer)
                        }
                    } else {
                        // Unknown vendor / pseudo-encoding — assume zero payload.
                        Logger.d(TAG, "Unknown/vendor encoding 0x$hexEnc at ($rx,$ry) $rw×$rh — zero payload, skipping")
                    }
                }
            }
            i++
        }

        // Throttle the next incremental update request to ~60 FPS max.
        // Without this the loop spins as fast as the network allows: each
        // FramebufferUpdate triggers an immediate request, which triggers
        // another update, etc. The resulting pipe writes (to feed the
        // terminal bridge) outpace the consumer when the activity is in the
        // background, filling the pipe buffer and blocking the I/O thread.
        // While paused (app backgrounded) skip driving the next request so the
        // server goes quiet and the reader thread blocks harmlessly on read;
        // resume() re-primes the loop with a full request.
        if (running.get() && !paused.get()) {
            // ~60 FPS ceiling
            Thread.sleep(16)
            sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = true)
        }
    }

    private fun handleCursor(hotX: Int, hotY: Int, w: Int, h: Int) {
        // Cursor dimensions are U16s off the wire: 65535×65535×4 overflows Int
        // and produces a negative (or absurd) allocation size.
        checkCursorSize(w, h, "Cursor")
        val pixBytes = w * h * pixelFormat.bytesPerPixel
        val maskBytes = ((w + 7) / 8) * h
        val pixBuf = ByteArray(pixBytes)
        val maskBuf = ByteArray(maskBytes)
        if (pixBytes > 0) din.readFully(pixBuf)
        if (maskBytes > 0) din.readFully(maskBuf)

        val pixels = IntArray(w * h)
        for (i in 0 until w * h) {
            pixels[i] = pixelFormat.toArgb(pixBuf, i * pixelFormat.bytesPerPixel)
        }
        cursorW = w
        cursorH = h
        cursorHotX = hotX
        cursorHotY = hotY
        cursorPixels = pixels
        cursorMask = maskBuf
        listener?.onCursorUpdate(hotX, hotY, w, h, pixels, maskBuf)
    }

    /**
     * Reject a cursor whose dimensions would overflow or exhaust memory.
     * A real cursor is at most a few hundred pixels on a side.
     */
    private fun checkCursorSize(w: Int, h: Int, what: String) {
        val bytes = w.toLong() * h.toLong() * 4L
        if (w < 0 || h < 0 || bytes > MAX_BLOB_BYTES) {
            throw java.io.IOException(
                uiText(R.string.err_vnc_rect_range, what, w, h)
            )
        }
    }

    private fun skipColourMap() {
        // padding
        skipFully(1)
        // first colour
        skipFully(2)
        val numColors = din.readUnsignedShort()
        // 3 × u16 per colour
        skipFully(numColors * 6)
    }

    private fun handleServerCutText() {
        // padding
        skipFully(3)
        val len = din.readInt()
        when {
            len > 0 -> {
                // Standard clipboard text (ISO 8859-1). The length is a U32 off
                // the wire, so cap it before allocating.
                if (len > MAX_BLOB_BYTES) {
                    throw java.io.IOException(
                        uiText(R.string.err_vnc_cut_text, len, MAX_BLOB_BYTES)
                    )
                }
                val bytes = ByteArray(len)
                din.readFully(bytes)
                listener?.onClipboardText(String(bytes, Charsets.ISO_8859_1))
            }

            len < 0 -> {
                // Extended clipboard (rfbproto §7.6.4 extension): abs(len) bytes of structured data.
                // Format: U32 flags + optional sub-fields per flag.
                // We consume the entire payload and log the flags; no clipboard action taken.
                // Use Long arithmetic to avoid Int overflow when len == Int.MIN_VALUE.
                val extLen = (-len.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                if (extLen >= 4) {
                    val flags = din.readInt()
                    Logger.d(TAG, "ExtendedClipboard flags=0x${flags.toString(16).uppercase()} extLen=$extLen")
                    if (extLen > 4) skipFully(extLen - 4)
                } else {
                    skipFully(extLen)
                }
            }
            // len == 0: empty cut-text; nothing to do
        }
    }

    /**
     * Consume a QEMU extended server message (type 255 / 0xFF).
     *
     * Wire format (type byte already consumed by event loop):
     *   U8  sub-type
     *   sub-type-specific payload
     *
     * Only sub-type 1 (Audio) is defined for server→client.
     * Sub-types 0 (extended key event) and 2 (pointer motion) are
     * client→server only and must never appear here.
     *
     * IMPORTANT: sub-type is 1 byte (U8), NOT 2 bytes.  Reading it as U16
     * consumed the first byte of the audio op field, desyncing the stream.
     */
    private fun handleQemuExt() {
        // U8, not U16
        val subType = din.readUnsignedByte()
        when (subType) {
            RfbConstants.QEMU_EXT_AUDIO -> {
                // Audio stream control.
                // Op values (U16):
                //   0 = stream end   (no extra payload)
                //   1 = stream begin (U8 format + U8 nchannels + U32 freq = 6 bytes)
                //   2 = audio data   (U32 length + length bytes of PCM)
                val op = din.readUnsignedShort()
                when (op) {
                    RfbConstants.QEMU_AUDIO_END -> {
                        /* stream end — no extra payload */
                    }

                    RfbConstants.QEMU_AUDIO_BEGIN -> {
                        // U8: sample format
                        skipFully(1)
                        // U8: number of channels
                        skipFully(1)
                        // U32: frequency (Hz)
                        skipFully(4)
                    }

                    RfbConstants.QEMU_AUDIO_DATA -> {
                        val len = din.readInt()
                        if (len < 0 || len > 1_048_576) {
                            throw java.io.IOException(
                                uiText(R.string.err_vnc_audio_large, len)
                            )
                        }
                        if (len > 0) skipFully(len)
                    }

                    else -> {
                        // Unknown audio op — payload size is unknowable, stream is desynced.
                        Logger.w(TAG, "Unknown QEMU audio op $op — closing to avoid stream desync")
                        running.set(false)
                        throw java.io.IOException(uiText(R.string.err_vnc_audio_op, op))
                    }
                }
            }

            else -> {
                // Sub-types 0 and 2 are client-only; any other value is unknown.
                // Cannot skip safely without knowing the payload size — close.
                Logger.w(TAG, "Unexpected QEMU ext sub-type $subType — closing session")
                running.set(false)
                throw ConsoleProtocolException(uiText(R.string.err_vnc_ext_subtype, subType))
            }
        }
    }

    /**
     * Handle a top-level ServerFence message (type 248).
     *
     * Format (after message type byte):
     *   3 bytes padding · u32 flags · u8 length · length bytes data
     *
     * QEMU/Proxmox sends a ServerFence with the SyncNext flag set before the
     * first FramebufferUpdate.  Until the client echoes it back with a
     * ClientFence, the server holds the update queue — this is why the screen
     * stays permanently black: the first real FramebufferUpdate is queued
     * behind the fence and never arrives.
     *
     * We respond by echoing the SAME flags.  Per the Fence extension spec,
     * the client must echo the server's flags verbatim (only the Request bit,
     * bit 31, should be cleared — but server-sent ServerFence messages never
     * set it, so the reply is always flags as-is).  If we clear SyncNext
     * (bit 2) before replying, QEMU/Proxmox does not recognise the response
     * as a valid acknowledgement and keeps the update queue blocked forever.
     */
    private fun handleServerFence() {
        // padding
        skipFully(3)
        val flags = din.readInt()
        val len = din.readUnsignedByte()
        val data = if (len > 0) ByteArray(len).also { din.readFully(it) } else ByteArray(0)
        Logger.d(TAG, "ServerFence flags=0x${flags.toString(16).uppercase()} len=$len")

        // Echo verbatim — clear only the Request bit (0x80000000) which the
        // server never sets in a ServerFence but which we must not reflect
        // as a request back to the server.  All other bits (BlockBefore,
        // BlockAfter, SyncNext) must be preserved so the server knows which
        // fence this reply belongs to and unblocks its update queue.
        val replyFlags = flags and 0x7FFFFFFF
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_CLIENT_FENCE)
            // padding
            dout.writeByte(0)
            dout.writeByte(0)
            dout.writeByte(0)
            dout.writeInt(replyFlags)
            dout.writeByte(len)
            if (len > 0) dout.write(data)
            dout.flush()
        }
        Logger.d(TAG, "ClientFence replied flags=0x${replyFlags.toString(16).uppercase()}")
    }

    /**
     * Handle an inline Fence pseudo-rect inside a FramebufferUpdate.
     *
     * Format (after the 10-byte rect header):
     *   u32 flags · u8 length · length bytes data
     *
     * Same echo-verbatim rule as [handleServerFence]: preserve all flag bits
     * except the Request bit (31) so the server can match this reply to its
     * outstanding fence and unblock further updates.
     */
    private fun handleInlineFence() {
        val flags = din.readInt()
        val len = din.readUnsignedByte()
        val data = if (len > 0) ByteArray(len).also { din.readFully(it) } else ByteArray(0)
        Logger.d(TAG, "Inline Fence pseudo-rect flags=0x${flags.toString(16).uppercase()} len=$len")

        // clear Request bit only
        val replyFlags = flags and 0x7FFFFFFF
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_CLIENT_FENCE)
            dout.writeByte(0)
            dout.writeByte(0)
            dout.writeByte(0)
            dout.writeInt(replyFlags)
            dout.writeByte(len)
            if (len > 0) dout.write(data)
            dout.flush()
        }
    }

    /**
     * Handle a CursorWithAlpha pseudo-rect (-314).
     *
     * Payload: [w]×[h]×4 bytes, pre-multiplied RGBA (R, G, B, A byte order).
     * Hotspot is carried in the rectangle's x/y fields ([hotX], [hotY]).
     * A synthetic 1-bit mask is derived from the alpha channel so the same
     * [RfbListener.onCursorUpdate] contract as [handleCursor] is maintained.
     */
    private fun handleCursorWithAlpha(hotX: Int, hotY: Int, w: Int, h: Int) {
        // The CursorWithAlpha payload starts with a U32 naming the encoding the
        // cursor image itself uses — it is NOT raw RGBA straight after the rect
        // header. Skipping it left the reader 4 bytes behind for the rest of the
        // session: the next rect header was read from inside the cursor bitmap,
        // which is what made TigerVNC sessions die on the first update.
        val cursorEncoding = din.readInt()
        if (cursorEncoding != RfbConstants.ENC_RAW) {
            // Only Raw is emitted in practice (TigerVNC hardcodes it). Anything
            // else has an unknown payload length, so the stream cannot be
            // resynchronised — fail loudly instead of silently desyncing.
            Logger.w(TAG, "CursorWithAlpha uses unsupported encoding $cursorEncoding — closing session")
            running.set(false)
            throw java.io.IOException(uiText(R.string.err_vnc_cursor_encoding, cursorEncoding))
        }
        if (w <= 0 || h <= 0) return
        checkCursorSize(w, h, "CursorWithAlpha")
        val count = w * h
        val buf = ByteArray(count * 4)
        din.readFully(buf)
        val pixels = IntArray(count)
        for (i in 0 until count) {
            val base = i * 4
            val r = buf[base].toInt() and 0xFF
            val g = buf[base + 1].toInt() and 0xFF
            val b = buf[base + 2].toInt() and 0xFF
            val a = buf[base + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        // Synthesise a 1-bit mask from alpha (non-zero alpha = visible pixel).
        val stride = (w + 7) / 8
        val mask = ByteArray(stride * h)
        for (row in 0 until h) {
            for (col in 0 until w) {
                if ((pixels[row * w + col] ushr 24) > 0) {
                    mask[row * stride + col / 8] =
                        (mask[row * stride + col / 8].toInt() or (0x80 ushr (col % 8))).toByte()
                }
            }
        }
        cursorW = w
        cursorH = h
        cursorHotX = hotX
        cursorHotY = hotY
        cursorPixels = pixels
        cursorMask = mask
        listener?.onCursorUpdate(hotX, hotY, w, h, pixels, mask)
    }

    /**
     * Handle an UltraVNC ResizeFrameBuffer message (type 4).
     *
     * Payload (after the type byte already consumed by event loop):
     *   U8 padding · U16 width · U16 height
     */
    private fun handleUltraVncResize() {
        // padding
        skipFully(1)
        val w = din.readUnsignedShort()
        val h = din.readUnsignedShort()
        if (w > 0 && h > 0) {
            Logger.i(TAG, "UltraVNC ResizeFrameBuffer: $w×$h")
            fbWidth = w
            fbHeight = h
            framebuffer = allocFramebuffer(fbWidth, fbHeight)
            listener?.onDesktopResize(fbWidth, fbHeight, framebuffer)
            rearmContinuousUpdates()
            sendUpdateRequest(0, 0, fbWidth, fbHeight, incremental = false)
        }
    }

    /**
     * Consume a PalmVNC 2.0 resize message (type 15 / 0x0F).
     *
     * Payload: U16 width · U16 height (4 bytes).
     * PalmVNC is obsolete; we consume the data silently.
     */
    private fun skipPalmVncResize() {
        val w = din.readUnsignedShort()
        val h = din.readUnsignedShort()
        Logger.d(TAG, "PalmVNC type-15 resize: $w×$h (ignored)")
    }

    /**
     * Consume an xvp power-control server message (type 250 / 0xFA).
     *
     * Payload (after the type byte):
     *   U8 padding · U8 version · U8 code
     *
     * xvp codes: 1=fail, 2=init, 3=shutdown, 4=reboot, 5=reset.
     * We log and discard — power-control responses do not affect the display.
     */
    private fun handleXvp() {
        // padding
        skipFully(1)
        val version = din.readUnsignedByte()
        val code = din.readUnsignedByte()
        Logger.d(TAG, "xvp message: version=$version code=$code (power control, not handled)")
    }

    /**
     * Consume a gii (General Input Interface) server message (type 253 / 0xFD).
     *
     * Payload (after the type byte):
     *   U8  subtype/endian — bit 7: 0 = big-endian length, 1 = little-endian length
     *   2 bytes  EU16 length of remaining payload (endian per bit 7 above)
     *   length bytes  sub-message payload
     *
     * gii is used to describe input device capabilities; we consume the data
     * so the stream stays aligned.
     */
    private fun handleGii() {
        val header = din.readUnsignedByte()
        val bigEndian = (header and 0x80) == 0
        val b0 = din.readUnsignedByte()
        val b1 = din.readUnsignedByte()
        val payloadLen = if (bigEndian) (b0 shl 8) or b1 else (b1 shl 8) or b0
        if (payloadLen > 0) skipFully(payloadLen)
        Logger.d(TAG, "gii message: subtype=0x${(header and 0x7F).toString(16)} len=$payloadLen (not handled)")
    }

    // ── Client → Server input events ─────────────────────────────────────

    /**
     * Send a pointer event. [buttonMask] is a bitmask of [RfbConstants.BTN_*].
     * [x] and [y] are framebuffer-space coordinates.
     */
    fun sendPointerEvent(x: Int, y: Int, buttonMask: Int) {
        // Guard: fbWidth/fbHeight are 0 until serverInit() completes. coerceIn(0, -1)
        // throws IllegalArgumentException, which would crash the caller's thread.
        if (fbWidth <= 0 || fbHeight <= 0) return
        Logger.d(TAG, "PointerEvent x=$x y=$y mask=$buttonMask")
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_POINTER_EVENT)
            dout.writeByte(buttonMask)
            dout.writeShort(x.coerceIn(0, fbWidth - 1))
            dout.writeShort(y.coerceIn(0, fbHeight - 1))
            dout.flush()
        }
    }

    /**
     * Send a key event. [keysym] is an X11 keysym (see [RfbConstants.KEY_*]).
     */
    fun sendKeyEvent(keysym: Long, down: Boolean) {
        // Guard: same rule as sendPointerEvent — fbWidth/fbHeight are 0 until
        // serverInit() completes. A key typed mid-handshake would interleave a
        // C2S message into the security/init exchange and desync the protocol.
        if (fbWidth <= 0 || fbHeight <= 0) {
            Logger.d(TAG, "KeyEvent dropped (handshake incomplete) keysym=0x${keysym.toString(16)} down=$down")
            return
        }
        Logger.d(TAG, "KeyEvent keysym=0x${keysym.toString(16)} down=$down")
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_KEY_EVENT)
            dout.writeByte(if (down) 1 else 0)
            // padding
            dout.writeShort(0)
            dout.writeInt(keysym.toInt())
            dout.flush()
        }
    }

    /** Send ClientCutText so clipboard paste works from device → VM. */
    fun sendClipboardText(text: String) {
        // Guard: same pre-handshake rule as sendKeyEvent/sendPointerEvent.
        if (fbWidth <= 0 || fbHeight <= 0) return
        // RFC 6143 §7.5.6: the text is Latin-1 and an end of line is a single
        // LF; a CR is not allowed. Android clipboard content copied from a
        // Windows source carries CRLF, which the VM would paste as a stray
        // control character on every line.
        val bytes = text.replace("\r\n", "\n").replace('\r', '\n')
            .toByteArray(Charsets.ISO_8859_1)
        synchronized(outLock) {
            dout.writeByte(RfbConstants.C2S_CLIENT_CUT_TEXT)
            // padding
            dout.write(ByteArray(3))
            dout.writeInt(bytes.size)
            dout.write(bytes)
            dout.flush()
        }
    }

    // ── Framebuffer dimensions (safe to read from any thread) ─────────────

    val width: Int get() = fbWidth
    val height: Int get() = fbHeight
}

/**
 * Callbacks fired on the RfbClient reader thread.
 * Implementations must switch to the main thread for UI operations.
 */
interface RfbListener {
    /**
     * Called once after ServerInit. [framebuffer] is the shared pixel array;
     * the listener should keep a reference — it is updated in place on each
     * [onFramebufferUpdate] call.
     */
    fun onConnected(width: Int, height: Int, name: String, framebuffer: IntArray)

    /**
     * Called after each FramebufferUpdate is decoded. The dirty region is
     * [x], [y] .. [x]+[w], [y]+[h] within [framebuffer].
     */
    fun onFramebufferUpdate(x: Int, y: Int, w: Int, h: Int, framebuffer: IntArray)

    /** Server requested a framebuffer resize. New [framebuffer] is provided. */
    fun onDesktopResize(width: Int, height: Int, framebuffer: IntArray)

    /** Server sent an audio bell event. */
    fun onBell() {}

    /** Server clipboard text arrived. */
    fun onClipboardText(text: String) {}

    /** Software cursor image updated. */
    fun onCursorUpdate(
        hotX: Int,
        hotY: Int,
        w: Int,
        h: Int,
        pixels: IntArray,
        mask: ByteArray
    ) {}

    /** Fatal protocol error. */
    fun onError(message: String)

    /** Connection closed cleanly. */
    fun onDisconnected(reason: String) {}

    /**
     * The server has confirmed it supports client-initiated resize by sending
     * an unsolicited ExtendedDesktopSize rectangle (reason=0).  Callers that
     * want to request a specific size (e.g. [VncConsoleChannel]) should call
     * [RfbClient.sendSetDesktopSize] here.  Default implementation is a no-op.
     */
    fun onExtendedDesktopSizeReady() {}

    /**
     * Server sent a [RfbConstants.ENC_DESKTOP_NAME] pseudo-rect after the
     * initial handshake — the VM has renamed its desktop (X11 wmname change,
     * Windows hostname change, hypervisor live-rename, etc.).  Default
     * implementation is a no-op; UIs that show the desktop name in a title
     * bar should override this to refresh.
     */
    fun onDesktopNameChanged(name: String) {}
}
