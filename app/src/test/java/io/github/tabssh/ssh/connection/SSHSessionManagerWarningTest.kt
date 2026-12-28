package io.github.tabssh.ssh.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.storage.database.entities.ConnectionProfile
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SSHSessionManagerWarningTest {

    @Test
    fun terminalActivityShowsWarningsOnMainForProfilesInUse() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/TabTerminalActivity.kt").readText()

        assertTrue(source.contains("override fun onConnectionWarning(profileId: String, message: String)"))
        assertTrue(source.contains("Handler(Looper.getMainLooper()).post"))
        assertTrue(source.contains("tabManager.isProfileInUse(profileId)"))
        assertTrue(source.contains("Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()"))
    }

    @Test
    fun connectionWarningIsForwardedWithProfileId() = runBlocking {
        val manager = SSHSessionManager(ApplicationProvider.getApplicationContext<Context>())
        val profile = ConnectionProfile(
            id = "warning-profile",
            name = "Warning profile",
            host = "example.invalid",
            port = 22,
            username = "tester"
        )
        var delivered: Pair<String, String>? = null
        manager.addListener(object : SessionManagerListener {
            override fun onConnectionWarning(profileId: String, message: String) {
                delivered = profileId to message
            }
        })

        try {
            val connection = manager.createConnection(profile)
            connection.warningCallback?.invoke("IPv4 unavailable; using IPv6")

            assertEquals("warning-profile" to "IPv4 unavailable; using IPv6", delivered)
        } finally {
            manager.cleanup()
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
