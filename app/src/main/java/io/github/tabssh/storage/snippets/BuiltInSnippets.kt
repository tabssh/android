package io.github.tabssh.storage.snippets

import io.github.tabssh.storage.database.entities.Snippet
import java.util.UUID

/**
 * Snippets that ship with the app. They are read-only and cannot be deleted; the commands avoid
 * assuming one distro or OS (a missing tool falls back to another, a path is asked for instead of
 * guessed). Identity is the deterministic id derived from the name.
 */
object BuiltInSnippets {

    // Brace-free on purpose: the snippet engine treats any {text} as a placeholder, so this script must never contain braces.
    private val SYSTEM_UPDATE_COMMAND = listOf(
        "(",
        "SUDO=\"\"",
        "if [ \"\$(id -u)\" -eq 0 ]; then",
        "  SUDO=\"\"",
        "elif command -v sudo >/dev/null 2>&1; then",
        "  SUDO=\"sudo\"",
        "else",
        "  echo \"root or sudo is required to update packages\" >&2",
        "  exit 1",
        "fi",
        "if command -v apt >/dev/null 2>&1; then",
        "  APT=\"env DEBIAN_FRONTEND=noninteractive apt-get -y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold\"",
        "  \$SUDO apt-get update && \$SUDO \$APT upgrade && \$SUDO \$APT dist-upgrade",
        "elif command -v dnf >/dev/null 2>&1; then",
        "  \$SUDO dnf makecache && \$SUDO dnf upgrade -y",
        "elif command -v yum >/dev/null 2>&1; then",
        "  \$SUDO yum makecache && \$SUDO yum update -y",
        "elif command -v zypper >/dev/null 2>&1; then",
        "  \$SUDO zypper --non-interactive refresh && \$SUDO zypper --non-interactive update",
        "elif command -v pacman >/dev/null 2>&1; then",
        "  \$SUDO pacman -Syyu --noconfirm",
        "elif command -v apk >/dev/null 2>&1; then",
        "  \$SUDO apk update && \$SUDO apk upgrade",
        "elif command -v xbps-install >/dev/null 2>&1; then",
        "  \$SUDO xbps-install -Syu",
        "elif command -v pkg >/dev/null 2>&1; then",
        "  \$SUDO pkg update && \$SUDO pkg upgrade -y",
        "else",
        "  echo \"No supported package manager found\" >&2",
        "  exit 1",
        "fi",
        ")"
    ).joinToString("\n")

    private fun snippet(name: String, command: String, description: String, category: String, order: Int) = Snippet(
        id = UUID.nameUUIDFromBytes("tabssh-default-snippet:$name".toByteArray()).toString(),
        name = name,
        command = command,
        description = description,
        category = category,
        sortOrder = order
    )

    private const val SUDO_PREFIX =
        "S=; [ \"\$(id -u)\" -ne 0 ] && command -v sudo >/dev/null 2>&1 && S=sudo; "

    private val AI_PROJECT_ALIGNMENT_COMMAND = """
        Follow the gitcommit rules and testing rules and all other rules, also ensure you are on the main branch.
        so this project must be brought into alignment with AI.md and everything is in scope and that also ensure all server pages(also adhere to AI.md rules) and docs are current as part of the alignment.
        AI.md is always source of truth(Refer to PART 0-5), never the code and the code, docs, AUDIT.* and TODO.* are also probably inaccurate if they exists.
        Do not stop until all work is completed and verified. everything is in scope and must be implemented according to AI.md. Also AI.md may be updated as you are working so ensure what you are doing reflects current AI.md says.
        Log any AI.md issues such as contradictions to ~/Projects/github/claudemgr/TODO.TEMPLATES.md, search TODO.TEMPLATES.md and AI.md files before adding, I'll use it later to update my template files then will copy the fixed file to AI.md
        The TODO.TEMPLATES.md file is only for issues with in AI.md, for example line XXX contradicts line YYY in AI.md(AI.md file only, not for use for anything else, for project use TODO rules, I believe PART 0 rules)!
        You are to continue working through the entire AI.md file as if must be fully and correctly implemented, any test, build, lint, CI/CD errors must be fixed adhering to AI.md, you are not done until every word of AI.md is implemented as a successful test/build does not mean app is complete/finished.
        Also ensure there are no temp files/directories in the project dir.
        Also the AI.md file may change as you are working so ensure you always work from current file and not memory/context!
        Never stop if there is uncommitted work or failed CI/CD!
    """.trimIndent()

    private val definitions: List<Snippet> = listOf(
        snippet("Disk usage", "df -h", "Show free/used disk space, human-readable", "System", 0),
        snippet("Memory usage", "(free -h || vm_stat || head -n 5 /proc/meminfo) 2>/dev/null", "Show memory statistics with whichever tool the system has", "System", 1),
        snippet("Top processes", "ps aux | sort -nrk 3,3 | head -n 15", "The 15 processes using the most CPU", "System", 2),
        snippet("System info", "uname -a", "Kernel, hostname, and architecture in one line", "System", 3),
        snippet("Uptime", "uptime", "How long the system has been running plus load average", "System", 4),
        snippet("System update", SYSTEM_UPDATE_COMMAND, "Update packages with a supported package manager; requires root or sudo", "System", 5),
        snippet("Listening ports", "(ss -tulnp || netstat -tulnp || netstat -tuln) 2>/dev/null", "Show listening TCP/UDP sockets with whichever tool is available", "Networking", 0),
        snippet("Ping host", "ping -c 4 {host}", "Send 4 ICMP echo requests to a host", "Networking", 1),
        snippet("Public IP", "curl -s ifconfig.me || wget -qO- ifconfig.me", "Print this machine's public-facing IP address", "Networking", 2),
        snippet("DNS lookup", "(dig +short {host} || nslookup {host} || getent hosts {host}) 2>/dev/null", "Resolve a hostname with whichever resolver tool the system has", "Networking", 3),
        snippet("Tail log", "tail -f {?path}", "Follow a log file as new lines are appended", "Files & Logs", 0),
        snippet("Find large files", "find . -type f -size +100M", "List files over 100MB under the current directory", "Files & Logs", 1),
        snippet("Grep recursive", "grep -rn \"{?pattern}\" .", "Search files under the current directory for a pattern", "Files & Logs", 2),
        snippet("Disk usage by dir", "du -sk ./*/ | sort -rn", "Show visible top-level subdirectories by size in KB, largest first", "Files & Logs", 3),
        snippet("List running containers", "docker ps", "Show currently running Docker containers", "Docker", 0),
        snippet("Container logs", "docker logs -f {?container}", "Follow a container's logs", "Docker", 1),
        snippet("Shell into container", "docker exec -it {?container} sh", "Open an interactive shell inside a running container", "Docker", 2),
        snippet("Prune unused", "docker system prune -f", "Remove stopped containers, unused networks, dangling images, and build cache", "Docker", 3),
        snippet("Service status", "systemctl status {?service} || service {?service} status", "Show a service's status (systemd, else SysV/OpenRC)", "Services", 0),
        snippet("Restart service", SUDO_PREFIX + "\$S systemctl restart {?service} || \$S service {?service} restart", "Restart a service (systemd, else SysV/OpenRC), with sudo when needed", "Services", 1),
        snippet("Journal follow", "journalctl -u {?service} -f", "Follow a systemd unit's journal log", "Services", 2),
        snippet(
            "AI Project Alignment",
            AI_PROJECT_ALIGNMENT_COMMAND,
            "Store the project alignment instructions as literal text",
            "AI",
            0
        )
    )

    /** Fresh copies of every built-in snippet. */
    fun all(): List<Snippet> = definitions

    /**
     * Commands that earlier releases seeded under random ids for built-ins whose command has since changed. A row
     * with one of these exact name and command pairs is an old copy of the built-in, not the user's own snippet.
     */
    private val legacyCommands: Map<String, Set<String>> = mapOf(
        "Memory usage" to setOf("free -h"),
        "Top processes" to setOf("top -o %CPU"),
        "Listening ports" to setOf("ss -tulnp"),
        "Public IP" to setOf("curl -s ifconfig.me"),
        "DNS lookup" to setOf("dig +short {host}"),
        "Tail log" to setOf("tail -f {?path|/var/log/syslog}"),
        "Disk usage by dir" to setOf("du -sh */ | sort -rh"),
        "Service status" to setOf("systemctl status {?service}"),
        "Restart service" to setOf("sudo systemctl restart {?service}")
    )

    /**
     * The identity two snippet rows are compared by when merging duplicates: name plus command, except that an old
     * seeded copy of a built-in is compared as the built-in's current command so it merges into it.
     */
    fun dedupeKey(name: String, command: String): Pair<String, String> {
        val n = name.trim()
        val c = command.trim()
        if (legacyCommands[n]?.contains(c) != true) return n to c
        val current = definitions.firstOrNull { it.name == n } ?: return n to c
        return n to current.command.trim()
    }

    /** Ids of the built-in snippets. */
    val ids: Set<String> = definitions.map { it.id }.toSet()

    fun isBuiltIn(id: String): Boolean = id in ids
}
