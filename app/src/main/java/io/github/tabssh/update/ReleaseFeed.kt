package io.github.tabssh.update

import io.github.tabssh.network.SharedHttpClient
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Reads the published releases of this app; shared by the daily check and the manual one. */
object ReleaseFeed {

    private const val RELEASES_URL = "https://api.github.com/repos/tabssh/android/releases?per_page=30"

    /** @throws IOException when the server cannot be reached or refuses, JSONException on an unreadable answer. */
    suspend fun fetch(): List<PublishedRelease> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .build()
        SharedHttpClient.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            UpdateDecision.parseReleases(response.body?.string() ?: throw IOException("empty body"))
        }
    }
}
