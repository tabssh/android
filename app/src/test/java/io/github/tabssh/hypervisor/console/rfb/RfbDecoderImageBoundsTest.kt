package io.github.tabssh.hypervisor.console.rfb

import android.app.Application
import android.graphics.BitmapFactory
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Tight image states its own size, so it is not decoded when it is larger than its rectangle. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RfbDecoderImageBoundsTest {

    /** A greyscale PNG of [side] x [side] black pixels; java.awt is not on the Android test classpath. */
    private fun png(side: Int): ByteArray {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val body = type.toByteArray(Charsets.US_ASCII) + data
            val crc = CRC32().apply { update(body) }.value.toInt()
            return int(data.size) + body + int(crc)
        }
        // Every row is one filter byte followed by the pixels
        val raw = ByteArray((side + 1) * side)
        val deflater = Deflater().apply {
            setInput(raw)
            finish()
        }
        val packed = ByteArray(raw.size + 64)
        val length = deflater.deflate(packed)
        deflater.end()
        val header = int(side) + int(side) + byteArrayOf(8, 0, 0, 0, 0)
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        return signature + chunk("IHDR", header) + chunk("IDAT", packed.copyOf(length)) + chunk("IEND", ByteArray(0))
    }

    private fun int(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    @Test
    fun `an image larger than its rectangle is dropped and fully consumed`() {
        val image = png(8)
        check(image.size < 128)
        // The image itself is valid, so only its size can be the reason it is dropped
        assertEquals(8, BitmapFactory.decodeByteArray(image, 0, image.size)?.width)
        // Compression control 0xA0 is a PNG rectangle, followed by the one byte compact length
        val stream = DataInputStream(ByteArrayInputStream(byteArrayOf(0xA0.toByte(), image.size.toByte()) + image))
        val fb = IntArray(16) { 0x11 }

        RfbDecoder(PixelFormat.PREFERRED).decodeRect(stream, fb, 4, 4, 0, 0, 2, 2, RfbConstants.ENC_TIGHT)

        assertTrue(fb.all { it == 0x11 })
        assertEquals(0, stream.available())
    }
}
