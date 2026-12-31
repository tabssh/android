package io.github.tabssh.containers.registry

import io.github.tabssh.containers.transport.ContainerResult
import io.github.tabssh.utils.createUiTextResolver
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Request counts of [RegistryClient.fetchManifestDigest] against a scripted registry that answers
 * anonymous requests with a Bearer challenge, so the saving from remembering tokens and the realm is
 * pinned: the full ladder is three requests, a remembered realm two, a remembered token one.
 */
@RunWith(RobolectricTestRunner::class)
class RegistryClientTokenCacheTest {

    private val strings = RuntimeEnvironment.getApplication().createUiTextResolver()

    private companion object {
        const val DIGEST = "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
    }

    /** A registry at registry.test that hands out `tok-{repository}` tokens and records every request. */
    private class ScriptedRegistry(var tokenLifetimeSeconds: Long = 300) : Interceptor {
        val requests = mutableListOf<String>()
        var revoked = false

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val url = request.url
            requests += "${request.method} ${url.encodedPath}"
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            return if (url.encodedPath == "/token") {
                val scope = url.queryParameter("scope").orEmpty()
                val repository = scope.removePrefix("repository:").removeSuffix(":pull")
                response.code(200).message("OK")
                    .body("""{"token":"tok-$repository","expires_in":$tokenLifetimeSeconds}""".toResponseBody())
                    .build()
            } else {
                val repository = url.encodedPath.removePrefix("/v2/").substringBefore("/manifests")
                val accepted = !revoked && request.header("Authorization") == "Bearer tok-$repository"
                if (accepted) {
                    response.code(200).message("OK").header("Docker-Content-Digest", DIGEST)
                        .body("".toResponseBody()).build()
                } else {
                    response.code(401).message("Unauthorized")
                        .header("WWW-Authenticate", """Bearer realm="https://registry.test/token",service="registry.test"""")
                        .body("".toResponseBody()).build()
                }
            }
        }
    }

    private var nowMs = 1_000_000L

    private fun client(registry: ScriptedRegistry) = RegistryClient(strings, OkHttpClient.Builder().addInterceptor(registry).build()) { nowMs }

    private fun ref(repository: String) = ImageRef.parse("registry.test/$repository:1")!!

    @Test
    fun `first lookup spends the full ladder`() = runTest {
        val registry = ScriptedRegistry()
        val result = client(registry).fetchManifestDigest(ref("team/app"))

        assertEquals(ContainerResult.Success(DIGEST), result)
        assertEquals(listOf("HEAD /v2/team/app/manifests/1", "GET /token", "HEAD /v2/team/app/manifests/1"), registry.requests)
    }

    @Test
    fun `a repeat lookup reuses the token`() = runTest {
        val registry = ScriptedRegistry()
        val client = client(registry)
        client.fetchManifestDigest(ref("team/app"))
        registry.requests.clear()

        assertEquals(ContainerResult.Success(DIGEST), client.fetchManifestDigest(ref("team/app")))
        assertEquals(listOf("HEAD /v2/team/app/manifests/1"), registry.requests)
    }

    @Test
    fun `another repository on a known registry skips the anonymous request`() = runTest {
        val registry = ScriptedRegistry()
        val client = client(registry)
        client.fetchManifestDigest(ref("team/app"))
        registry.requests.clear()

        assertEquals(ContainerResult.Success(DIGEST), client.fetchManifestDigest(ref("team/other")))
        assertEquals(listOf("GET /token", "HEAD /v2/team/other/manifests/1"), registry.requests)
    }

    @Test
    fun `an expired token is exchanged again`() = runTest {
        val registry = ScriptedRegistry(tokenLifetimeSeconds = 60)
        val client = client(registry)
        client.fetchManifestDigest(ref("team/app"))
        registry.requests.clear()
        nowMs += 120_000

        assertEquals(ContainerResult.Success(DIGEST), client.fetchManifestDigest(ref("team/app")))
        assertEquals(listOf("GET /token", "HEAD /v2/team/app/manifests/1"), registry.requests)
    }

    @Test
    fun `a token the registry no longer accepts falls back to the full ladder`() = runTest {
        val registry = ScriptedRegistry()
        val client = client(registry)
        client.fetchManifestDigest(ref("team/app"))
        registry.requests.clear()
        registry.revoked = true

        val result = client.fetchManifestDigest(ref("team/app"))

        assertTrue(result is ContainerResult.PermissionDenied)
        assertEquals("HEAD /v2/team/app/manifests/1", registry.requests.first())
        assertTrue(registry.requests.count { it == "GET /token" } >= 1)
    }
}
