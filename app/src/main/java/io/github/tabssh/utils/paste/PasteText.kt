package io.github.tabssh.utils.paste

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What a paste is given when the user supplies no title, and how its text is tidied before upload. */
object PasteText {

    /** "TabSSH {version} {date}", the date written out in the reader's language and time zone. */
    fun defaultTitle(
        version: String,
        now: Date = Date(),
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault()
    ): String {
        val format = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.LONG, locale)
        format.timeZone = zone
        return "TabSSH $version ${format.format(now)}"
    }

    /**
     * [content] without leading or trailing empty lines and with every run of empty lines
     * reduced to one. Indentation and the text of each line are left as they are.
     */
    fun tidy(content: String): String {
        val kept = mutableListOf<String>()
        for (line in content.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if (line.isNotBlank()) {
                kept.add(line)
            } else if (kept.isNotEmpty() && kept.last().isNotEmpty()) {
                kept.add("")
            }
        }
        if (kept.lastOrNull()?.isEmpty() == true) kept.removeAt(kept.lastIndex)
        return kept.joinToString("\n")
    }
}
