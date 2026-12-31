package io.github.tabssh.containers.transport

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.test.assertEquals
import org.junit.Test

class DockerApiTimestampTest {

    @Test
    fun `epoch seconds format and parse beyond signed 32-bit range`() {
        val expected = mapOf(
            2_147_483_647L to "2038-01-19 03:14:07 UTC",
            2_147_483_648L to "2038-01-19 03:14:08 UTC",
            2_208_988_800L to "2040-01-01 00:00:00 UTC",
            253_402_207_200L to "9999-12-30 22:00:00 UTC"
        )
        val parser = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }

        expected.forEach { (seconds, formatted) ->
            assertEquals(formatted, DockerApiParsers.formatEpochSeconds(seconds))
            assertEquals(seconds, parser.parse(formatted)?.time?.div(1000L))
        }
    }
}
