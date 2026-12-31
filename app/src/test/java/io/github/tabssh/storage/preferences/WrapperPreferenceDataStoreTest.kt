package io.github.tabssh.storage.preferences

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The adapter a settings screen is bound to answers with the wrapper's value or default and writes the wrapper's formats. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WrapperPreferenceDataStoreTest {

    private fun store(): Pair<PreferenceManager, WrapperPreferenceDataStore> {
        val wrapper = PreferenceManager(ApplicationProvider.getApplicationContext<Application>())
        return wrapper to WrapperPreferenceDataStore(wrapper)
    }

    @Test
    fun `a fresh install answers every kind of key with the wrapper default`() {
        val (_, data) = store()
        assertEquals(true, data.getBoolean("terminal.word_wrap", false))
        assertEquals("dracula", data.getString("terminal.theme", null))
        assertEquals("22", data.getString("ssh.default_port", null))
        assertEquals(14, data.getInt("terminal.font_size", 0))
        assertEquals(120, data.getInt("terminal.line_spacing", 0))
        assertEquals(emptySet(), data.getStringSet("tasker.allowed_connections", null))
    }

    @Test
    fun `a key the wrapper does not know gets the default the caller passes`() {
        val (_, data) = store()
        assertEquals("fallback", data.getString("unknown.key", "fallback"))
        assertEquals(7, data.getInt("unknown.key", 7))
    }

    @Test
    fun `a write lands where the wrapper reads it, in the wrapper's format`() {
        val (wrapper, data) = store()
        data.putString("ssh.default_port", "2222")
        data.putInt("terminal.font_size", 18)
        data.putBoolean("terminal.word_wrap", false)
        data.putStringSet("tasker.allowed_connections", setOf("a", "b"))
        assertEquals(2222, wrapper.getDefaultPort())
        assertEquals(18f, wrapper.getFontSize())
        assertEquals(false, wrapper.isWordWrap())
        assertEquals(setOf("a", "b"), wrapper.getTaskerAllowedConnections())
        assertEquals("2222", data.getString("ssh.default_port", null))
    }

    @Test
    fun `a number saved as an Int by an older build shows as its text`() {
        val (wrapper, data) = store()
        wrapper.setInt("ssh.default_port", 2200)
        assertEquals("2200", data.getString("ssh.default_port", null))
    }

    @Test
    fun `pastebin API key reads and writes use the keystore methods`() {
        val wrapper = mock<PreferenceManager>()
        val data = WrapperPreferenceDataStore(wrapper)
        whenever(wrapper.getPastebinApiKey()).thenReturn("stored-token")

        assertEquals("stored-token", data.getString(PreferenceManager.KEY_PASTEBIN_API_KEY, null))
        data.putString(PreferenceManager.KEY_PASTEBIN_API_KEY, "new-token")
        data.putString(PreferenceManager.KEY_PASTEBIN_API_KEY, null)

        verify(wrapper).setPastebinApiKey("new-token")
        verify(wrapper).resetToDefault(PreferenceManager.KEY_PASTEBIN_API_KEY)
        verify(wrapper, never()).setString(PreferenceManager.KEY_PASTEBIN_API_KEY, "new-token")
        verify(wrapper, never()).remove(PreferenceManager.KEY_PASTEBIN_API_KEY)
    }
}
