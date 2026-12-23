package io.github.tabssh.network

import java.io.File
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

/**
 * A client derived from [SharedHttpClient] shares its dispatcher, so `cancelAll()` on it cancels every request in the
 * app. An owner that cancels its requests must build from [SharedHttpClient.isolatedBuilder].
 */
class SharedHttpClientIsolationTest {

    @Test
    fun `an isolated client has its own dispatcher and keeps the shared connection pool`() {
        val own = SharedHttpClient.isolatedBuilder().build()

        assertNotSame(SharedHttpClient.client.dispatcher, own.dispatcher)
        assertSame(SharedHttpClient.client.connectionPool, own.connectionPool)
    }

    @Test
    fun `no source file cancels calls on a client that shares the app dispatcher`() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                text.contains("dispatcher.cancelAll") && text.contains("SharedHttpClient.client.newBuilder")
            }
            .map { it.name }
            .toList()

        assertTrue(offenders.isEmpty(), "these cancel every request in the app: $offenders")
    }
}
