package io.github.tabssh.cloud

import io.github.tabssh.storage.database.entities.CloudInstanceSnapshot
import io.github.tabssh.utils.logging.Logger
import org.json.JSONException
import org.json.JSONObject

/** Convert a provider response into per-device Room cache data. */
internal fun CloudInstanceState.toSnapshot(
    accountId: String,
    updatedAt: Long = System.currentTimeMillis(),
    position: Int = 0
): CloudInstanceSnapshot = CloudInstanceSnapshot(
    accountId = accountId,
    instanceId = id,
    name = name,
    publicIp = ip,
    privateIp = privateIp,
    status = status,
    rawStatus = rawStatus,
    region = region,
    metadataJson = JSONObject().apply { metadata.forEach { (key, value) -> put(key, value) } }.toString(),
    updatedAt = updatedAt,
    position = position
)

/** Rebuild the cloud model exclusively from persisted local state. */
internal fun CloudInstanceSnapshot.toCloudInstanceState(): CloudInstanceState {
    val metadata = try {
        val metadataObject = JSONObject(metadataJson)
        buildMap {
            val keys = metadataObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, metadataObject.optString(key))
            }
        }
    } catch (e: JSONException) {
        Logger.w("CloudInstanceCache", "Discarded malformed cached metadata for instance $instanceId", e)
        emptyMap()
    }
    return CloudInstanceState(
        id = instanceId,
        name = name,
        ip = publicIp,
        privateIp = privateIp,
        status = status,
        rawStatus = rawStatus,
        region = region,
        metadata = metadata
    )
}
