package io.github.tabssh.containers.transport

import android.util.Base64
import io.github.tabssh.R
import io.github.tabssh.containers.ContainerEngine
import io.github.tabssh.containers.EngineCapability
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * SSH-exec-backed operations shared by BOTH transports: compose commands
 * (compose has no REST API) and remote file primitives. Owns the
 * `$USER`/`$HOME` expansion cache and the base64 write primitive that keeps
 * arbitrary file content safe from shell quoting and heredoc corruption.
 *
 * Compose is a Docker-API-engine concept, so every compose entry point here is
 * gated on [EngineCapability.COMPOSE_STACKS]: on Incus or LXC/LXD the request
 * is refused before a command is built rather than producing a remote "unknown
 * command". The remote file primitives are engine-independent and ungated.
 */
class RemoteExecOps(
    private val strings: UiTextResolver,
    private val runner: SshExecRunner,
    private val host: ContainerHost,
    private val cliContext: EngineCliContext =
        EngineCliContext(host, EngineSocketResolver(host, runner))
) {

    private companion object {
        private const val TAG = "RemoteExecOps"
        private const val COMPOSE_TIMEOUT_MS = 300_000L
        private const val FILE_TIMEOUT_MS = 60_000L
        private val COMPOSE_FILE_NAMES = listOf("compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml")
        private const val COMPOSEMGR_DIRS = "/usr/local/bin /usr/local/sbin /usr/bin /usr/sbin /bin " +
            "/opt/bin /opt/local/bin /snap/bin \"\$HOME/.local/bin\" \"\$HOME/bin\" \"\$HOME/go/bin\""
    }

    private val engine: ContainerEngine = host.engineType()

    private val gate = EngineCapabilityGate(engine)

    // @Volatile: these caches are written from whichever Dispatchers.IO thread
    // first resolves them and read from every later call, which may run on a
    // different thread. Without it a stale null (or a partially published
    // ComposeInvocation) is visible to concurrent callers.

    /** Remote `$USER`/`$HOME` values, fetched once per instance. */
    @Volatile private var remoteUser: String? = null

    @Volatile private var remoteHome: String? = null

    /** Absolute composemgr path on the remote (null when absent), set once [composemgrProbed] is true. */
    @Volatile private var composemgrPath: String? = null

    @Volatile private var composemgrProbed: Boolean = false

    /** Compose invocation, detected once per instance. */
    @Volatile private var composeInvocation: ComposeInvocation? = null

    /** The engine binary to invoke — explicit per-host path or PATH lookup. */
    val dockerBin: String
        get() = host.cliBinary()

    /** The standalone compose binary — podman-compose on Podman, docker-compose elsewhere. */
    private val standaloneComposeBin: String
        get() = if (engine == ContainerEngine.PODMAN) "podman-compose" else "docker-compose"

    // ── Path expansion ──────────────────────────────────────────────────────

    /**
     * Expand `$USER`/`${USER}`/`$HOME`/`${HOME}` in [path] with the REMOTE
     * shell's values. The values are read from the remote once (plain
     * `"$USER"`/`"$HOME"` expansion in a fixed command) and substituted
     * locally, so the path string itself never reaches a remote shell in an
     * expandable position — later uses single-quote it.
     */
    suspend fun expandRemotePath(path: String): ContainerResult<String> {
        if (!path.contains("\$USER") && !path.contains("\$HOME")) {
            return ContainerResult.Success(path)
        }
        try {
            if (remoteUser == null || remoteHome == null) {
                // ${USER:-$(id -un)} covers shells where USER is unset (dash, containers).
                val result = runner.run(
                    "printf '%s\\n%s\\n' \"\${USER:-\$(id -un)}\" \"\$HOME\"",
                    FILE_TIMEOUT_MS
                )
                if (!result.isSuccess) {
                    return DockerCliParsers.classifyFailure(
                        strings.uiText(R.string.err_ct_resolve_home),
                        result.stderr,
                        result.stdout,
                        engine
                    )
                }
                val lines = result.stdout.trim().lines()
                remoteUser = lines.getOrElse(0) { "" }.trim()
                remoteHome = lines.getOrElse(1) { "" }.trim()
                Logger.d(TAG, "expandRemotePath: cached remote USER/HOME")
            }
            val expanded = path
                .replace("\${USER}", remoteUser.orEmpty())
                .replace("\$USER", remoteUser.orEmpty())
                .replace("\${HOME}", remoteHome.orEmpty())
                .replace("\$HOME", remoteHome.orEmpty())
            return ContainerResult.Success(expanded)
        } catch (e: TransportUnavailableException) {
            return ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("RemoteExecOps", "expandRemotePath failed: ${e.javaClass.simpleName}: ${e.message}")
            return ContainerResult.Error(strings.uiText(R.string.err_ct_expand_path), e.message)
        }
    }

    // ── Remote files ────────────────────────────────────────────────────────

    /**
     * Read a remote file. Content travels base64-encoded over the exec
     * channel so line endings and binary bytes survive untouched.
     */
    suspend fun readRemoteFile(path: String): ContainerResult<String> = withExpanded(path) { real ->
        val result = runner.run("base64 ${SshExecRunner.shQuote(real)}", FILE_TIMEOUT_MS)
        if (!result.isSuccess) {
            return@withExpanded DockerCliParsers.classifyFailure(
                strings.uiText(R.string.err_ct_read_file),
                result.stderr,
                result.stdout,
                engine
            )
        }
        val decoded = try {
            // DEFAULT tolerates the line wrapping remote base64 emits.
            Base64.decode(result.stdout, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            Logger.w("RemoteExecOps", "readRemoteFile failed: ${e.javaClass.simpleName}: ${e.message}")
            return@withExpanded ContainerResult.Error(strings.uiText(R.string.err_ct_file_corrupt), e.message)
        }
        ContainerResult.Success(String(decoded, Charsets.UTF_8))
    }

    /**
     * Write [content] to a remote file. The parent directory is created with
     * `mkdir -p` first (spec requirement); the payload is base64 in a
     * single-quoted argument — base64 text contains no quote characters, so
     * no shell state can corrupt it and no heredoc is needed.
     */
    suspend fun writeRemoteFile(path: String, content: String): ContainerResult<Unit> = withExpanded(path) { real ->
        val parent = real.substringBeforeLast('/', "")
        val encoded = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val mkdir = if (parent.isNotEmpty()) "mkdir -p ${SshExecRunner.shQuote(parent)} && " else ""
        val cmd = mkdir +
            "printf '%s' ${SshExecRunner.shQuote(encoded)} | base64 -d > ${SshExecRunner.shQuote(real)}"
        val result = runner.run(cmd, FILE_TIMEOUT_MS)
        if (!result.isSuccess) {
            return@withExpanded DockerCliParsers.classifyFailure(
                strings.uiText(R.string.err_ct_write_file),
                result.stderr,
                result.stdout,
                engine
            )
        }
        ContainerResult.Success(Unit)
    }

    /**
     * List a remote directory. `ls -1Ap` prints one entry per line with a
     * trailing `/` on directories — parsed into [RemoteDirEntry] rows.
     */
    suspend fun listRemoteDir(path: String): ContainerResult<List<RemoteDirEntry>> = withExpanded(path) { real ->
        val result = runner.run("ls -1Ap ${SshExecRunner.shQuote(real)}", FILE_TIMEOUT_MS)
        if (!result.isSuccess) {
            return@withExpanded DockerCliParsers.classifyFailure(
                strings.uiText(R.string.err_ct_list_dir),
                result.stderr,
                result.stdout,
                engine
            )
        }
        val entries = result.stdout.lines()
            .filter { it.isNotBlank() }
            .map { line ->
                RemoteDirEntry(
                    name = line.removeSuffix("/"),
                    isDirectory = line.endsWith("/")
                )
            }
        ContainerResult.Success(entries)
    }

    // ── Compose ─────────────────────────────────────────────────────────────

    /**
     * Detect the compose invocation. A non-auto ContainerHost.composeInvocation
     * pin short-circuits; otherwise probe the plugin then the standalone
     * binary. Cached per instance.
     */
    suspend fun detectComposeInvocation(): ContainerResult<ComposeInvocation> {
        gate.reject(EngineCapability.COMPOSE_STACKS)?.let { return it }
        composeInvocation?.let { return ContainerResult.Success(it) }
        when (host.composeInvocation) {
            "plugin" -> return ContainerResult.Success(ComposeInvocation.PLUGIN.also { composeInvocation = it })
            "standalone" -> return ContainerResult.Success(ComposeInvocation.STANDALONE.also { composeInvocation = it })
        }
        return try {
            val env = cliContext.envPrefix()
            val plugin = runner.run("$env$dockerBin compose version 2>/dev/null", FILE_TIMEOUT_MS)
            if (plugin.isSuccess) {
                composeInvocation = ComposeInvocation.PLUGIN
                return ContainerResult.Success(ComposeInvocation.PLUGIN)
            }
            val standalone = runner.run("$env$standaloneComposeBin version 2>/dev/null", FILE_TIMEOUT_MS)
            if (standalone.isSuccess) {
                composeInvocation = ComposeInvocation.STANDALONE
                return ContainerResult.Success(ComposeInvocation.STANDALONE)
            }
            ContainerResult.TransportUnavailable(ContainerTransportMessages.composeMissing(engine))
        } catch (e: TransportUnavailableException) {
            ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("RemoteExecOps", "detectComposeInvocation failed: ${e.javaClass.simpleName}: ${e.message}")
            ContainerResult.Error(strings.uiText(R.string.err_ct_compose_detect), e.message)
        }
    }

    suspend fun composeUp(stackDir: String, onOutput: ((String) -> Unit)? = null): ContainerResult<String> = composeLifecycle(stackDir, "up", "up -d", onOutput)

    suspend fun composeDown(stackDir: String, onOutput: ((String) -> Unit)? = null): ContainerResult<String> = composeLifecycle(stackDir, "down", "down", onOutput)

    suspend fun composePull(stackDir: String, onOutput: ((String) -> Unit)? = null): ContainerResult<String> = composeLifecycle(stackDir, "pull", "pull", onOutput)

    suspend fun composeRestart(stackDir: String): ContainerResult<String> = composeLifecycle(stackDir, "restart", "restart")

    /**
     * Absolute path of the `composemgr` helper on the remote, or null when it is not installed.
     * A non-interactive SSH exec gets a minimal PATH that often lacks /usr/local/bin and the
     * user's own bin directories, so PATH is tried first and then those directories directly.
     * Only a definite answer is cached; a failed probe is retried on the next call.
     */
    private suspend fun composemgrBinary(): String? {
        if (composemgrProbed) return composemgrPath
        val probe = "command -v composemgr 2>/dev/null || for d in " + COMPOSEMGR_DIRS +
            "; do [ -x \"\$d/composemgr\" ] && echo \"\$d/composemgr\" && break; done"
        val found = try {
            val result = runner.run(probe, FILE_TIMEOUT_MS)
            result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("/") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "composemgr probe failed: ${e.message}")
            return null
        }
        composemgrPath = found
        composemgrProbed = true
        Logger.i(TAG, "composemgr probe: ${found ?: "not found"}")
        return found
    }

    /** Both streams of a finished command, stdout first, nothing dropped. */
    private fun fullOutput(result: ExecResult): String = buildString {
        append(result.stdout.trimEnd())
        if (result.stderr.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append(result.stderr.trimEnd())
        }
    }

    /** Free bytes on the remote host's root filesystem, where container storage normally resides. */
    suspend fun hostFreeBytes(): ContainerResult<Long> = try {
        val result = runner.run("df -Pk / | awk 'END { if (NR > 1) printf \"%.0f\\n\", $4 * 1024 }'", FILE_TIMEOUT_MS)
        if (!result.isSuccess) {
            failureWithOutput(strings.uiText(R.string.err_ct_storage_check), result)
        } else {
            val bytes = result.stdout.trim().toLongOrNull()
            if (bytes == null) {
                ContainerResult.Error(strings.uiText(R.string.err_ct_storage_parse))
            } else {
                ContainerResult.Success(bytes)
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        ContainerResult.Error(strings.uiText(R.string.err_ct_storage_check), e.message)
    }

    /** Show the exact shell command before its output in stack-action results. */
    private fun commandOutput(command: String, result: ExecResult): String = buildString {
        append("\$ ").append(command)
        fullOutput(result).takeIf { it.isNotBlank() }?.let {
            append('\n').append(it)
        }
    }

    /** Failure for a non-zero [result]: classified as before, carrying the entire output and exit code. */
    private fun failureWithOutput(
        context: String,
        result: ExecResult,
        command: String? = null
    ): ContainerResult<Nothing> {
        val classified = DockerCliParsers.classifyFailure(context, result.stderr, result.stdout, engine)
        val output = fullOutput(result)
        Logger.w(TAG, "$context: exit=${result.exitStatus} output=${output.take(300)}")
        val detail = buildString {
            command?.let { append("$ ").append(it).append('\n') }
            if (output.isNotEmpty()) append(output).append('\n')
            append("[exit ${result.exitStatus}]")
        }
        val withExit = if (classified is ContainerResult.Error) {
            classified.copy(message = "$context (exit ${result.exitStatus})")
        } else {
            classified
        }
        return withExit.withDetail(detail)
    }

    /**
     * Run a stack lifecycle verb: `composemgr --dir {dir} {mgrVerb}` when composemgr is installed,
     * otherwise compose's own [composeArgs] inside the stack directory (plugin, then standalone).
     */
    private suspend fun composeLifecycle(
        stackDir: String,
        mgrVerb: String,
        composeArgs: String,
        onOutput: ((String) -> Unit)? = null
    ): ContainerResult<String> {
        gate.reject(EngineCapability.COMPOSE_STACKS)?.let { return it }
        val mgr = composemgrBinary() ?: return composeCommand(
            stackDir,
            composeArgs,
            onOutput,
            showCommand = true
        )
        val env = cliContext.envPrefix()
        return withExpanded(stackDir) { real ->
            val cmd = "${env}${SshExecRunner.shQuote(mgr)} --dir ${SshExecRunner.shQuote(real)} $mgrVerb"
            onOutput?.invoke("\$ $cmd")
            // composemgr opens /dev/tty and reports an error on a plain exec channel
            val result = if (onOutput != null) {
                runner.runLiveInTerminal(cmd, COMPOSE_TIMEOUT_MS, onOutput)
            } else {
                runner.runInTerminal(cmd, COMPOSE_TIMEOUT_MS)
            }
            if (result.isSuccess) {
                ContainerResult.Success(commandOutput(cmd, result))
            } else {
                failureWithOutput(strings.uiText(R.string.err_ct_composemgr_failed, mgrVerb), result, cmd)
            }
        }
    }

    /**
     * Update a compose project in place: down, pull, up, through composemgr when installed and
     * compose otherwise. `up` always runs after `down`, so a failed pull brings the stack back on
     * its current image and is then reported as the failure.
     */
    suspend fun composeUpdate(
        stackDir: String,
        onOutput: ((String) -> Unit)? = null
    ): ContainerResult<String> {
        gate.reject(EngineCapability.COMPOSE_STACKS)?.let { return it }
        val steps: List<Triple<String, Boolean, suspend () -> ContainerResult<String>>> = listOf(
            Triple("down", true, { composeDown(stackDir, onOutput) }),
            Triple("pull", false, { composePull(stackDir, onOutput) }),
            Triple("up", true, { composeUp(stackDir, onOutput) })
        )
        val log = StringBuilder()
        var pullFailure: ContainerResult<String>? = null
        for ((name, fatal, run) in steps) {
            val result = run()
            if (result is ContainerResult.Success) {
                if (result.value.isNotBlank()) log.append(result.value.trimEnd()).append('\n')
            } else {
                result.detailOrNull()?.takeIf { it.isNotBlank() }?.let { log.append(it.trimEnd()).append('\n') }
                log.append("[$name failed]\n")
                if (fatal) return result.withDetail(log.toString().trimEnd())
                Logger.w(TAG, "compose $name failed; continuing so the stack comes back up")
                pullFailure = result
            }
        }
        return pullFailure?.withDetail(log.toString().trimEnd())
            ?: ContainerResult.Success(log.toString().trimEnd())
    }

    /**
     * Permanently delete a stack: `down` (unless [runDown] is false because the caller already
     * stopped it), then remove its files on the host. The whole directory goes only when it sits
     * strictly inside the host's compose base path; elsewhere just the compose file(s) are removed
     * so a directory the user keeps other data in is never wiped. A failed `down` aborts before
     * anything is deleted, so running containers are never orphaned.
     */
    suspend fun composeDelete(stackDir: String, runDown: Boolean = true): ContainerResult<String> {
        gate.reject(EngineCapability.COMPOSE_STACKS)?.let { return it }
        return withExpanded(stackDir) { real ->
            val dir = real.trimEnd('/')
            if (!dir.startsWith("/") || dir.split('/').any { it == ".." || it == "." }) {
                return@withExpanded ContainerResult.Error(strings.uiText(R.string.err_ct_unsafe_stack_path), dir)
            }
            val quoted = SshExecRunner.shQuote(dir)
            if (!runner.run("[ -d $quoted ]", FILE_TIMEOUT_MS).isSuccess) {
                return@withExpanded ContainerResult.Success(strings.uiText(R.string.err_ct_stack_dir_gone, dir))
            }
            val log = StringBuilder()
            if (runDown) {
                when (val down = composeDown(dir)) {
                    is ContainerResult.Success -> log.append("\$ down\n").append(down.value.trimEnd()).append('\n')
                    else -> return@withExpanded down
                }
            }
            val base = (expandRemotePath(host.composeBasePath.trimEnd('/')) as? ContainerResult.Success)
                ?.value?.trimEnd('/').orEmpty()
            val wholeDir = base.isNotEmpty() && dir.startsWith("$base/")
            val command = if (wholeDir) {
                "rm -rf -- $quoted"
            } else {
                "rm -f -- " + COMPOSE_FILE_NAMES.joinToString(" ") { SshExecRunner.shQuote("$dir/$it") }
            }
            val result = runner.run(command, FILE_TIMEOUT_MS)
            if (!result.isSuccess) {
                return@withExpanded failureWithOutput(strings.uiText(R.string.err_ct_stack_delete_failed), result)
            }
            log.append(
                if (wholeDir) {
                    strings.uiText(R.string.err_ct_deleted_dir, dir)
                } else {
                    strings.uiText(R.string.err_ct_deleted_compose, dir, base)
                }
            )
            ContainerResult.Success(log.toString())
        }
    }

    suspend fun composePs(stackDir: String): ContainerResult<String> = composeCommand(stackDir, "ps --format json")

    /**
     * Follow `compose logs` for a Room-tracked stack directory, optionally
     * scoped to one [service]. Mirrors [CliExecTransport.streamLogs]'s
     * merged-stream convention (`2>&1`).
     */
    fun composeLogs(stackDir: String, service: String? = null, tail: Int = 200): Flow<String> = flow {
        val invocation = resolveInvocationOrNull() ?: return@flow
        val prefix = invocationPrefix(invocation)
        val expanded = when (val exp = expandRemotePath(stackDir)) {
            is ContainerResult.Success -> exp.value
            else -> stackDir
        }
        val svc = service?.let { " ${SshExecRunner.shQuote(it)}" }.orEmpty()
        val cmd = "cd ${SshExecRunner.shQuote(expanded)} && " +
            "$prefix logs --tail $tail --follow$svc 2>&1"
        emitAll(runner.stream(cmd))
    }

    // ── Compose (discovered / untracked projects) ─────────────────────────────

    /** `docker compose ls --all --format json` — every project on the host. */
    suspend fun composeLs(): ContainerResult<List<ComposeLsEntry>> {
        val invocation = when (val detected = detectComposeInvocation()) {
            is ContainerResult.Success -> detected.value
            is ContainerResult.PermissionDenied -> return detected
            is ContainerResult.NotFound -> return detected
            is ContainerResult.EngineNotInstalled -> return detected
            is ContainerResult.TransportUnavailable -> return detected
            is ContainerResult.Error -> return detected
        }
        val prefix = invocationPrefix(invocation)
        return try {
            val result = runner.run("$prefix ls --all --format json", COMPOSE_TIMEOUT_MS)
            if (!result.isSuccess) {
                return DockerCliParsers.classifyFailure(
                    strings.uiText(R.string.err_ct_compose_ls_failed),
                    result.stderr,
                    result.stdout,
                    engine
                )
            }
            val listed = DockerCliParsers.parseComposeLs(result.stdout)
            ContainerResult.Success(listed + scanDownStacks(listed.map { it.name }.toSet()))
        } catch (e: TransportUnavailableException) {
            ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("RemoteExecOps", "composeLs failed: ${e.javaClass.simpleName}: ${e.message}")
            ContainerResult.Error(strings.uiText(R.string.err_ct_compose_ls_failed), e.message)
        }
    }

    /**
     * Stacks that are down have no containers, so `compose ls` forgets them. Look for
     * `{composeBasePath}/{name}/(compose|docker-compose).(yml|yaml)` and report every directory not
     * in [known] as a "down" project, so a stack stays listed (and can be started again) while the
     * user edits it. Best effort: any failure just means no extra entries.
     */
    private suspend fun scanDownStacks(known: Set<String>): List<ComposeLsEntry> = try {
        when (val base = expandRemotePath(host.composeBasePath.trimEnd('/'))) {
            is ContainerResult.Success -> {
                val names = COMPOSE_FILE_NAMES.joinToString(" -o ") { "-name '$it'" }
                val result = runner.run(
                    "find ${SshExecRunner.shQuote(base.value)} -mindepth 2 -maxdepth 2 -type f " +
                        "\\( $names \\) 2>/dev/null",
                    FILE_TIMEOUT_MS
                )
                result.stdout.lines().map { it.trim() }.filter { it.contains('/') }
                    .groupBy { it.substringBeforeLast('/').substringAfterLast('/') }
                    .filterKeys { it.isNotEmpty() && it !in known }
                    .map { (name, files) -> ComposeLsEntry(name, "down", listOf(files.sorted().first())) }
                    .sortedBy { it.name }
            }

            else -> emptyList()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("RemoteExecOps", "scanDownStacks failed: ${e.javaClass.simpleName}: ${e.message}")
        emptyList()
    }

    suspend fun composeUpByProject(name: String, configFile: String): ContainerResult<String> = composeLifecycleByProject(name, configFile, "up", "up -d")

    suspend fun composeDownByProject(name: String, configFile: String): ContainerResult<String> = composeLifecycleByProject(name, configFile, "down", "down")

    suspend fun composePullByProject(name: String, configFile: String): ContainerResult<String> = composeLifecycleByProject(name, configFile, "pull", "pull")

    suspend fun composeRestartByProject(name: String, configFile: String): ContainerResult<String> = composeLifecycleByProject(name, configFile, "restart", "restart")

    /**
     * Lifecycle verb for a discovered project. composemgr is used whenever it is installed and the
     * project has a single config file: it reads the project's own `.env` and compose file, so
     * compose derives the same project name it always did (a `name:` key or COMPOSE_PROJECT_NAME
     * included), and the project's directory need not carry its name. Only a project spread over
     * several config files, or a host without composemgr, runs compose with an explicit `-f`/`-p`.
     */
    private suspend fun composeLifecycleByProject(
        name: String,
        configFile: String,
        mgrVerb: String,
        composeArgs: String
    ): ContainerResult<String> {
        val singleFile = !configFile.contains(',')
        val dir = configFile.substringBefore(',').trim().substringBeforeLast('/', "")
        if (singleFile && dir.isNotEmpty() && composemgrBinary() != null) {
            return composeLifecycle(dir, mgrVerb, composeArgs)
        }
        return composeCommandByProject(name, configFile, composeArgs, showCommand = true)
    }

    suspend fun composePsByProject(name: String, configFile: String): ContainerResult<String> = composeCommandByProject(name, configFile, "ps --format json")

    /**
     * Follow `compose logs` for an untracked project, addressed by its
     * `-f <configfile> -p <name>` pair rather than a `cd` into a stack
     * directory — the discovery-only path a Room row was never created for.
     */
    fun composeLogsByProject(
        name: String,
        configFile: String,
        service: String? = null,
        tail: Int = 200
    ): Flow<String> = flow {
        val invocation = resolveInvocationOrNull() ?: return@flow
        val prefix = invocationPrefix(invocation)
        val expanded = when (val exp = expandRemotePath(configFile)) {
            is ContainerResult.Success -> exp.value
            else -> configFile
        }
        val svc = service?.let { " ${SshExecRunner.shQuote(it)}" }.orEmpty()
        val cmd = "$prefix -f ${SshExecRunner.shQuote(expanded)} -p ${SshExecRunner.shQuote(name)} " +
            "logs --tail $tail --follow$svc 2>&1"
        emitAll(runner.stream(cmd))
    }

    /** Run one compose subcommand inside the (expanded) stack directory. */
    private suspend fun composeCommand(
        stackDir: String,
        args: String,
        onOutput: ((String) -> Unit)? = null,
        showCommand: Boolean = false
    ): ContainerResult<String> {
        val invocation = when (val detected = detectComposeInvocation()) {
            is ContainerResult.Success -> detected.value
            is ContainerResult.PermissionDenied -> return detected
            is ContainerResult.NotFound -> return detected
            is ContainerResult.EngineNotInstalled -> return detected
            is ContainerResult.TransportUnavailable -> return detected
            is ContainerResult.Error -> return detected
        }
        val prefix = invocationPrefix(invocation)
        return withExpanded(stackDir) { real ->
            val cmd = "cd ${SshExecRunner.shQuote(real)} && $prefix $args"
            if (showCommand) onOutput?.invoke("\$ $cmd")
            val result = if (onOutput != null) {
                runner.runLive(cmd, COMPOSE_TIMEOUT_MS, onOutput)
            } else {
                runner.run(cmd, COMPOSE_TIMEOUT_MS)
            }
            if (!result.isSuccess) {
                return@withExpanded failureWithOutput(
                    strings.uiText(R.string.err_ct_compose_failed, args),
                    result,
                    cmd.takeIf { showCommand }
                )
            }
            // Compose writes human progress to stderr even on success; keep both streams.
            ContainerResult.Success(
                if (showCommand) commandOutput(cmd, result) else fullOutput(result)
            )
        }
    }

    /**
     * Run one compose subcommand against an untracked project via
     * `-f <configfile> -p <name>` instead of `cd`-ing into a stack directory.
     */
    private suspend fun composeCommandByProject(
        name: String,
        configFile: String,
        args: String,
        showCommand: Boolean = false
    ): ContainerResult<String> {
        val invocation = when (val detected = detectComposeInvocation()) {
            is ContainerResult.Success -> detected.value
            is ContainerResult.PermissionDenied -> return detected
            is ContainerResult.NotFound -> return detected
            is ContainerResult.EngineNotInstalled -> return detected
            is ContainerResult.TransportUnavailable -> return detected
            is ContainerResult.Error -> return detected
        }
        val prefix = invocationPrefix(invocation)
        return withExpanded(configFile) { real ->
            val cmd = "$prefix -f ${SshExecRunner.shQuote(real)} -p ${SshExecRunner.shQuote(name)} $args"
            val result = runner.run(cmd, COMPOSE_TIMEOUT_MS)
            if (!result.isSuccess) {
                if (showCommand) {
                    return@withExpanded failureWithOutput(strings.uiText(R.string.err_ct_compose_failed, args), result, cmd)
                }
                return@withExpanded DockerCliParsers.classifyFailure(
                    strings.uiText(R.string.err_ct_compose_failed, args),
                    result.stderr,
                    result.stdout,
                    engine
                )
            }
            ContainerResult.Success(
                if (showCommand) commandOutput(cmd, result) else result.stdout.ifEmpty { result.stderr }
            )
        }
    }

    /**
     * The compose command prefix for [invocation], carrying the engine's
     * endpoint environment so the plugin and the standalone binary both talk
     * to the same daemon the rest of the transport resolved.
     */
    private suspend fun invocationPrefix(invocation: ComposeInvocation): String {
        val env = cliContext.envPrefix()
        return when (invocation) {
            ComposeInvocation.PLUGIN -> "$env$dockerBin compose"
            ComposeInvocation.STANDALONE -> "$env$standaloneComposeBin"
        }
    }

    /**
     * [detectComposeInvocation] for the Flow builders. A capability refusal is
     * thrown into the stream so the collector sees the typed failure; any other
     * failure yields null and the caller completes the flow empty, as before.
     */
    private suspend fun resolveInvocationOrNull(): ComposeInvocation? {
        gate.require(EngineCapability.COMPOSE_STACKS)
        return (detectComposeInvocation() as? ContainerResult.Success)?.value
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /** Expand [path], then run [block] with the concrete remote path. */
    private suspend fun <T> withExpanded(
        path: String,
        block: suspend (String) -> ContainerResult<T>
    ): ContainerResult<T> {
        val expanded = when (val exp = expandRemotePath(path)) {
            is ContainerResult.Success -> exp.value
            is ContainerResult.PermissionDenied -> return exp
            is ContainerResult.NotFound -> return exp
            is ContainerResult.EngineNotInstalled -> return exp
            is ContainerResult.TransportUnavailable -> return exp
            is ContainerResult.Error -> return exp
        }
        return try {
            block(expanded)
        } catch (e: TransportUnavailableException) {
            ContainerResult.TransportUnavailable(e.message.orEmpty(), e.detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("RemoteExecOps", "withExpanded failed: ${e.javaClass.simpleName}: ${e.message}")
            ContainerResult.Error(strings.uiText(R.string.err_ct_remote_failed), e.message)
        }
    }
}
