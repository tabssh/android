package io.github.tabssh.terminal.recording

import kotlin.test.assertEquals
import org.json.JSONObject
import org.junit.Test

class AsciinemaCastHeaderTest {

    @Test
    fun `JSON header serialization preserves 64-bit unix seconds`() {
        val timestamps = listOf(2_147_483_647L, 2_147_483_648L, 2_208_988_800L, 253_402_207_200L)

        timestamps.forEach { timestamp ->
            val json = JSONObject(encodeCastHeaderJson(120, 40, timestamp, "host"))
            assertEquals(timestamp, json.getLong("timestamp"))
        }
    }
}
