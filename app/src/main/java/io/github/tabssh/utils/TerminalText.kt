package io.github.tabssh.utils

/** Turns what a command printed to a terminal into the text the screen would have ended up showing. */
object TerminalText {

    // CSI sequences, OSC sequences (BEL or ST terminated), and stray ESCs.
    val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)?|\u001B")

    /**
     * Drops escape sequences, ends lines with LF, and keeps only the last redraw of a line that was
     * rewritten with carriage returns, as progress bars are.
     */
    fun plain(output: String): String {
        val lines = ANSI.replace(output, "").replace("\r\n", "\n").split('\n')
        return lines.joinToString("\n", transform = ::lastRedraw)
    }

    private fun lastRedraw(line: String): String = if ('\r' in line) line.split('\r').lastOrNull { it.isNotEmpty() }.orEmpty() else line
}
