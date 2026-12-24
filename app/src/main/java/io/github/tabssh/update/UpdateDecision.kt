package io.github.tabssh.update

import org.json.JSONArray
import org.json.JSONObject

/** One published release of the app as the provider API reports it. */
data class PublishedRelease(
    val tag: String,
    val name: String,
    val prerelease: Boolean,
    val publishedAtSeconds: Long,
    val url: String,
    val assets: List<ReleaseAsset> = emptyList()
)

/** One file attached to a release. */
data class ReleaseAsset(val name: String, val url: String)

/** A newer build found on the installed build's own channel. */
data class AvailableUpdate(val version: String, val url: String, val assets: List<ReleaseAsset> = emptyList())

/**
 * Decides whether a newer build exists on the installed build's own channel: devel follows the rolling devel
 * release, beta follows `-beta` tags, stable follows `X.Y.Z` tags (AI.md PART 13). Pure so the JVM tests cover it.
 */
object UpdateDecision {

    private const val DEVEL_TAG = "devel"
    private const val UNIVERSAL_TAG = "universal"

    // Release file names use these short architecture tags (app/build.gradle)
    private val ARCH_TAGS = mapOf("arm64-v8a" to "arm64", "armeabi-v7a" to "arm", "x86_64" to "amd64", "x86" to "x86")
    private const val DEVEL_NAME_PREFIX = "Devel Build "
    private val SEMVER = Regex("""^[vV]?(\d+)\.(\d+)\.(\d+)$""")

    /** The version a tag stands for: the tag without a leading `v` or `V`. */
    fun versionOfTag(tag: String): String = tag.removePrefix("v").removePrefix("V")

    /** Parse the provider's release-list JSON; entries that miss a field are skipped. */
    fun parseReleases(json: String): List<PublishedRelease> {
        val array = if (json.trimStart().startsWith("[")) JSONArray(json) else JSONArray().put(JSONObject(json))
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val tag = o.optString("tag_name")
            val url = o.optString("html_url")
            if (tag.isEmpty() || url.isEmpty() || o.optBoolean("draft")) return@mapNotNull null
            PublishedRelease(
                tag = tag,
                name = o.optString("name"),
                prerelease = o.optBoolean("prerelease"),
                publishedAtSeconds = parseIsoSeconds(o.optString("published_at")),
                url = url,
                assets = parseAssets(o.optJSONArray("assets"))
            )
        }
    }

    private fun parseAssets(array: JSONArray?): List<ReleaseAsset> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name")
            val url = o.optString("browser_download_url")
            if (name.isEmpty() || !url.startsWith("https://")) null else ReleaseAsset(name, url)
        }
    }

    /** The APK for the first of [abis] the release carries, else the universal one, else null. */
    fun apkFor(assets: List<ReleaseAsset>, abis: List<String>): String? {
        val tags = abis.mapNotNull { ARCH_TAGS[it] } + UNIVERSAL_TAG
        return tags.firstNotNullOfOrNull { tag -> assets.firstOrNull { it.name.endsWith("-android-$tag.apk") }?.url }
    }

    /** The newer build on [installedVersion]'s channel, or null when it is current, ahead or nothing is published. */
    fun newerThanInstalled(
        installedVersion: String,
        installedBuildEpochSeconds: Long,
        releases: List<PublishedRelease>
    ): AvailableUpdate? {
        val candidate = when (ReleaseChannel.of(installedVersion)) {
            ReleaseChannel.DEVEL -> releases.firstOrNull { it.tag == DEVEL_TAG }?.let {
                val version = it.name.removePrefix(DEVEL_NAME_PREFIX).trim().ifEmpty { DEVEL_TAG }
                AvailableUpdate(version, it.url, it.assets) to it
            }

            ReleaseChannel.BETA ->
                releases
                    .filter { it.prerelease && it.tag.endsWith("-beta") }
                    .maxByOrNull { it.publishedAtSeconds }
                    ?.let { AvailableUpdate(versionOfTag(it.tag), it.url, it.assets) to it }

            ReleaseChannel.STABLE ->
                releases
                    .filter { !it.prerelease && SEMVER.matches(it.tag) }
                    .maxWithOrNull(compareBy({ semver(it.tag)?.first }, { semver(it.tag)?.second }, { semver(it.tag)?.third }))
                    ?.let { AvailableUpdate(versionOfTag(it.tag), it.url, it.assets) to it }
        } ?: return null
        val (update, release) = candidate
        if (update.version == installedVersion) return null
        return if (isNewer(installedVersion, update.version, release.publishedAtSeconds, installedBuildEpochSeconds)) update else null
    }

    private fun isNewer(installed: String, latest: String, publishedAt: Long, installedEpoch: Long): Boolean {
        val a = semver(installed)
        val b = semver(latest)
        return if (a != null && b != null) {
            compareValuesBy(b, a, { it.first }, { it.second }, { it.third }) > 0
        } else {
            publishedAt > installedEpoch
        }
    }

    private fun semver(text: String): Triple<Int, Int, Int>? {
        val m = SEMVER.matchEntire(text.removeSuffix("-beta")) ?: return null
        val (a, b, c) = m.destructured
        return Triple(a.toIntOrNull() ?: return null, b.toIntOrNull() ?: return null, c.toIntOrNull() ?: return null)
    }

    // GitHub reports published_at as UTC `yyyy-MM-ddTHH:mm:ssZ`; java.time needs API 26 and minSdk is 24
    private fun parseIsoSeconds(text: String): Long = try {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("UTC")
        (format.parse(text)?.time ?: 0L) / MILLIS_PER_SECOND
    } catch (e: java.text.ParseException) {
        0L
    }

    private const val MILLIS_PER_SECOND = 1000L
}
