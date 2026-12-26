package io.github.tabssh.ssh.connection

import android.util.Base64

/**
 * Visual form of a `SHA256:` host key fingerprint, shared with the desktop and web siblings (IDEA.md
 * "Must be compatible with"): the first 72 bits of the digest, 6 bits per emoji, most significant bit
 * first, indexing the 64-emoji table of the Matrix specification's SAS verification.
 */
object EmojiFingerprint {
    private const val PREFIX = "SHA256:"
    private const val DIGEST_BYTES = 32
    private const val EMOJI_COUNT = 12
    private const val PER_ROW = 6

    private val TABLE = listOf(
        "🐶", "🐱", "🦁", "🐎", "🦄", "🐷", "🐘", "🐰",
        "🐼", "🐓", "🐧", "🐢", "🐟", "🐙", "🦋", "🌷",
        "🌳", "🌵", "🍄", "🌏", "🌙", "☁\uFE0F", "🔥", "🍌",
        "🍎", "🍓", "🌽", "🍕", "🎂", "❤\uFE0F", "😀", "🤖",
        "🎩", "👓", "🔧", "🎅", "👍", "☂\uFE0F", "⌛", "⏰",
        "🎁", "💡", "📕", "✏\uFE0F", "📎", "✂\uFE0F", "🔒", "🔑",
        "🔨", "☎\uFE0F", "🏁", "🚂", "🚲", "✈\uFE0F", "🚀", "🏆",
        "⚽", "🎸", "🎺", "🔔", "⚓", "🎧", "📁", "📌"
    )

    /** Two rows of six emoji, or null when [fingerprint] is not a SHA-256 fingerprint. */
    fun of(fingerprint: String): List<String>? {
        if (!fingerprint.startsWith(PREFIX)) return null
        val digest = try {
            Base64.decode(fingerprint.removePrefix(PREFIX), Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (digest.size != DIGEST_BYTES) return null
        val emoji = (0 until EMOJI_COUNT).map { index ->
            var value = 0
            for (bit in index * 6 until index * 6 + 6) {
                value = (value shl 1) or (digest[bit / 8].toInt() shr (7 - bit % 8) and 1)
            }
            TABLE[value]
        }
        return emoji.chunked(PER_ROW) { it.joinToString(" ") }
    }

    /** [fingerprint] with its emoji rows on the lines below, each starting with [indent]. */
    fun append(fingerprint: String, indent: String = ""): String {
        val lines = listOf(fingerprint) + of(fingerprint).orEmpty()
        return lines.joinToString("\n$indent")
    }
}
