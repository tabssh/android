package io.github.tabssh.network

import java.io.IOException
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Test

class BoundedResponseBodyTest {
    @Test
    fun `input stream read respects its limit across short reads`() {
        val source = object : InputStream() {
            private val bytes = "abcdef".toByteArray()
            private var position = 0

            override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xff else -1

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= bytes.size) return -1
                val count = minOf(2, length, bytes.size - position)
                bytes.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
        }
        assertEquals("abcd", source.readAtMost(4).toString(Charsets.UTF_8))
    }

    @Test
    fun `chunked responses cannot exceed the cap`() {
        val body = object : ResponseBody() {
            private val buffer = Buffer().writeUtf8("too long")
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source() = buffer
        }
        assertFailsWith<IOException> { body.readBoundedText(3) }
    }

    @Test
    fun `exact byte limit is accepted and charset is preserved`() {
        val body = byteArrayOf(0xE9.toByte()).toResponseBody("text/plain; charset=iso-8859-1".toMediaType())
        assertEquals("é", body.readBoundedText(1))
    }
}
