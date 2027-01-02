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

    /** True when sending [text] would press Enter between lines, so the user has to choose first. */
    fun runsLines(text: String, bracketed: Boolean): Boolean {
        if (bracketed) return false
        var start = 0
        var end = text.length
        while (start < end && (text[start] == '\r' || text[start] == '\n')) start++
        while (end > start && (text[end - 1] == '\r' || text[end - 1] == '\n')) end--
        for (index in start until end) {
            if (text[index] == '\r' || text[index] == '\n') return true
        }
        return false
    }

    /** [text] as a single line: every run of line breaks becomes one space. */
    fun joinLines(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && (text[start] == '\r' || text[start] == '\n')) start++
        while (end > start && (text[end - 1] == '\r' || text[end - 1] == '\n')) end--
        val result = StringBuilder(end - start)
        var inLineBreak = false
        for (index in start until end) {
            val char = text[index]
            if (char == '\r' || char == '\n') {
                if (!inLineBreak) result.append(' ')
                inLineBreak = true
            } else {
                result.append(char)
                inLineBreak = false
            }
        }
        return result.toString()
    }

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
