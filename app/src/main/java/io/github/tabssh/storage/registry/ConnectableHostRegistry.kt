package io.github.tabssh.storage.registry

import androidx.room.withTransaction
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.cloud.CloudProvider
import io.github.tabssh.cloud.CloudProviderType
import io.github.tabssh.cloud.OciCloudClient
import io.github.tabssh.cloud.newClient
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.CloudAccount
import io.github.tabssh.storage.database.entities.ConnectableHost
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.utils.logging.Logger
import org.json.JSONObject

/**
 * Pull/refresh helper that keeps the internal-only `connectable_hosts`
 * registry in sync with its sources — Hosts-tab [io.github.tabssh
 * .storage.database.entities.ConnectionProfile] rows, TelnetHost rows,
 * ContainerHost endpoints, and live Cloud Account
 * instances. Deliberately does NOT hook `ConnectionDao` insert/update/delete
 * call sites (too many, too easy to miss one) — instead callers (the Panes
 * member picker, and later the pane-launch path) call these functions
 * on-demand to re-pull fresh data before reading the registry.
 */
object ConnectableHostRegistry {
    private const val TAG = "ConnectableHostRegistry"

    /**
     * Reads every [io.github.tabssh.storage.database.entities.ConnectionProfile]
     * (ssh/telnet, mosh included via `moshMode`) and replaces all
     * `connection_profile`-sourced rows in the registry. Cheap full-table
     * read, always correct, zero missed-call-site risk.
     */
    suspend fun refreshConnectionProfiles(db: TabSSHDatabase) {
        val profiles = db.connectionDao().getAllConnectionsList()
        val hosts = profiles.map { profile ->
            ConnectableHost(
                id = profile.id,
                sourceType = ConnectableHost.SOURCE_CONNECTION_PROFILE,
                cloudAccountId = null,
                instanceId = null,
                name = profile.name,
                hostPreview = "${profile.username}@${profile.host}:${profile.port}",
                protocol = profile.protocol
            )
        }
        // Delete + insert in one transaction: as two separate calls a reader
        // racing this refresh (the host picker opening while refreshAll runs)
        // could observe the table after the delete and before the insert, and
        // render an empty list.
        db.withTransaction {
            db.connectableHostDao().deleteBySourceType(ConnectableHost.SOURCE_CONNECTION_PROFILE)
            db.connectableHostDao().insertAll(hosts)
        }
        Logger.d(TAG, "Refreshed ${hosts.size} connection-profile-backed connectable hosts")
    }

    /**
     * Reads every [io.github.tabssh.storage.database.entities.TelnetHost] and
     * replaces all `telnet_host`-sourced rows in the registry. Same cheap
     * full-table-read pattern as [refreshConnectionProfiles].
     */
    suspend fun refreshTelnetHosts(db: TabSSHDatabase) {
        val telnetHosts = db.telnetHostDao().getAllList()
        val hosts = telnetHosts.map { host ->
            ConnectableHost(
                id = host.id,
                sourceType = ConnectableHost.SOURCE_TELNET_HOST,
                cloudAccountId = null,
                instanceId = null,
                name = host.name,
                hostPreview = "${host.username}@${host.host}:${host.port}",
                protocol = "telnet"
            )
        }
        // Delete + insert in one transaction: as two separate calls a reader
        // racing this refresh (the host picker opening while refreshAll runs)
        // could observe the table after the delete and before the insert, and
        // render an empty list.
        db.withTransaction {
            db.connectableHostDao().deleteBySourceType(ConnectableHost.SOURCE_TELNET_HOST)
            db.connectableHostDao().insertAll(hosts)
        }
        Logger.d(TAG, "Refreshed ${hosts.size} telnet-host-backed connectable hosts")
    }

    /**
     * Reads every [io.github.tabssh.storage.database.entities.ContainerHost]
     * with a reachable SSH endpoint (a linked connection profile, a linked
     * live Cloud Account instance, or a custom host/user endpoint) and
     * replaces all `container_host`-sourced rows in the registry. Registry
     * id = `ContainerHost.ephemeralProfileId()` — the exact alias the
     * container feature already keys its ephemeral profiles and stored
     * credentials on. Hosts with none of the three (e.g. local-socket-only)
     * are skipped: there is no machine to SSH into.
     *
     * Callers must refresh cloud-instance rows first (see [refreshAll]'s
     * ordering) — a cloud-linked host's preview is read from those cached
     * rows instead of re-fetching from the provider a second time.
     */
    suspend fun refreshContainerHosts(db: TabSSHDatabase) {
        val containerHosts = db.containerHostDao().getAllList()
        val profilesById = db.connectionDao().getAllConnectionsList().associateBy { it.id }
        val cloudPreviewById = db.connectableHostDao().getAllList()
            .filter { it.sourceType == ConnectableHost.SOURCE_CLOUD_INSTANCE }
            .associate { it.id to it.hostPreview }
        val hosts = containerHosts.mapNotNull { host ->
            val preview = when {
                host.linksCloudInstance() ->
                    cloudPreviewById[host.linkedConnectionId] ?: return@mapNotNull null

                host.linkedConnectionId != null -> {
                    val linked = profilesById[host.linkedConnectionId] ?: return@mapNotNull null
                    "${linked.username}@${linked.host}:${linked.port}"
                }

                host.usesCustomEndpoint() ->
                    "${host.customUsername ?: "root"}@${host.customHost}:${host.customPort ?: 22}"

                else -> return@mapNotNull null
            }
            ConnectableHost(
                id = host.ephemeralProfileId(),
                sourceType = ConnectableHost.SOURCE_CONTAINER_HOST,
                cloudAccountId = null,
                instanceId = null,
                name = host.name,
                hostPreview = preview,
                protocol = "ssh"
            )
        }
        // Delete + insert in one transaction: as two separate calls a reader
        // racing this refresh (the host picker opening while refreshAll runs)
        // could observe the table after the delete and before the insert, and
        // render an empty list.
        db.withTransaction {
            db.connectableHostDao().deleteBySourceType(ConnectableHost.SOURCE_CONTAINER_HOST)
            db.connectableHostDao().insertAll(hosts)
        }
        Logger.d(TAG, "Refreshed ${hosts.size} container-host-backed connectable hosts")
    }

    /**
     * Mirrors the exact token + client pattern used by
     * `CloudAccountsFragment.refreshAccount()`: retrieves the stored bearer
     * token, resolves the provider client, fetches live instances, keeps
     * only instances with a non-null IP, and replaces this account's cached
     * registry rows. Network/auth failures are caught here so refreshing one
     * account never aborts refreshing the rest — same resilience posture as
     * `CloudAccountsFragment.refreshAccount`'s own try/catch.
     */
    suspend fun refreshCloudInstances(db: TabSSHDatabase, app: TabSSHApplication, cloudAccountId: String) {
        val account = db.cloudAccountDao().getById(cloudAccountId)
        if (account == null) {
            Logger.w(TAG, "refreshCloudInstances: no cloud account found for id=$cloudAccountId")
            return
        }
        try {
            val token = app.securePasswordManager.retrievePassword("cloud_token_${account.id}")
            if (token.isNullOrBlank()) {
                Logger.w(TAG, "refreshCloudInstances: no stored token for account=${account.name}")
                return
            }
            val providerType = CloudProviderType.fromTag(account.provider)
            if (providerType == null) {
                Logger.w(TAG, "refreshCloudInstances: unknown provider tag=${account.provider}")
                return
            }
            val client = providerType.newClient(app.uiTextResolver)
            val instances = try {
                client.fetchLiveInstances(token)
                    .filter { it.ip != null || it.privateIp != null }
            } finally {
                persistOciCloudPin(app, account, token, client)
            }
            val hosts = instances.map { instance ->
                val previewAddress = instance.ip ?: instance.privateIp ?: "?"
                ConnectableHost(
                    id = ConnectableHost.cloudInstanceId(account.id, instance.id),
                    sourceType = ConnectableHost.SOURCE_CLOUD_INSTANCE,
                    cloudAccountId = account.id,
                    instanceId = instance.id,
                    name = instance.name,
                    hostPreview = "$previewAddress (${instance.region ?: providerType.tag})",
                    protocol = "ssh"
                )
            }
            // Delete + insert in one transaction: as two separate calls a reader
            // racing this refresh (the host picker opening while refreshAll runs)
            // could observe the table after the delete and before the insert, and
            // render an empty list.
            db.withTransaction {
                db.connectableHostDao().deleteByCloudAccount(account.id)
                db.connectableHostDao().insertAll(hosts)
            }
            Logger.d(TAG, "Refreshed ${hosts.size} cloud-instance-backed connectable hosts for account=${account.name}")
        } catch (e: Exception) {
            Logger.e(TAG, "refreshCloudInstances failed for account=${account.name}", e)
        }
    }

    /**
     * Writes back a TLS pin captured during [refreshCloudInstances]'s fetch,
     * mirroring `CloudAccountsFragment.persistOciCloudPin`. Without this the
     * registry refresh built a throwaway client from the stale stored pin and
     * discarded every capture — a user who answered ACCEPT_AND_PIN on the
     * "cert changed" dialog got the identical dialog again on the very next
     * refresh, forever. Called from a `finally` so a partial-failure fetch
     * still persists a pin the user already confirmed. No-op for non-OCI
     * providers, a blank capture, or an unchanged pin.
     */
    private suspend fun persistOciCloudPin(
        app: TabSSHApplication,
        account: CloudAccount,
        currentToken: String,
        provider: CloudProvider
    ) {
        val ociClient = provider as? OciCloudClient ?: return
        val captured = ociClient.getCapturedCertSha256()?.takeIf { it.isNotBlank() } ?: return
        try {
            val tokenJson = JSONObject(currentToken)
            if (captured == tokenJson.optString("tls_pin").takeIf { it.isNotBlank() }) return
            app.securePasswordManager.storePassword(
                "cloud_token_${account.id}",
                tokenJson.put("tls_pin", captured).toString(),
                SecurePasswordManager.StorageLevel.ENCRYPTED
            )
            Logger.i(TAG, "OCI cloud account '${account.name}' TLS pin updated: $captured")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // This runs from a finally block, so a cancelled refresh reaches it
            // with the coroutine already cancelled. Swallowing the cancellation
            // here would break structured concurrency, matching what
            // CloudAccountsFragment and OciCloudClient already guard against.
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to persist OCI cloud pin for ${account.name}", e)
        }
    }

    /**
     * Convenience entry point for the picker-open call site — refreshes
     * connection-profile rows plus every enabled [io.github.tabssh.storage
     * .database.entities.CloudAccount]'s instances. Cloud instances refresh
     * before container hosts so a cloud-linked container host's preview
     * (read from the cached cloud rows) reflects the current instance data.
     */

    /** The database-only part of [refreshAll]: no provider API calls, so a picker can open at once. */
    suspend fun refreshLocal(db: TabSSHDatabase) {
        refreshConnectionProfiles(db)
        refreshTelnetHosts(db)
        refreshContainerHosts(db)
    }

    suspend fun refreshAll(db: TabSSHDatabase, app: TabSSHApplication) {
        refreshConnectionProfiles(db)
        refreshTelnetHosts(db)
        val enabledAccounts = db.cloudAccountDao().getAll().filter { it.enabled }
        for (account in enabledAccounts) {
            refreshCloudInstances(db, app, account.id)
        }
        refreshContainerHosts(db)
    }

    /**
     * Registry rows for a host picker, minus rows that merely duplicate another
     * row for the same machine: a container host linked to a saved connection
     * or cloud instance SSHes to that same machine, and a cloud instance whose
     * address (or name) is a saved connection's host is that connection. Listing
     * both shows one host twice; custom-endpoint container hosts stay. Ids in
     * [keepIds] (a saved selection such as an existing pane window or port
     * forward) are never dropped, so editing an older record keeps its value.
     */
    suspend fun pickerHosts(db: TabSSHDatabase, keepIds: Set<String> = emptySet()): List<ConnectableHost> {
        val all = db.connectableHostDao().getAllList()
        val connections = db.connectionDao().getAllConnectionsList()
        // Remembered for the labels built from this list, which badge a saved connection that absorbed a cloud instance.
        cloudBackedConnectionIds = cloudBackedConnectionIds(all, connections.map { it.id to it.host })
        return withoutSavedConnectionCloudDuplicates(
            hosts = withoutLinkedContainerDuplicates(
                hosts = all,
                containerHosts = db.containerHostDao().getAllList(),
                keepIds = keepIds
            ),
            connectionHosts = connections.map { it.host },
            keepIds = keepIds
        )
    }

    // Ids of saved connections that are also a cloud instance, as of the last pickerHosts call.
    @Volatile
    private var cloudBackedConnectionIds: Set<String> = emptySet()

    /** True when saved connection [id] was merged with a cloud instance in the last host picker list. */
    fun isAlsoCloud(id: String): Boolean = id in cloudBackedConnectionIds

    /**
     * The saved connections (id to host) that a cloud-instance row in [hosts] points at by address or name, i.e. the
     * connections that absorb that instance in a picker.
     */
    fun cloudBackedConnectionIds(hosts: List<ConnectableHost>, connections: List<Pair<String, String>>): Set<String> {
        val cloud = hosts.filter { it.sourceType == ConnectableHost.SOURCE_CLOUD_INSTANCE }
        if (cloud.isEmpty()) return emptySet()
        val keys = cloud.flatMap { listOf(hostKey(it.hostPreview.substringBefore(" (")), hostKey(it.name)) }.toHashSet()
        return connections.filter { (_, host) -> hostKey(host).let { it.isNotEmpty() && it in keys } }.mapTo(HashSet()) { it.first }
    }

    private fun hostKey(value: String): String {
        val v = value.trim().lowercase().trimEnd('.')
        return if (':' in v) io.github.tabssh.tracker.TrackerImportMerge.normalizeIpv6(v) ?: v else v
    }

    /**
     * Pure core of the cloud half of [pickerHosts]: a cloud-instance row is dropped when a saved connection
     * already points at that instance, i.e. its host is the instance's address (IPv6 in any written form) or
     * the instance's name. The saved connection stays, so the one machine is listed once.
     */
    fun withoutSavedConnectionCloudDuplicates(
        hosts: List<ConnectableHost>,
        connectionHosts: List<String>,
        keepIds: Set<String> = emptySet()
    ): List<ConnectableHost> {
        val saved = connectionHosts.mapNotNull { hostKey(it).takeIf { k -> k.isNotEmpty() } }.toHashSet()
        return hosts.filter { host ->
            host.sourceType != ConnectableHost.SOURCE_CLOUD_INSTANCE ||
                host.id in keepIds ||
                (hostKey(host.hostPreview.substringBefore(" (")) !in saved && hostKey(host.name) !in saved)
        }
    }

    /** Pure core of [pickerHosts]; see there for the rule. */
    fun withoutLinkedContainerDuplicates(
        hosts: List<ConnectableHost>,
        containerHosts: List<ContainerHost>,
        keepIds: Set<String> = emptySet()
    ): List<ConnectableHost> {
        val presentIds = hosts.mapTo(HashSet()) { it.id }
        val duplicateIds = containerHosts
            .filter { host -> host.linkedConnectionId?.let { it in presentIds } == true }
            .mapTo(HashSet()) { it.ephemeralProfileId() }
        return hosts.filter { host ->
            host.sourceType != ConnectableHost.SOURCE_CONTAINER_HOST ||
                host.id !in duplicateIds ||
                host.id in keepIds
        }
    }

    /**
     * Eager cascade for a deleted Hosts-tab connection: removes its
     * `connectable_hosts` row and strips its id out of every saved
     * [io.github.tabssh.storage.database.entities.PaneGroup]'s
     * `memberHostIds`. Deleting a pane group never deletes a connection, but
     * the reverse must stay accurate — a deleted connection must not linger
     * as a dangling pane-group member. Call this immediately after every
     * `ConnectionDao` delete (single, bulk, sync-tombstone, sync merge-loss,
     * dedup collapse) — the one exception is a full-table wipe ahead of a
     * backup "replace" restore, where `pane_groups` itself is wiped and
     * reimported atomically, so no dangling-reference window exists.
     */
    suspend fun removeConnectionProfile(db: TabSSHDatabase, connectionId: String) {
        db.connectableHostDao().deleteById(connectionId)
        stripMemberHostId(db, connectionId)
        Logger.d(TAG, "Removed connection-profile-backed connectable host id=$connectionId")
    }

    /**
     * Eager cascade for a deleted [io.github.tabssh.storage.database.entities
     * .TelnetHost]: removes its `connectable_hosts` row and strips its id out
     * of every saved PaneGroup's `memberHostIds`. Same call-site rule as
     * [removeConnectionProfile].
     */
    suspend fun removeTelnetHost(db: TabSSHDatabase, telnetHostId: String) {
        db.connectableHostDao().deleteById(telnetHostId)
        stripMemberHostId(db, telnetHostId)
        Logger.d(TAG, "Removed telnet-host-backed connectable host id=$telnetHostId")
    }

    /**
     * Eager cascade for a deleted [io.github.tabssh.storage.database.entities
     * .ContainerHost]: removes its `connectable_hosts` row and strips its id
     * out of every saved PaneGroup's `memberHostIds`. Same call-site rule as
     * [removeConnectionProfile]. Takes the ContainerHost's numeric row id.
     */
    suspend fun removeContainerHost(db: TabSSHDatabase, containerHostRowId: Long) {
        val registryId = io.github.tabssh.storage.database.entities.ContainerHost.ALIAS_PREFIX + containerHostRowId
        db.connectableHostDao().deleteById(registryId)
        stripMemberHostId(db, registryId)
        Logger.d(TAG, "Removed container-host-backed connectable host id=$registryId")
    }

    /**
     * Eager cascade for a deleted Cloud Account: removes every
     * `connectable_hosts` row sourced from that account and strips each of
     * their ids out of every saved [io.github.tabssh.storage.database
     * .entities.PaneGroup]'s `memberHostIds`. Same call-site rule as
     * [removeConnectionProfile].
     */
    suspend fun removeCloudAccount(db: TabSSHDatabase, cloudAccountId: String) {
        val staleIds = db.connectableHostDao().getAllList()
            .filter { it.sourceType == ConnectableHost.SOURCE_CLOUD_INSTANCE && it.cloudAccountId == cloudAccountId }
            .map { it.id }
        db.connectableHostDao().deleteByCloudAccount(cloudAccountId)
        for (id in staleIds) {
            stripMemberHostId(db, id)
        }
        Logger.d(TAG, "Removed ${staleIds.size} cloud-instance-backed connectable hosts for account=$cloudAccountId")
    }

    private suspend fun stripMemberHostId(db: TabSSHDatabase, hostId: String) {
        val allGroups = db.paneGroupDao().getAllList()
        val affectedGroups = allGroups.filter { group ->
            hostId in group.memberHostIds || group.windows.any { it.hostId == hostId }
        }
        for (group in affectedGroups) {
            // Strip every window referencing this host (a host may appear in
            // more than one window), plus the legacy flat list so
            // resolvedWindows() compat synthesis doesn't resurrect it.
            db.paneGroupDao().update(
                group.copy(
                    memberHostIds = group.memberHostIds - hostId,
                    windows = group.windows.filterNot { it.hostId == hostId }
                )
            )
        }
    }
}
