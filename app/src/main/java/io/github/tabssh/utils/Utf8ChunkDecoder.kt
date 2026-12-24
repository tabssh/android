package io.github.tabssh.utils

/**
 * Incremental UTF-8 decoder for a byte stream read in arbitrary chunks.
 * Bytes forming an incomplete trailing sequence are carried into the next
 * [decode] call; genuinely malformed bytes become U+FFFD.
 */
class Utf8ChunkDecoder {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
    private var carry = ByteArray(0)

    /** Decode [count] bytes of [buf] plus any carried-over partial sequence. */
    fun decode(buf: ByteArray, count: Int): String {
        val input = java.nio.ByteBuffer.allocate(carry.size + count)
        input.put(carry)
        input.put(buf, 0, count)
        input.flip()
        val chars = java.nio.CharBuffer.allocate(input.remaining())
        decoder.decode(input, chars, false)
        carry = ByteArray(input.remaining()).also { input.get(it) }
        chars.flip()
        return chars.toString()
    }

    /** Flush a dangling partial sequence at end of stream as replacement output. */
    fun finish(): String {
        if (carry.isEmpty()) return ""
        val input = java.nio.ByteBuffer.wrap(carry)
        val chars = java.nio.CharBuffer.allocate(carry.size)
        decoder.decode(input, chars, true)
        decoder.flush(chars)
        carry = ByteArray(0)
        chars.flip()
        return chars.toString()
    }
}
