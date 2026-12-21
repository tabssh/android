package io.github.tabssh.update

/**
 * The release channel an installed build belongs to, read from its version name (AI.md PART 13 "Versioning"):
 * stable is `X.Y.Z`, beta ends in `-beta`, anything else (a short commit id or `devel`) is devel.
 */
enum class ReleaseChannel {
    STABLE,
    BETA,
    DEVEL;

    companion object {
        private val STABLE_VERSION = Regex("""^\d+\.\d+\.\d+$""")

        /** The channel of a build whose `versionName` is [versionName]. */
        fun of(versionName: String): ReleaseChannel = when {
            versionName.endsWith("-beta") -> BETA
            STABLE_VERSION.matches(versionName) -> STABLE
            else -> DEVEL
        }
    }
}
