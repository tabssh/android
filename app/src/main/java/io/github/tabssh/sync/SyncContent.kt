package io.github.tabssh.sync

import io.github.tabssh.sync.models.SyncDataPackage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

/** True when both packages carry the same synced content; the metadata (who, when, which version) is not content. */
internal fun sameSyncContent(first: SyncDataPackage, second: SyncDataPackage): Boolean = contentOf(first) == contentOf(second)

// Defaults are written out: several are the current time, so omitting them would depend on when the rows are compared
private val everyField = Json { encodeDefaults = true }

private fun contentOf(payload: SyncDataPackage): JsonElement {
    val whole = everyField.encodeToJsonElement(payload) as JsonObject
    return unordered(JsonObject(whole - "metadata"))
}

/** Row order depends on the device that collected them, so every list is put in one order first. */
private fun unordered(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.toSortedMap().mapValues { unordered(it.value) })
    is JsonArray -> JsonArray(element.map { unordered(it) }.sortedBy { it.toString() })
    else -> element
}
