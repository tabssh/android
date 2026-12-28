package io.github.tabssh.sync.merge

import io.github.tabssh.storage.database.entities.SyncTombstone
import io.github.tabssh.sync.models.Conflict
import io.github.tabssh.sync.models.ConflictType
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.models.SyncMetadata
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** One user-authored collection carried by the V3 sync package. */
internal data class SyncEntityDescriptor(
    val entityType: String,
    val packageField: String,
    val scope: String,
    val keyFields: List<String> = listOf("id"),
    val objectMap: Boolean = false,
    val nestedMap: Boolean = false
)

/** Canonical row comparison for every user-authored sync collection. */
internal object SyncEntityThreeWayMerge {
    private val json = Json { encodeDefaults = true }

    val descriptors = listOf(
        SyncEntityDescriptor("connection", "connections", "connections"),
        SyncEntityDescriptor("key", "keys", "keys", listOf("keyId")),
        SyncEntityDescriptor("theme", "themes", "themes", listOf("themeId")),
        SyncEntityDescriptor("host_key", "hostKeys", "host_keys"),
        SyncEntityDescriptor("workspace", "workspaces", "workspaces"),
        SyncEntityDescriptor("snippet", "snippets", "snippets"),
        SyncEntityDescriptor("identity", "identities", "identities"),
        SyncEntityDescriptor("group", "groups", "groups"),
        SyncEntityDescriptor("hypervisor", "hypervisors", "hypervisors", listOf("name", "type")),
        SyncEntityDescriptor("certificate", "certificates", "certificates"),
        SyncEntityDescriptor("macro", "macros", "macros"),
        SyncEntityDescriptor("monitor_slot", "monitorSlots", "monitor_slots"),
        SyncEntityDescriptor("hypervisor_account", "hypervisorAccounts", "hypervisor_accounts", listOf("name", "authType", "username")),
        SyncEntityDescriptor("vnc_host", "vncHosts", "vnc_hosts"),
        SyncEntityDescriptor("vnc_identity", "vncIdentities", "vnc_identities"),
        SyncEntityDescriptor("cloud_account", "cloudAccounts", "cloud_accounts"),
        SyncEntityDescriptor("preference", "preferences", "settings", objectMap = true),
        SyncEntityDescriptor("dashboard", "dashboardConfig", "dashboard", objectMap = true),
        SyncEntityDescriptor("named_preference", "namedPreferenceFiles", "settings", objectMap = true, nestedMap = true),
        SyncEntityDescriptor("port_forward", "portForwards", "port_forwards"),
        SyncEntityDescriptor("network_route", "networkRoutes", "network_routes"),
        SyncEntityDescriptor("container_host", "containerHosts", "containers", listOf("name", "linkedConnectionId", "customHost")),
        SyncEntityDescriptor("registry_credential", "registryCredentials", "containers", listOf("registryHost", "username")),
        SyncEntityDescriptor("compose_stack", "composeStacks", "containers", listOf("containerHostId", "name")),
        SyncEntityDescriptor("single_container_config", "singleContainerConfigs", "containers", listOf("containerHostId", "name")),
        SyncEntityDescriptor("container_auto_update_policy", "containerAutoUpdatePolicies", "containers", listOf("containerHostId", "containerNameOrStackName", "scope")),
        SyncEntityDescriptor("pane_group", "paneGroups", "pane_groups"),
        SyncEntityDescriptor("telnet_host", "telnetHosts", "telnet_hosts"),
        SyncEntityDescriptor("domain", "domains", "domains"),
        SyncEntityDescriptor("vps_host", "vpsHosts", "vps_hosts")
    )

    data class Plan(
        val remoteRowsToApply: Map<String, Set<String>>,
        val conflicts: List<Conflict>,
        val remoteIdRemaps: Map<String, Map<String, String>>
    )

    fun rows(pkg: SyncDataPackage): Map<String, Map<String, JsonElement>> {
        val root = json.encodeToJsonElement(SyncDataPackage.serializer(), pkg) as JsonObject
        return descriptors.associate { descriptor ->
            descriptor.entityType to rowsFor(root[descriptor.packageField], descriptor)
        }
    }

    fun snapshotRows(pkg: SyncDataPackage): Map<String, Map<String, String>> = rows(pkg).mapValues { (_, rows) -> rows.mapValues { (_, value) -> canonical(value) } }

    fun plan(
        baseRows: Map<String, Map<String, String>>,
        baseEnabledScopes: Set<String>,
        local: SyncDataPackage,
        remote: SyncDataPackage,
        enabledScopes: Set<String>
    ): Plan {
        val localRows = rows(local)
        val remoteRows = rows(remote).toMutableMap()
        val groupIdRemap = groupIdRemap(localRows["group"].orEmpty(), remoteRows["group"].orEmpty())
        remoteRows["group"] = remoteRows["group"].orEmpty().map { (id, row) ->
            val localId = groupIdRemap[id] ?: id
            val obj = row as? JsonObject
            localId to if (obj != null && localId != id) {
                JsonObject(obj + ("id" to JsonPrimitive(localId)))
            } else {
                row
            }
        }.toMap()
        remoteRows["connection"] = remoteRows["connection"].orEmpty().mapValues { (_, row) ->
            val obj = row as? JsonObject ?: return@mapValues row
            val groupId = (obj["groupId"] as? JsonPrimitive)?.content
            if (groupId != null && groupId in groupIdRemap) {
                JsonObject(obj + ("groupId" to JsonPrimitive(groupIdRemap.getValue(groupId))))
            } else {
                row
            }
        }
        val remoteApply = linkedMapOf<String, Set<String>>()
        val conflicts = mutableListOf<Conflict>()
        for (descriptor in descriptors) {
            if (descriptor.scope !in enabledScopes) continue
            val base = if (descriptor.scope in baseEnabledScopes) {
                baseRows[descriptor.entityType].orEmpty()
                    .mapValues { (_, raw) -> json.parseToJsonElement(raw) }
            } else {
                emptyMap()
            }
            val localType = localRows[descriptor.entityType].orEmpty()
            val remoteType = remoteRows[descriptor.entityType].orEmpty()
            val localDeletes = tombstones(local, descriptor.entityType)
            val remoteDeletes = tombstones(remote, descriptor.entityType).map { id ->
                if (descriptor.entityType == "group") groupIdRemap[id] ?: id else id
            }.toSet()
            val keys = base.keys + localType.keys + remoteType.keys + localDeletes + remoteDeletes
            val applyIds = linkedSetOf<String>()
            for (id in keys) {
                val b = base[id]
                val l = localType[id]
                val r = remoteType[id]
                val localDeleted = l == null && id in localDeletes
                val remoteDeleted = r == null && id in remoteDeletes
                val localKnown = l != null || localDeleted
                val remoteKnown = r != null || remoteDeleted
                val localChanged = when {
                    b == null -> localKnown
                    !localKnown -> false
                    else -> localDeleted || !same(b, l)
                }
                val remoteChanged = when {
                    b == null -> remoteKnown
                    !remoteKnown -> false
                    else -> remoteDeleted || !same(b, r)
                }
                if (!remoteChanged) continue
                if (!localChanged) {
                    if (!remoteDeleted && r != null) applyIds += id
                    continue
                }
                val sameChange = localDeleted == remoteDeleted && (localDeleted || same(l, r))
                if (sameChange) continue
                conflicts += Conflict(
                    entityType = descriptor.entityType,
                    entityId = id,
                    conflictType = if (b == null) ConflictType.CREATED_DUPLICATE else ConflictType.FIELD_MODIFIED_BOTH_SIDES,
                    localValue = l,
                    remoteValue = r,
                    baseValue = b,
                    baseEntity = b,
                    localEntity = l,
                    remoteEntity = r,
                    localTimestamp = timestamp(l),
                    remoteTimestamp = timestamp(r),
                    description = "${descriptor.entityType} changed on both devices"
                )
            }
            remoteApply[descriptor.entityType] = applyIds
        }
        return Plan(remoteApply, conflicts, mapOf("group" to groupIdRemap))
    }

    fun filterRemote(remote: SyncDataPackage, plan: Plan, enabledScopes: Set<String>): SyncDataPackage {
        val root = json.encodeToJsonElement(SyncDataPackage.serializer(), remote) as JsonObject
        val filtered = root.toMutableMap()
        for (descriptor in descriptors) {
            val value = root[descriptor.packageField] ?: continue
            val ids = if (descriptor.scope in enabledScopes) {
                val inverse = plan.remoteIdRemaps[descriptor.entityType].orEmpty().entries
                    .associate { (remoteId, localId) -> localId to remoteId }
                plan.remoteRowsToApply[descriptor.entityType].orEmpty().map { inverse[it] ?: it }.toSet()
            } else {
                emptySet()
            }
            filtered[descriptor.packageField] = filterRows(value, descriptor, ids)
        }
        val conflicted = plan.conflicts.map { conflict ->
            val inverse = plan.remoteIdRemaps[conflict.entityType].orEmpty().entries
                .associate { (remoteId, localId) -> localId to remoteId }
            conflict.entityType to (inverse[conflict.entityId] ?: conflict.entityId)
        }.toSet()
        val allowedTombstones = descriptors.filter { it.scope in enabledScopes }
            .map { it.entityType }.toSet() + "secret"
        filtered["tombstones"] = JsonArray(
            remote.tombstones.filter { tombstone ->
                tombstone.entityType in allowedTombstones && (tombstone.entityType to tombstone.entityKey) !in conflicted
            }.map { json.encodeToJsonElement(SyncTombstone.serializer(), it) }
        )
        return json.decodeFromJsonElement(SyncDataPackage.serializer(), JsonObject(filtered))
    }

    fun singleRemoteRow(remote: SyncDataPackage, conflict: Conflict): SyncDataPackage {
        val target = descriptors.single { it.entityType == conflict.entityType }
        val root = json.encodeToJsonElement(SyncDataPackage.serializer(), remote) as JsonObject
        val filtered = root.toMutableMap()
        for (descriptor in descriptors) {
            val value = root[descriptor.packageField] ?: continue
            val ids = if (descriptor == target && conflict.remoteEntity != null) setOf(conflict.entityId) else emptySet()
            filtered[descriptor.packageField] = filterRows(value, descriptor, ids)
        }
        return json.decodeFromJsonElement(SyncDataPackage.serializer(), JsonObject(filtered))
    }

    fun packageForResolution(
        conflict: Conflict,
        metadata: SyncMetadata,
        tombstone: SyncTombstone? = null
    ): SyncDataPackage {
        val descriptor = descriptors.single { it.entityType == conflict.entityType }
        val target = when {
            conflict.remoteEntity == null -> when {
                descriptor.nestedMap -> {
                    val parts = conflict.entityId.split('/', limit = 2)
                    require(parts.size == 2) { "Invalid nested sync entity id" }
                    JsonObject(mapOf(parts[0] to JsonObject(emptyMap())))
                }

                descriptor.objectMap -> JsonObject(emptyMap())

                else -> JsonArray(emptyList())
            }

            descriptor.nestedMap -> {
                val parts = conflict.entityId.split('/', limit = 2)
                require(parts.size == 2) { "Invalid nested sync entity id" }
                JsonObject(mapOf(parts[0] to JsonObject(mapOf(parts[1] to conflict.remoteEntity as JsonElement))))
            }

            descriptor.objectMap -> JsonObject(mapOf(conflict.entityId to conflict.remoteEntity as JsonElement))

            else -> JsonArray(listOf(conflict.remoteEntity as JsonElement))
        }
        val root = mutableMapOf<String, JsonElement>(
            "metadata" to json.encodeToJsonElement(SyncMetadata.serializer(), metadata),
            descriptor.packageField to target
        )
        if (tombstone != null) {
            root["tombstones"] = JsonArray(listOf(json.encodeToJsonElement(SyncTombstone.serializer(), tombstone)))
        }
        return json.decodeFromJsonElement(SyncDataPackage.serializer(), JsonObject(root))
    }

    private fun rowsFor(value: JsonElement?, descriptor: SyncEntityDescriptor): Map<String, JsonElement> {
        if (descriptor.objectMap) {
            val obj = value as? JsonObject ?: return emptyMap()
            if (!descriptor.nestedMap) return obj
            return buildMap {
                for ((file, entries) in obj) {
                    val nested = entries as? JsonObject ?: continue
                    for ((name, row) in nested) put("$file/$name", row)
                }
            }
        }
        val array = value as? JsonArray ?: return emptyMap()
        return buildMap { for (row in array) put(rowKey(row, descriptor), row) }
    }

    private fun groupIdRemap(
        local: Map<String, JsonElement>,
        remote: Map<String, JsonElement>
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        repeat(remote.size) {
            var changed = false
            for ((remoteId, remoteElement) in remote) {
                if (remoteId in result) continue
                val remoteRow = remoteElement as? JsonObject ?: continue
                val name = (remoteRow["name"] as? JsonPrimitive)?.content ?: continue
                val parent = (remoteRow["parentId"] as? JsonPrimitive)?.content?.let { result[it] ?: it }
                val naturalMatches = local.values.filter { candidate ->
                    val row = candidate as? JsonObject ?: return@filter false
                    (row["name"] as? JsonPrimitive)?.content == name &&
                        (row["parentId"] as? JsonPrimitive)?.content == parent
                }
                var match = naturalMatches.singleOrNull() as? JsonObject
                if (match == null) {
                    val createdAt = (remoteRow["createdAt"] as? JsonPrimitive)?.content ?: continue
                    val groupType = (remoteRow["groupType"] as? JsonPrimitive)?.content
                    val remoteCreationMatches = remote.values.count { candidate ->
                        val row = candidate as? JsonObject ?: return@count false
                        (row["createdAt"] as? JsonPrimitive)?.content == createdAt &&
                            (row["groupType"] as? JsonPrimitive)?.content == groupType
                    }
                    if (remoteCreationMatches == 1) {
                        match = local.values.singleOrNull { candidate ->
                            val row = candidate as? JsonObject ?: return@singleOrNull false
                            (row["createdAt"] as? JsonPrimitive)?.content == createdAt &&
                                (row["groupType"] as? JsonPrimitive)?.content == groupType
                        } as? JsonObject
                    }
                }
                val matchedGroup = match ?: continue
                val localId = (matchedGroup["id"] as? JsonPrimitive)?.content ?: continue
                result[remoteId] = localId
                changed = true
            }
            if (!changed) return result
        }
        return result
    }

    private fun filterRows(value: JsonElement, descriptor: SyncEntityDescriptor, ids: Set<String>): JsonElement {
        if (descriptor.objectMap) {
            val obj = value as? JsonObject ?: return JsonObject(emptyMap())
            if (!descriptor.nestedMap) return JsonObject(obj.filterKeys { it in ids })
            val result = linkedMapOf<String, JsonElement>()
            for ((file, entries) in obj) {
                val nested = entries as? JsonObject ?: continue
                val kept = nested.filterKeys { "$file/$it" in ids }
                if (kept.isNotEmpty()) result[file] = JsonObject(kept)
            }
            return JsonObject(result)
        }
        val array = value as? JsonArray ?: return JsonArray(emptyList())
        return JsonArray(array.filter { rowKey(it, descriptor) in ids })
    }

    private fun rowKey(row: JsonElement, descriptor: SyncEntityDescriptor): String {
        val obj = row as? JsonObject ?: return ""
        return descriptor.keyFields.joinToString("|") { field ->
            val value = obj[field]
            when (value) {
                null, JsonNull -> ""
                is JsonPrimitive -> value.content
                else -> canonical(value)
            }
        }
    }

    private fun tombstones(pkg: SyncDataPackage, entityType: String): Set<String> = pkg.tombstones.filter { it.entityType == entityType }.map { it.entityKey }.toSet()

    private fun same(left: JsonElement?, right: JsonElement?): Boolean = left != null && right != null && canonical(left) == canonical(right)

    private fun canonical(element: JsonElement?): String = when (element) {
        null -> "null"

        is JsonObject -> element.entries.sortedBy { it.key }
            .joinToString(prefix = "{", postfix = "}") { "${JsonPrimitive(it.key)}:${canonical(it.value)}" }

        is JsonArray -> element.joinToString(prefix = "[", postfix = "]") { canonical(it) }

        else -> element.toString()
    }

    private fun timestamp(row: JsonElement?): Long = ((row as? JsonObject)?.get("modifiedAt") as? JsonPrimitive)
        ?.content?.toLongOrNull() ?: 0L
}
