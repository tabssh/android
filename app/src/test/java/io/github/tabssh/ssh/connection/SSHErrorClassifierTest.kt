package io.github.tabssh.ssh.connection

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jcraft.jsch.JSchException
import io.github.tabssh.R
import io.github.tabssh.storage.database.entities.ConnectionProfile
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Failed connections are sorted by kind, and shown in the language of the context. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SSHErrorClassifierTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val profile = ConnectionProfile(name = "box", host = "example.org", port = 2222, username = "me")

    private fun classify(error: Exception, keyRefused: Boolean = false) = SSHErrorClassifier(context, profile, "me", { "direct" }, keyRefused).classify(error)

    @Test
    fun aWrappedTimeoutReachesTheTimeoutBranch() {
        val info = classify(JSchException("Session.connect: failed", SocketTimeoutException("Read timed out")))

        assertEquals(SSHErrorKind.TIMEOUT, info.kind)
        assertEquals(context.getString(R.string.ssh_err_title_timeout), info.errorType)
        assertTrue(info.userMessage.contains("example.org:2222"))
    }

    @Test
    fun authenticationKindsAreMarkedAsSuch() {
        assertTrue(classify(JSchException("Auth fail")).kind.isAuth)
        assertTrue(classify(JSchException("Auth cancel")).kind.isAuth)
        assertEquals(SSHErrorKind.KEY_REJECTED, classify(JSchException("Auth cancel"), keyRefused = true).kind)
    }

    @Test
    fun aJumpHostFailureIsRecognisedWhateverItsWording() {
        assertEquals(SSHErrorKind.PROXY, classify(JumpHostException("Sprung-Host")).kind)
        assertEquals(SSHErrorKind.SSH_CONNECTION, classify(SSHException("Sprung-Host")).kind)
    }

    @Test
    @Config(qualifiers = "de")
    fun theTextFollowsTheLanguage() {
        val info = classify(JSchException("Auth fail"))

        assertEquals(SSHErrorKind.AUTH_FAILED, info.kind)
        assertEquals("Anmeldung fehlgeschlagen", info.errorType)
        assertTrue(info.possibleSolutions.all { it.startsWith(SSHErrorClassifier.BULLET) })
    }
}
