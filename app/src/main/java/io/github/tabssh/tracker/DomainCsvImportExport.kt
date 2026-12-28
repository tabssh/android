package io.github.tabssh.tracker

import io.github.tabssh.storage.database.entities.Domain
import io.github.tabssh.utils.logging.Logger
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Hand-rolled CSV import/export for the Domain Tracker. **Export** always
 * writes the NameCheap "Domain List" shape (`~/Documents/Domain_List.csv`):
 *
 * ```
 * Domain Name,Domain privacy protection status,Domain status at NC,Domain auto-renew status,Domain expiration date
 * amd64.us,OFF,Active,ON,Dec 16 2026
 * ```
 *
 * **Import** is header-driven rather than tied to one registrar's exact
 * column order, so a domain-list export from NameCheap, GoDaddy, Porkbun,
 * or another registrar can all be dropped in as-is: the header row is
 * matched case-insensitively against a synonym list per field (see
 * [COLUMN_SYNONYMS]) and the expiration date is tried against a list of
 * common registrar date formats (see [DATE_FORMATS]) rather than one fixed
 * pattern. A CSV with no recognized header row at all falls back to the
 * original fixed 5-column NameCheap order for backward compatibility. A
 * shorter 4-column shape with no privacy-protection column at all —
 * `Domain Name,Domain status,Domain auto-renew status,Domain expiration
 * date` — is also recognized via the same header matching; when that
 * column is absent (or present but blank), [Domain.privacyProtection]
 * defaults to "N/A" rather than an empty string. No external CSV library is
 * used — mirrors the character-by-character quoted-field handling in
 * [io.github.tabssh.ssh.config.BulkImportParser].
 */
object DomainCsvImportExport {

    private const val TAG = "DomainCsvImportExport"

    const val HEADER = "Domain Name,Domain privacy protection status,Domain status at NC,Domain auto-renew status,Domain expiration date"

    /** Header of the optional sixth column, written only when some domain is linked to a host. */
    const val LINKED_HOST_HEADER = "Linked host"

    // Cell text for a domain deliberately linked to no host; a blank cell means automatic.
    private const val LINKED_HOST_NONE = "none"

    // Registrar exports without a privacy-protection column (e.g. the
    // shorter "Domain Name,Domain status,Domain auto-renew status,Domain
    // expiration date" shape) leave the field genuinely unknown rather than
    // "off" — record that as "N/A" instead of an empty string so the UI
    // doesn't render a blank value next to the other columns.
    private const val PRIVACY_UNSET = "N/A"

    // Registrar CSV exports don't share a column order or exact header text
    // (verified against NameCheap's own docs; GoDaddy and Porkbun don't
    // publish an exact header schema), so each logical field is matched
    // against every synonym below, case-insensitively, with whitespace/
    // punctuation ignored (see normalizeHeader()).
    // Synonyms are run through normalizeHeader() below so punctuation like
    // the hyphen in "auto-renew" doesn't have to match a header's hyphen
    // exactly — both sides collapse to the same letters-and-spaces form.
    private val COLUMN_SYNONYMS: Map<String, List<String>> = mapOf(
        "domainName" to listOf("domain name", "domain", "domainname", "name"),
        "privacyProtection" to listOf(
            "domain privacy protection status",
            "privacy protection",
            "privacy",
            "whois privacy",
            "id protection",
            "domain privacy"
        ),
        "statusAtRegistrar" to listOf(
            "domain status at nc",
            "status",
            "domain status",
            "locked",
            "domain lock status"
        ),
        "autoRenew" to listOf(
            "domain auto-renew status",
            "auto renew",
            "auto-renew",
            "autorenew",
            "renewal",
            "renew"
        ),
        "expirationDate" to listOf(
            "domain expiration date",
            "expiration date",
            "expiry date",
            "expires",
            "expiration",
            "exp date",
            "renewal date",
            "valid until"
        ),
        "linkedHost" to listOf("linked host", "ssh host", "host")
    ).mapValues { (_, synonyms) -> synonyms.map { normalizeHeader(it) } }

    // Tried in order against each expiration-date cell — NameCheap uses
    // "MMM dd yyyy" ("Dec 16 2026"); GoDaddy- and Porkbun-style exports
    // commonly use a slash or ISO date instead. All parsed/formatted in
    // UTC so a date string never shifts by a day across timezones.
    private val DATE_FORMATS: List<ThreadLocal<SimpleDateFormat>> = listOf(
        "MMM dd yyyy",
        "MM/dd/yyyy",
        "M/d/yyyy",
        "yyyy-MM-dd",
        "MMM d, yyyy",
        "MMMM d, yyyy"
    ).map { pattern ->
        ThreadLocal.withInitial {
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = false
            }
        }
    }

    private val DATE_FORMAT: ThreadLocal<SimpleDateFormat> get() = DATE_FORMATS[0]

    // Single accessor for the per-thread SimpleDateFormat idiom used by
    // every ThreadLocal field above — ThreadLocal.withInitial() guarantees
    // get() is never null; checkNotNull states that invariant without a
    // force-unwrap (mirrors the same pattern in VpsMarkdownImportExport).
    private fun ThreadLocal<SimpleDateFormat>.format(): SimpleDateFormat = checkNotNull(get()) { "ThreadLocal SimpleDateFormat initializer returned null" }

    /**
     * [hostRefs] holds each domain's raw "Linked host" cell by lowercase domain name (blank cells are absent):
     * a host address or connection name, or "none". It cannot be turned into a connection id without the saved
     * connections, so [applyHostRefs] does that.
     */
    data class ParseResult(
        val domains: List<Domain>,
        val warnings: List<String>,
        val hostRefs: Map<String, String> = emptyMap()
    )

    /** Lowercased, whitespace/punctuation-collapsed header text for synonym matching. */
    private fun normalizeHeader(value: String): String = value.trim().lowercase(Locale.US).replace(Regex("""[^a-z]+"""), " ").trim().replace(Regex("""\s+"""), " ")

    /** Best-effort expiration date parse tried against every recognized registrar date format. */
    private fun parseExpirationDate(text: String): Long? {
        if (text.isBlank()) return null
        for (fmt in DATE_FORMATS) {
            try {
                val parsed = fmt.format().parse(text)
                if (parsed != null) return parsed.time
            } catch (_: ParseException) {
                // Try the next format.
            }
        }
        return null
    }

    /**
     * Parse CSV text into [Domain] rows. New UUIDs are minted for every row
     * (import is a merge/replace-by-name operation the caller decides on,
     * not an id-preserving round-trip) and `reminderDaysBefore` defaults to
     * the entity default of 7.
     */
    fun parse(text: String): ParseResult {
        val warnings = mutableListOf<String>()
        val domains = mutableListOf<Domain>()
        val hostRefs = HashMap<String, String>()
        val now = System.currentTimeMillis()

        val records = scanCsvRecords(text)
        if (records.isEmpty()) return ParseResult(emptyList(), warnings)

        val headerFields = records[0].fields.map { normalizeHeader(it) }
        val columnIndex: Map<String, Int> = COLUMN_SYNONYMS.mapNotNull { (field, synonyms) ->
            val idx = headerFields.indexOfFirst { it in synonyms }
            if (idx >= 0) field to idx else null
        }.toMap()

        // A recognized header needs at minimum a domain-name column — any
        // other combination of matched/unmatched columns still works
        // (missing fields just import as blank/null), but with none matched
        // at all this isn't a header row, so fall back to the original
        // fixed NameCheap 5-column order for backward compatibility.
        val hasRecognizedHeader = columnIndex.containsKey("domainName")
        val startIndex = if (hasRecognizedHeader) 1 else 0

        for ((idx, record) in records.withIndex()) {
            if (idx < startIndex) continue
            val fields = record.fields

            val domainName: String
            val privacy: String
            val status: String
            val autoRenew: String
            val expirationText: String
            if (hasRecognizedHeader) {
                fun field(name: String): String = columnIndex[name]?.let { fields.getOrNull(it)?.trim() }.orEmpty()
                domainName = field("domainName")
                privacy = field("privacyProtection")
                status = field("statusAtRegistrar")
                autoRenew = field("autoRenew")
                expirationText = field("expirationDate")
                field("linkedHost").takeIf { it.isNotBlank() }?.let { hostRefs[domainName.lowercase()] = it }
            } else {
                if (fields.size < 5) {
                    warnings.add("Line ${record.lineNumber}: expected 5 fields, found ${fields.size} — skipped")
                    continue
                }
                domainName = fields[0].trim()
                privacy = fields[1].trim()
                status = fields[2].trim()
                autoRenew = fields[3].trim()
                expirationText = fields[4].trim()
            }

            if (domainName.isEmpty()) {
                warnings.add("Line ${record.lineNumber}: empty domain name — skipped")
                continue
            }
            val expirationDate = expirationText.takeIf { it.isNotBlank() }?.let {
                parseExpirationDate(it) ?: run {
                    warnings.add("Line ${record.lineNumber}: could not parse expiration date '$it'")
                    null
                }
            }
            domains.add(
                Domain(
                    id = UUID.randomUUID().toString(),
                    domainName = domainName,
                    privacyProtection = privacy.ifBlank { PRIVACY_UNSET },
                    statusAtRegistrar = status,
                    autoRenew = autoRenew,
                    expirationDate = expirationDate,
                    createdAt = now,
                    modifiedAt = now
                )
            )
        }
        Logger.d(TAG, "Parsed ${domains.size} domain(s), ${warnings.size} warning(s)")
        return ParseResult(domains, warnings, hostRefs)
    }

    /**
     * Turn the parsed "Linked host" cells into links to saved connections: a cell matches a connection whose host
     * address, or failing that whose name, is the same (ignoring case), and "none" means deliberately none. A cell
     * that matches nothing leaves the domain on automatic and adds a warning.
     */
    fun applyHostRefs(
        parsed: List<Domain>,
        hostRefs: Map<String, String>,
        connections: List<io.github.tabssh.storage.database.entities.ConnectionProfile>
    ): Pair<List<Domain>, List<String>> {
        val warnings = mutableListOf<String>()
        val linked = parsed.map { d ->
            val ref = hostRefs[d.domainName.lowercase()] ?: return@map d
            if (ref.equals(LINKED_HOST_NONE, ignoreCase = true)) return@map d.copy(linkedHost = "")
            val match = connections.firstOrNull { it.host.equals(ref, ignoreCase = true) }
                ?: connections.firstOrNull { it.name.equals(ref, ignoreCase = true) }
            if (match == null) {
                warnings.add("${d.domainName}: no saved connection matches linked host '$ref'")
                d
            } else {
                d.copy(linkedHost = match.id)
            }
        }
        return linked to warnings
    }

    /**
     * Write [domains] back out in the NameCheap header/column/date-format shape. When any domain is linked to a
     * host a sixth "Linked host" column is added, holding the connection's host address, "none" for a deliberate
     * no-host and blank for automatic; [hostById] maps connection ids to those host addresses. With no links the
     * file is exactly the five-column shape.
     */
    fun export(domains: List<Domain>, hostById: Map<String, String> = emptyMap()): String {
        fun hostCell(d: Domain): String = when (val link = d.linkedHost) {
            null -> ""
            "" -> LINKED_HOST_NONE
            else -> hostById[link].orEmpty()
        }
        val withHosts = domains.any { hostCell(it).isNotEmpty() }
        val sb = StringBuilder()
        sb.append(HEADER).append(if (withHosts) ",$LINKED_HOST_HEADER" else "").append('\n')
        for (d in domains) {
            val expiration = d.expirationDate?.let { DATE_FORMAT.format().format(it) }.orEmpty()
            sb.append(escapeCsvField(d.domainName)).append(',')
                .append(escapeCsvField(d.privacyProtection)).append(',')
                .append(escapeCsvField(d.statusAtRegistrar)).append(',')
                .append(escapeCsvField(d.autoRenew)).append(',')
                .append(escapeCsvField(expiration))
            if (withHosts) sb.append(',').append(escapeCsvField(hostCell(d)))
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Quote a field only when it contains a comma, quote, or newline. */
    private fun escapeCsvField(value: String): String = if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
        "\"${value.replace("\"", "\"\"")}\""
    } else {
        value
    }

    // One CSV record with the 1-based line number of the original text it
    // started on, so warnings point at the real file position even after
    // multi-line quoted fields shift record vs. line counts apart.
    private data class CsvRecord(val fields: List<String>, val lineNumber: Int)

    /**
     * Quote-aware record scanner over the whole text (RFC 4180 semantics):
     * a double-quoted field may contain commas, escaped quotes (""), and
     * embedded CR/LF — which export legitimately produces — so records are
     * split on line breaks OUTSIDE quotes only, never per physical line.
     * Blank lines between records are skipped without losing line numbering.
     */
    private fun scanCsvRecords(text: String): List<CsvRecord> {
        val records = mutableListOf<CsvRecord>()
        val fields = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var line = 1
        var recordStartLine = 1
        var i = 0

        fun endField() {
            fields.add(sb.toString())
            sb.setLength(0)
        }

        fun endRecord() {
            endField()
            // A single empty field means the physical line was blank —
            // skip it, matching the old blank-line filtering.
            if (!(fields.size == 1 && fields[0].isBlank())) {
                records.add(CsvRecord(fields.toList(), recordStartLine))
            }
            fields.clear()
        }

        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' && inQuotes && i + 1 < text.length && text[i + 1] == '"' -> {
                    sb.append('"')
                    i++
                }

                c == '"' -> inQuotes = !inQuotes

                c == ',' && !inQuotes -> endField()

                (c == '\r' || c == '\n') && !inQuotes -> {
                    // Treat CRLF as a single record/line break.
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    endRecord()
                    line++
                    recordStartLine = line
                }

                else -> {
                    // Embedded newline inside a quoted field: part of the
                    // field's value, but still advances the line counter.
                    if (c == '\n') line++
                    sb.append(c)
                }
            }
            i++
        }
        // Final record when the text doesn't end with a newline.
        if (sb.isNotEmpty() || fields.isNotEmpty()) endRecord()
        return records
    }
}
