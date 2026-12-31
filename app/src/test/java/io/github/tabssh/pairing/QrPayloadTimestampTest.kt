package io.github.tabssh.pairing

import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import org.junit.Test

class QrPayloadTimestampTest {

    private fun encodeUnsigned(majorType: Int, value: Long, output: ByteArrayOutputStream) {
        require(value >= 0)
        when {
            value < 24 -> output.write((majorType shl 5) or value.toInt())

            value <= 0xFF -> {
                output.write((majorType shl 5) or 24)
                output.write(value.toInt())
            }

            value <= 0xFFFF -> {
                output.write((majorType shl 5) or 25)
                output.write((value ushr 8).toInt())
                output.write(value.toInt())
            }

            value <= 0xFFFF_FFFFL -> {
                output.write((majorType shl 5) or 26)
                for (shift in 24 downTo 0 step 8) output.write((value ushr shift).toInt())
            }

            else -> {
                output.write((majorType shl 5) or 27)
                for (shift in 56 downTo 0 step 8) output.write((value ushr shift).toInt())
            }
        }
    }

    private fun encodeText(text: String, output: ByteArrayOutputStream) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        encodeUnsigned(3, bytes.size.toLong(), output)
        output.write(bytes)
    }

    private fun payload(expiresAt: Long): ByteArray = ByteArrayOutputStream().apply {
        encodeUnsigned(5, 5, this)
        encodeText("version", this)
        encodeUnsigned(0, 1, this)
        encodeText("expires_at", this)
        encodeUnsigned(0, expiresAt, this)
        encodeText("connections", this)
        write(0x80)
        encodeText("groups", this)
        write(0x80)
        encodeText("identities", this)
        write(0x80)
    }.toByteArray()

    @Test
    fun `CBOR expiry parsing preserves 64-bit unix seconds`() {
        val timestamps = listOf(2_147_483_647L, 2_147_483_648L, 2_208_988_800L, 253_402_207_200L)

        timestamps.forEach { timestamp ->
            assertEquals(timestamp, QrPayloadCodec.decodePayload(payload(timestamp)).expiresAt)
        }
    }
}
