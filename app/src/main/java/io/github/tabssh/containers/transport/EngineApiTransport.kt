package io.github.tabssh.containers.transport

import io.github.tabssh.R
import io.github.tabssh.containers.ContainerEngine
import io.github.tabssh.containers.EngineCapability
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

/**
 * Primary transport: Docker Engine REST API over `http://127.0.0.1:{relayPort}`
 * where [relayPort] is the local end of a [SocketRelay] (streamlocal channel
 * or dial-stdio relay) to the host's docker.sock.
 *
 * API version negotiation: one
 * unversioned `GET /version`, negotiated = min(client ceiling
 * [DockerApiParsers.CLIENT_MAX_API_VERSION], server ApiVersion), cached for
 * the transport's lifetime; ContainerHost.pinnedApiVersion overrides.
 *
 * Compose and remote-file operations still run over SSH exec (compose has no
 * REST API) via the shared [RemoteExecOps].
 */
class EngineApiTransport(
    private val host: ContainerHost,
    private val relay: SocketRelay,
    private val runner: SshExecRunner,
    resolver: EngineSocketResolver = EngineSocketResolver(host, runner)
) : ContainerTransport {

    private companion object {
        private const val TAG = "EngineApiTransport"
        private const val CONNECT_TIMEOUT_S = 15L
        private const val READ_TIMEOUT_S = 60L

        /** Longest an image pull may stay silent before it is treated as stalled. */
        private const val PULL_IDLE_TIMEOUT_S = 180L

        /** Cap on a single non-streaming response body held in memory (8 MiB). */
        private const val MAX_BODY_BYTES = 8L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)
    }

    private val engine: ContainerEngine = host.engineType()

    private val gate = EngineCapabilityGate(engine)

    private val remoteOps = RemoteExecOps(runner, host, EngineCliContext(host, resolver))

    /**
     * Client for one-shot requests — bounded read timeout, no connection
     * reuse. Every pooled-connection reuse against the SSH socket relay
     * hangs until the read timeout (fresh connections always work — each
     * gets its own SSH channel to the daemon socket), so keep-alive is
     * disabled: `Connection: close` makes both sides tear the connection
     * down after each exchange, and the zero-idle pool stops OkHttp from
     * ever handing a used connection to a later request.
     */
    private val client = io.github.tabssh.network.SharedHttpClient.isolatedBuilder()
        .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        .writeTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        // Authenticates every connection to relay.localPort against the
        // relay's per-session token preamble (SocketRelay.authenticateClient).
        .socketFactory(RelayTokenSocketFactory(relay.token))
        .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder().header("Connection", "close").build()
            )
        }
        .build()

    /**
     * Client for image pulls: the read timeout is the longest the stream may stay silent, so a pull
     * that is downloading is never cut off but one that has stalled is no longer waited on forever.
     */
    private val pullClient = client.newBuilder()
        .readTimeout(PULL_IDLE_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    /** Client for follow/stream endpoints — no read timeout. */
    private val streamingClient = client.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** Cached negotiated API version ("1.43" style). */
    @Volatile
    private var negotiatedVersion: String? =
        host.pinnedApiVersion?.takeIf { it.isNotBlank() }

    private fun baseUrl(): String {
        val port = relay.localPort
            ?: throw TransportUnavailableException(
                ContainerTransportMessages.allTiersFailed(engine),
                detail = uiText(R.string.err_ct_relay_closed)
            )
        return "http://127.0.0.1:$port"
    }

    /**
     * The negotiated version prefix ("/v1.43"), performing the one-time
     * unversioned `GET /version` negotiation on first use.
     */
    private suspend fun versionPrefix(): String {
        negotiatedVersion?.let { return "/v$it" }
        val info = fetchVersionUnversioned()
        val negotiated = DockerApiParsers.negotiateApiVersion(
            DockerApiParsers.CLIENT_MAX_API_VERSION,
            info?.apiVersion,
            info?.minApiVersion
        )
        negotiatedVersion = negotiated
        Logger.i(TAG, "negotiated Engine API version $negotiated " +
            "(server=${info?.apiVersion}, min=${info?.minApiVersion})")
        return "/v$negotiated"
    }

    /** Unversioned `GET /version` used for negotiation and tier probing. */
    private suspend fun fetchVersionUnversioned(): ContainerEngineVersion? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${baseUrl()}/version").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            DockerApiParsers.parseVersion(readBoundedBody(response))
        }
    }

    // ── HTTP plumbing ────────────────────────────────────────────────────────

    /**
     * Read a non-streaming response body, capped at [MAX_BODY_BYTES].
     *
     * The daemon sits behind an SSH relay on a remote host, so its answers are
     * remote input: an unbounded `string()` would let one oversized `inspect`
     * or `logs` reply exhaust the app's heap.
     */
    private fun readBoundedBody(response: Response): String {
        val bytes = response.peekBody(MAX_BODY_BYTES).bytes()
        if (bytes.size.toLong() >= MAX_BODY_BYTES) {
            Logger.w(TAG, "response body reached the $MAX_BODY_BYTES byte cap; truncated")
        }
        return bytes.toString(Charsets.UTF_8)
    }

    /** Map an HTTP failure response to the matching ContainerResult. */
    private fun classifyHttp(context: String, response: Response): ContainerResult<Nothing> {
        val body = try {
            readBoundedBody(response)
        } catch (e: Exception) {
            Logger.w("EngineApiTransport", "classifyHttp failed: ${e.javaClass.simpleName}: ${e.message}")
            ""
        }
        val detail = try {
            JSONObject(body).optString("message").ifEmpty { body }
        } catch (e: Exception) {
            Logger.w("EngineApiTransport", "classifyHttp failed: ${e.javaClass.simpleName}: ${e.message}")
            body
        }.trim().take(500)
        return when (response.code) {
            404 -> ContainerResult.NotFound(context, detail)
            401, 403 -> ContainerResult.PermissionDenied(
                ContainerTransportMessages.socketPermission(engine), detail)
            else -> ContainerResult.Error("$context (HTTP ${response.code})", detail)
        }
    }

    /** Run one request, mapping transport errors and HTTP failures. */
    private suspend fun <T> call(
        context: String,
        build: (String) -> Request,
        parse: (String) -> T
    ): ContainerResult<T> = withContext(Dispatchers.IO) {
        try {
            val prefix = versionPrefix()
            val request = build("${baseUrl()}$prefix")
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    classifyHttp(context, response)
                } else {
                    ContainerResult.Success(parse(readBoundedBody(response)))
                }
            }
        } catch (e: TransportUnavailableException) {
            ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: java.io.IOException) {
            ContainerResult.TransportUnavailable(context, e.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("EngineApiTransport", "call failed: ${e.javaClass.simpleName}: ${e.message}")
            ContainerResult.Error(context, e.message)
        }
    }.logFailure(TAG, context)

    private suspend fun <T> get(context: String, path: String, parse: (String) -> T): ContainerResult<T> =
        call(context, { base -> Request.Builder().url("$base$path").get().build() }, parse)

    private suspend fun post(context: String, path: String): ContainerResult<Unit> =
        call(context, { base -> Request.Builder().url("$base$path").post(EMPTY_BODY).build() }, { })

    private suspend fun postJson(context: String, path: String, body: JSONObject): ContainerResult<Unit> =
        call(
            context,
            { base ->
                Request.Builder()
                    .url("$base$path")
                    .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            },
            { }
        )

    private suspend fun delete(context: String, path: String): ContainerResult<Unit> =
        call(context, { base -> Request.Builder().url("$base$path").delete().build() }, { })

    /**
     * Open a streaming GET/POST and emit lines produced by [consume] until
     * the collector cancels; cancellation closes the response, which unblocks
     * the reader thread.
     */
    private fun <T> streamingFlow(
        path: String,
        post: Boolean = false,
        onFailure: ((String) -> T)? = null,
        streamClient: OkHttpClient = streamingClient,
        consume: (Response, kotlinx.coroutines.channels.SendChannel<T>) -> Unit
    ): Flow<T> = channelFlow {
        val prefix = versionPrefix()
        val builder = Request.Builder().url("${baseUrl()}$prefix$path")
        if (post) builder.post(EMPTY_BODY) else builder.get()
        val call = streamClient.newCall(builder.build())
        // Collector cancellation closes the channel; cancelling the call
        // closes the socket, which unblocks the blocking body reader below.
        channel.invokeOnClose { call.cancel() }
        // execute() itself can fail (relay down, daemon gone); that is a closed
        // stream for the collector, not an exception thrown out of the Flow.
        val response = try {
            call.execute()
        } catch (e: java.io.IOException) {
            val message = "stream to $path failed to open: ${e.message}"
            Logger.w(TAG, message)
            onFailure?.let { channel.trySend(it(message)) }
            return@channelFlow
        }
        try {
            if (!response.isSuccessful) {
                // The daemon refused the request (unknown image, auth, bad name): report it
                // instead of ending the stream as if nothing went wrong.
                val failure = classifyHttp(uiText(R.string.err_ct_request_to, path), response)
                Logger.w(TAG, "stream to $path rejected: ${failure.failureSummary()}")
                onFailure?.let { channel.trySend(it(failure.failureSummary())) }
                return@channelFlow
            }
            consume(response, channel)
        } catch (e: java.io.IOException) {
            // Normal teardown when the collector cancels mid-read; a consumer that asked for
            // failures (an image pull) must also learn that the stream broke.
            Logger.d(TAG, "stream ended: ${e.message}")
            onFailure?.let { channel.trySend(it("stream interrupted: ${e.message}")) }
        } finally {
            response.close()
            call.cancel()
        }
    }.flowOn(Dispatchers.IO)

    // ── Containers ───────────────────────────────────────────────────────────

    override suspend fun listContainers(all: Boolean): ContainerResult<List<ContainerSummary>> =
        get(uiText(R.string.err_ct_list_containers), "/containers/json?all=${if (all) 1 else 0}") {
            DockerApiParsers.parseContainerList(it)
        }

    override suspend fun inspectContainer(id: String): ContainerResult<String> =
        get(uiText(R.string.err_ct_inspect_container), "/containers/${urlEncode(id)}/json") { it }

    override suspend fun containerAction(id: String, action: ContainerAction): ContainerResult<Unit> =
        post(uiText(R.string.err_ct_action_container, action.verb), "/containers/${urlEncode(id)}/${action.verb}")

    override suspend fun renameContainer(id: String, newName: String): ContainerResult<Unit> =
        post(uiText(R.string.err_ct_rename_container),
            "/containers/${urlEncode(id)}/rename?name=${urlEncode(newName)}")

    override suspend fun removeContainer(id: String, force: Boolean): ContainerResult<Unit> =
        delete(uiText(R.string.err_ct_remove_container),
            "/containers/${urlEncode(id)}?force=${if (force) 1 else 0}")

    override suspend fun createAndStartContainer(
        name: String,
        createBody: JSONObject,
        runArgv: List<String>
    ): ContainerResult<Unit> {
        // POST the recreate-plan body verbatim; the response carries the Id.
        val created = call(
            uiText(R.string.err_ct_create_container, name),
            { base ->
                Request.Builder()
                    .url("$base/containers/create?name=${urlEncode(name)}")
                    .post(createBody.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            },
            { body -> JSONObject(body).optString("Id") }
        )
        val id = when (created) {
            is ContainerResult.Success -> created.value
            is ContainerResult.PermissionDenied -> return created
            is ContainerResult.NotFound -> return created
            is ContainerResult.EngineNotInstalled -> return created
            is ContainerResult.TransportUnavailable -> return created
            is ContainerResult.Error -> return created
        }
        if (id.isEmpty()) {
            return ContainerResult.Error(uiText(R.string.err_ct_create_container, name), uiText(R.string.err_ct_no_create_id))
        }
        return post(uiText(R.string.err_ct_start_container, name), "/containers/${urlEncode(id)}/start")
    }

    override fun streamLogs(id: String, tail: Int?): Flow<String> {
        val tailArg = tail?.toString() ?: "all"
        val path = "/containers/${urlEncode(id)}/logs?follow=1&stdout=1&stderr=1&tail=$tailArg"
        return streamingFlow(path) { response, channel ->
            val stream = response.body?.byteStream() ?: return@streamingFlow
            // Chunked multiplexed stream → demuxed text lines.
            DockerApiParsers.decodeLogStream(stream) { line ->
                channel.trySend(line)
            }
        }
    }

    override fun streamStats(id: String): Flow<ContainerStats> {
        val path = "/containers/${urlEncode(id)}/stats?stream=1"
        return streamingFlow(path) { response, channel ->
            val reader = response.body?.charStream()?.let { BufferedReader(it) } ?: return@streamingFlow
            var line = DockerApiParsers.readBoundedLine(reader)
            while (line != null) {
                DockerApiParsers.parseApiStats(line)?.let { channel.trySend(it) }
                line = DockerApiParsers.readBoundedLine(reader)
            }
        }
    }

    // ── Images ───────────────────────────────────────────────────────────────

    override suspend fun listImages(): ContainerResult<List<ContainerImageSummary>> =
        get(uiText(R.string.err_ct_list_images), "/images/json") { DockerApiParsers.parseImageList(it) }

    override suspend fun inspectImage(ref: String): ContainerResult<String> =
        get(uiText(R.string.err_ct_inspect_image), "/images/${urlEncode(ref)}/json") { it }

    override fun pullImage(ref: String): Flow<PullProgressEvent> {
        val (image, tag) = DockerApiParsers.splitImageRef(ref)
        val path = "/images/create?fromImage=${urlEncode(image)}&tag=${urlEncode(tag)}"
        return streamingFlow(
            path,
            post = true,
            onFailure = { message -> PullProgressEvent(status = message, error = message) },
            streamClient = pullClient
        ) { response, channel ->
            val reader = response.body?.charStream()?.let { BufferedReader(it) } ?: return@streamingFlow
            // NDJSON progress stream — one JSON object per line.
            var line = DockerApiParsers.readBoundedLine(reader)
            while (line != null) {
                DockerApiParsers.parsePullProgressLine(line)?.let { channel.trySend(it) }
                line = DockerApiParsers.readBoundedLine(reader)
            }
        }
    }

    override suspend fun removeImage(ref: String, force: Boolean): ContainerResult<Unit> =
        delete(uiText(R.string.err_ct_remove_image), "/images/${urlEncode(ref)}?force=${if (force) 1 else 0}")

    override suspend fun pruneImages(): ContainerResult<Unit> =
        post(uiText(R.string.err_ct_prune_images), "/images/prune")

    // ── Volumes ──────────────────────────────────────────────────────────────

    override suspend fun listVolumes(): ContainerResult<List<ContainerVolumeSummary>> =
        get(uiText(R.string.err_ct_list_volumes), "/volumes") { DockerApiParsers.parseVolumeList(it) }

    override suspend fun inspectVolume(name: String): ContainerResult<String> =
        get(uiText(R.string.err_ct_inspect_volume), "/volumes/${urlEncode(name)}") { it }

    override suspend fun createVolume(name: String, driver: String?): ContainerResult<Unit> {
        val body = JSONObject().put("Name", name)
        if (!driver.isNullOrBlank()) body.put("Driver", driver)
        return postJson(uiText(R.string.err_ct_create_volume), "/volumes/create", body)
    }

    override suspend fun removeVolume(name: String, force: Boolean): ContainerResult<Unit> =
        delete(uiText(R.string.err_ct_remove_volume), "/volumes/${urlEncode(name)}?force=${if (force) 1 else 0}")

    override suspend fun pruneVolumes(): ContainerResult<Unit> =
        post(uiText(R.string.err_ct_prune_volumes), "/volumes/prune")

    // ── Networks ─────────────────────────────────────────────────────────────

    override suspend fun listNetworks(): ContainerResult<List<ContainerNetworkSummary>> =
        get(uiText(R.string.err_ct_list_networks), "/networks") { DockerApiParsers.parseNetworkList(it) }

    override suspend fun inspectNetwork(id: String): ContainerResult<String> =
        get(uiText(R.string.err_ct_inspect_network), "/networks/${urlEncode(id)}") { it }

    override suspend fun createNetwork(name: String, driver: String?): ContainerResult<Unit> {
        val body = JSONObject().put("Name", name)
        if (!driver.isNullOrBlank()) body.put("Driver", driver)
        return postJson(uiText(R.string.err_ct_create_network), "/networks/create", body)
    }

    override suspend fun removeNetwork(id: String): ContainerResult<Unit> =
        delete(uiText(R.string.err_ct_remove_network), "/networks/${urlEncode(id)}")

    override suspend fun pruneNetworks(): ContainerResult<Unit> =
        post(uiText(R.string.err_ct_prune_networks), "/networks/prune")

    // ── Snapshots / profiles / projects (not Docker Engine API concepts) ─────

    override suspend fun listSnapshots(instance: String): ContainerResult<List<ContainerSnapshotSummary>> =
        gate.refusal(EngineCapability.SNAPSHOTS).asResult()

    override suspend fun createSnapshot(
        instance: String,
        name: String,
        stateful: Boolean
    ): ContainerResult<Unit> = gate.refusal(EngineCapability.SNAPSHOTS).asResult()

    override suspend fun restoreSnapshot(instance: String, name: String): ContainerResult<Unit> =
        gate.refusal(EngineCapability.SNAPSHOTS).asResult()

    override suspend fun removeSnapshot(instance: String, name: String): ContainerResult<Unit> =
        gate.refusal(EngineCapability.SNAPSHOTS).asResult()

    override suspend fun listProfiles(): ContainerResult<List<ContainerProfileSummary>> =
        gate.refusal(EngineCapability.PROFILES).asResult()

    override suspend fun inspectProfile(name: String): ContainerResult<String> =
        gate.refusal(EngineCapability.PROFILES).asResult()

    override suspend fun listProjects(): ContainerResult<List<ContainerProjectSummary>> =
        gate.refusal(EngineCapability.PROJECTS).asResult()

    override suspend fun inspectProject(name: String): ContainerResult<String> =
        gate.refusal(EngineCapability.PROJECTS).asResult()

    override val activeProject: String? = null

    override suspend fun selectProject(name: String): ContainerResult<Unit> =
        gate.refusal(EngineCapability.PROJECTS).asResult()

    // ── Engine ───────────────────────────────────────────────────────────────

    override suspend fun engineInfo(): ContainerResult<ContainerEngineInfo> {
        val result = get(uiText(R.string.err_ct_engine_info), "/info") { DockerApiParsers.parseInfo(it) }
        return when (result) {
            is ContainerResult.Success -> result.value?.let { ContainerResult.Success(it) }
                ?: ContainerResult.Error(uiText(R.string.err_ct_engine_info_bad))
            is ContainerResult.PermissionDenied -> result
            is ContainerResult.NotFound -> result
            is ContainerResult.EngineNotInstalled -> result
            is ContainerResult.TransportUnavailable -> result
            is ContainerResult.Error -> result
        }
    }

    override suspend fun hostFreeBytes(): ContainerResult<Long> = remoteOps.hostFreeBytes()

    override suspend fun engineVersion(): ContainerResult<ContainerEngineVersion> = withContext(Dispatchers.IO) {
        try {
            fetchVersionUnversioned()?.let { ContainerResult.Success(it) }
                ?: ContainerResult.Error(uiText(R.string.err_ct_engine_version_bad))
        } catch (e: TransportUnavailableException) {
            ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: java.io.IOException) {
            ContainerResult.TransportUnavailable(uiText(R.string.err_ct_engine_version), e.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("EngineApiTransport", "engineVersion failed: ${e.javaClass.simpleName}: ${e.message}")
            ContainerResult.Error(uiText(R.string.err_ct_engine_version), e.message)
        }
    }

    override suspend fun diskUsage(): ContainerResult<ContainerDiskUsage> =
        gate.reject(EngineCapability.DISK_USAGE)
            ?: get(uiText(R.string.err_ct_disk_usage), "/system/df") { DockerApiParsers.parseSystemDf(it) }

    // ── Compose + remote files (SSH exec via shared RemoteExecOps) ───────────

    override suspend fun composeUp(stackDir: String): ContainerResult<String> =
        remoteOps.composeUp(stackDir)

    override suspend fun composeDown(stackDir: String): ContainerResult<String> =
        remoteOps.composeDown(stackDir)

    override suspend fun composeDelete(stackDir: String, runDown: Boolean): ContainerResult<String> =
        remoteOps.composeDelete(stackDir, runDown)

    override suspend fun composePull(stackDir: String): ContainerResult<String> =
        remoteOps.composePull(stackDir)

    override suspend fun composeRestart(stackDir: String): ContainerResult<String> =
        remoteOps.composeRestart(stackDir)

    override suspend fun composeUpdate(stackDir: String, onOutput: ((String) -> Unit)?): ContainerResult<String> =
        remoteOps.composeUpdate(stackDir, onOutput)

    override suspend fun composePs(stackDir: String): ContainerResult<String> =
        remoteOps.composePs(stackDir)

    override fun composeLogs(stackDir: String, service: String?, tail: Int): Flow<String> =
        remoteOps.composeLogs(stackDir, service, tail)

    override suspend fun composeLs(): ContainerResult<List<ComposeLsEntry>> =
        remoteOps.composeLs()

    override suspend fun composeUpByProject(name: String, configFile: String): ContainerResult<String> =
        remoteOps.composeUpByProject(name, configFile)

    override suspend fun composeDownByProject(name: String, configFile: String): ContainerResult<String> =
        remoteOps.composeDownByProject(name, configFile)

    override suspend fun composePullByProject(name: String, configFile: String): ContainerResult<String> =
        remoteOps.composePullByProject(name, configFile)

    override suspend fun composeRestartByProject(name: String, configFile: String): ContainerResult<String> =
        remoteOps.composeRestartByProject(name, configFile)

    override suspend fun composePsByProject(name: String, configFile: String): ContainerResult<String> =
        remoteOps.composePsByProject(name, configFile)

    override fun composeLogsByProject(
        name: String,
        configFile: String,
        service: String?,
        tail: Int
    ): Flow<String> = remoteOps.composeLogsByProject(name, configFile, service, tail)

    override suspend fun detectComposeInvocation(): ContainerResult<ComposeInvocation> =
        remoteOps.detectComposeInvocation()

    override suspend fun readRemoteFile(path: String): ContainerResult<String> =
        remoteOps.readRemoteFile(path)

    override suspend fun writeRemoteFile(path: String, content: String): ContainerResult<Unit> =
        remoteOps.writeRemoteFile(path, content)

    override suspend fun listRemoteDir(path: String): ContainerResult<List<RemoteDirEntry>> =
        remoteOps.listRemoteDir(path)

    override suspend fun expandRemotePath(path: String): ContainerResult<String> =
        remoteOps.expandRemotePath(path)

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override suspend fun close() {
        relay.close()
        // Backstop for streaming calls whose collectors were not cancelled —
        // shutdown() only blocks new tasks and evictAll() only drops idle
        // connections, so cancel every in-flight call explicitly.
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")
}
