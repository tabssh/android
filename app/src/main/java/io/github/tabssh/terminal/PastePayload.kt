package io.github.tabssh.terminal

/**
 * Builds the bytes a paste sends to the remote. Pasted text arrives as it was copied. When the remote
 * enabled bracketed paste (?2004) it goes inside the ESC[200~ ... ESC[201~ markers, where line breaks
 * are plain text. When it did not, each line break reaches the remote as Enter, so a paste for which
 * [runsLines] is true is only built after the user has confirmed it (`PastePreviewDialog`).
 */
object PastePayload {

    private const val START = "\u001b[200~"
    private const val END = "\u001b[201~"
    private val LINE_BREAKS = Regex("[\r\n]+")

    /** True when sending [text] would press Enter between lines, so the user has to choose first. */
    fun runsLines(text: String, bracketed: Boolean): Boolean {
        if (bracketed) return false
        return text.trim('\r', '\n').any { it == '\r' || it == '\n' }
    }

    /** [text] as a single line: every run of line breaks becomes one space. */
    fun joinLines(text: String): String = text.trim('\r', '\n').replace(LINE_BREAKS, " ")

    fun build(text: String, bracketed: Boolean): String {
        // A pasted end marker would close the bracket early and let the rest run as typed input.
        // Repeated until nothing matches: removing one marker can join the halves of another around it.
        var safe = text
        do {
            val before = safe
            safe = safe.replace(START, "").replace(END, "")
        } while (safe != before)
        val sent = safe.replace("\r\n", "\r").replace('\n', '\r')
        if (bracketed) return START + sent + END
        // A single line never presses Enter, even when it was copied with its line break
        return if (runsLines(safe, bracketed = false)) sent else safe.trim('\r', '\n')
    }
}
