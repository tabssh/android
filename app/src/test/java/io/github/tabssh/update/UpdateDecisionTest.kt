package io.github.tabssh.update

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class UpdateDecisionTest {

    private fun rel(tag: String, prerelease: Boolean, at: Long, name: String = tag) = PublishedRelease(tag, name, prerelease, at, "https://example.test/$tag")

    @Test
    fun `channel follows the version name`() {
        assertEquals(ReleaseChannel.STABLE, ReleaseChannel.of("1.2.3"))
        assertEquals(ReleaseChannel.BETA, ReleaseChannel.of("20251205143022-beta"))
        assertEquals(ReleaseChannel.BETA, ReleaseChannel.of("1.3.0-beta"))
        assertEquals(ReleaseChannel.DEVEL, ReleaseChannel.of("1c969f9"))
        assertEquals(ReleaseChannel.DEVEL, ReleaseChannel.of("devel"))
    }

    @Test
    fun `devel follows the rolling devel release`() {
        val r = listOf(rel("devel", true, 500, "Devel Build abc1234"), rel("1.0.0", false, 100))
        assertEquals("abc1234", UpdateDecision.newerThanInstalled("1c969f9", 400, r)?.version)
        assertNull(UpdateDecision.newerThanInstalled("abc1234", 400, r))
        assertNull(UpdateDecision.newerThanInstalled("1c969f9", 900, r))
    }

    @Test
    fun `beta follows the newest beta tag only`() {
        val r = listOf(
            rel("20260101000000-beta", true, 300),
            rel("20260201000000-beta", true, 600),
            rel("devel", true, 900, "Devel Build abc1234"),
            rel("2.0.0", false, 800)
        )
        assertEquals("20260201000000-beta", UpdateDecision.newerThanInstalled("20260101000000-beta", 250, r)?.version)
        assertNull(UpdateDecision.newerThanInstalled("20260201000000-beta", 550, r))
    }

    @Test
    fun `stable follows the highest version tag and ignores betas`() {
        val r = listOf(
            rel("v1.2.0", false, 100),
            rel("1.10.0", false, 200),
            rel("1.9.9", false, 150),
            rel("1.11.0-beta", true, 300)
        )
        val up = UpdateDecision.newerThanInstalled("1.2.0", 50, r)
        assertEquals("1.10.0", up?.version)
        assertNull(UpdateDecision.newerThanInstalled("1.10.0", 50, r))
        assertNull(UpdateDecision.newerThanInstalled("1.11.0", 50, r))
    }

    @Test
    fun `tag drops a leading v or V`() {
        assertEquals("1.2.3", UpdateDecision.versionOfTag("v1.2.3"))
        assertEquals("1.2.3", UpdateDecision.versionOfTag("V1.2.3"))
        assertEquals("1.2.3", UpdateDecision.versionOfTag("1.2.3"))
    }

    @Test
    fun `release json parses and skips drafts`() {
        val json = """[{"tag_name":"v1.0.0","name":"v1.0.0","prerelease":false,"draft":false,
            "published_at":"2026-01-02T03:04:05Z","html_url":"https://x/1"},
            {"tag_name":"v2.0.0","draft":true,"html_url":"https://x/2"}]"""
        val out = UpdateDecision.parseReleases(json)
        assertEquals(1, out.size)
        assertEquals(1767323045L, out[0].publishedAtSeconds)
    }

    @Test
    fun releaseAssetsAreReadAndOnlyHttpsLinksKept() {
        val json = """[{"tag_name":"v2.0.0","html_url":"https://example.org/r","published_at":"2026-01-01T00:00:00Z",
            "assets":[{"name":"tabssh-android-arm64.apk","browser_download_url":"https://example.org/a"},
            {"name":"tabssh-android-x86.apk","browser_download_url":"http://example.org/b"}]}]"""
        val assets = UpdateDecision.parseReleases(json).single().assets
        assertEquals(listOf(ReleaseAsset("tabssh-android-arm64.apk", "https://example.org/a")), assets)
    }

    @Test
    fun theDeviceArchitectureWinsOverTheUniversalApk() {
        val assets = listOf(
            ReleaseAsset("tabssh-android-universal.apk", "u"),
            ReleaseAsset("tabssh-android-arm.apk", "arm"),
            ReleaseAsset("tabssh-android-arm64.apk", "arm64")
        )
        assertEquals("arm64", UpdateDecision.apkFor(assets, listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("u", UpdateDecision.apkFor(assets, listOf("x86_64")))
        assertNull(UpdateDecision.apkFor(emptyList(), listOf("arm64-v8a")))
    }
}
