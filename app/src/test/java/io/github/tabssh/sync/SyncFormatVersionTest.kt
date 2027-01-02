package io.github.tabssh.sync

import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.models.SyncMetadata
import io.github.tabssh.sync.models.requireCurrentSyncFormat
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import org.junit.Test

class SyncFormatVersionTest {

    @Test
    fun currentFormatIsAccepted() {
        requireCurrentSyncFormat(metadata(formatVersion = 1))
    }

    @Test
    fun previousFormatIsRejected() {
        for (version in listOf(0, 2, 3)) {
            assertFailsWith<IllegalArgumentException>("format version $version") {
                requireCurrentSyncFormat(metadata(formatVersion = version))
            }
        }
    }

    @Test
    fun missingFormatVersionIsRejectedDuringDeserialization() {
        val json = """{"deviceId":"id","deviceName":"name","deviceModel":"model","appVersion":"1","syncTimestamp":1,"syncVersion":1,"itemCounts":{}}"""
        assertFailsWith<kotlinx.serialization.SerializationException> {
            Json.decodeFromString<SyncMetadata>(json)
        }
    }

    private fun metadata(formatVersion: Int) = SyncMetadata(
        deviceId = "device-id",
        deviceName = "device",
        deviceModel = "model",
        appVersion = "1",
        syncTimestamp = 1L,
        syncVersion = 1L,
        formatVersion = formatVersion,
        itemCounts = SyncItemCounts()
    )
}
