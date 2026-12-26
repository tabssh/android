package io.github.tabssh.ssh.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The vectors are the contract with desktop and web; a change here breaks cross-device comparison. */
@RunWith(RobolectricTestRunner::class)
class EmojiFingerprintTest {
    private val tabssh = "SHA256:D9DgsFlCxiUxBoGfmJ5bE4cTTZJkTX/V9shupbVvFUM"
    private val empty = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"

    @Test
    fun knownDigestsMapToTheSharedEmojiRows() {
        assertEquals(listOf("🐎 🎧 🐎 🎩 📎 🐷", "☂️ 🦁 ☎️ 🔧 🌙 ☎️"), EmojiFingerprint.of(tabssh))
        assertEquals(listOf("⚽ 🔔 🐎 🦄 🌳 💡", "🎅 ⚓ 🐰 🐱 🍄 🌽"), EmojiFingerprint.of(empty))
    }

    @Test
    fun appendPutsEachRowOnItsOwnIndentedLine() {
        assertEquals("$tabssh\n  🐎 🎧 🐎 🎩 📎 🐷\n  ☂️ 🦁 ☎️ 🔧 🌙 ☎️", EmojiFingerprint.append(tabssh, "  "))
    }

    @Test
    fun otherTextGetsNoEmoji() {
        assertNull(EmojiFingerprint.of("UNKNOWN"))
        assertNull(EmojiFingerprint.of("SHA256:not base64!"))
        assertNull(EmojiFingerprint.of("SHA256:YWJj"))
        assertEquals("UNKNOWN", EmojiFingerprint.append("UNKNOWN", "  "))
    }
}
