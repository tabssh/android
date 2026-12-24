package io.github.tabssh.ssh.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.storage.database.entities.ConnectionProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A server behind a jump host or proxy must not be judged by probing it directly. */
@RunWith(RobolectricTestRunner::class)
class RoutedConnectionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun connection(proxyType: String?) = SSHConnection(
        ConnectionProfile(name = "box", host = "example.org", username = "me", proxyType = proxyType),
        CoroutineScope(Dispatchers.Unconfined),
        context
    )

    @Test
    fun onlyARoutedConnectionSaysSo() {
        assertTrue(connection("SSH").isRouted)
        assertFalse(connection(null).isRouted)
    }
}
