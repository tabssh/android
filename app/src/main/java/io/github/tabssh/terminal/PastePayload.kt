package io.github.tabssh.terminal

/**
 * Builds the bytes a paste sends to the remote. A paste must never run a command: only the user
 * pressing Enter does. When the remote enabled bracketed paste (?2004) the text goes inside the
 * ESC[200~ ... ESC[201~ markers, where the line breaks are plain text. When it did not, a line
 * break would reach the shell as Enter, so every run of line breaks becomes one space instead.
 */
object PastePayload {

    private const val START = "\u001b[200~"
    private const val END = "\u001b[201~"
    private val LINE_BREAKS = Regex("[\r\n]+")

    fun build(text: String, bracketed: Boolean): String {
        // A pasted end marker would close the bracket early and let the rest run as typed input.
        // Repeated until nothing matches: removing one marker can join the halves of another around it.
        var safe = text
        do {
            val before = safe
            safe = safe.replace(START, "").replace(END, "")
        } while (safe != before)
        if (!bracketed) return safe.trim('\r', '\n').replace(LINE_BREAKS, " ")
        return START + safe.replace("\r\n", "\r").replace('\n', '\r') + END
    }
}
