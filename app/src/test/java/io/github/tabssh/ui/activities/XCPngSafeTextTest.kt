package io.github.tabssh.ui.activities

import android.app.Application
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for the XAPI / Xen Orchestra string clamp.
 *
 * VM names, pool labels, backup results and API error bodies are entirely
 * server-controlled. Before the fix they reached log lines, Toasts and dialog
 * bodies verbatim, so a hostile or broken hypervisor could inject newlines to
 * forge log entries, bidi overrides to reorder surrounding text, or a
 * multi-megabyte body that stalls the UI thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class XCPngSafeTextTest {

    @Test
    fun `plain text passes through unchanged`() {
        assertEquals("web-server-01", XCPngManagerActivity.safeText("web-server-01"))
    }

    @Test
    fun `newlines cannot forge extra log lines`() {
        assertEquals(
            "vm E/Auth: forged",
            XCPngManagerActivity.safeText("vm\nE/Auth: forged")
        )
    }

    @Test
    fun `a run of control characters collapses to one space`() {
        assertEquals("a b", XCPngManagerActivity.safeText("a\r\n\tb"))
    }

    @Test
    fun `bidi overrides are stripped`() {
        assertEquals("safe-vm", XCPngManagerActivity.safeText("‮safe-vm‬"))
    }

    @Test
    fun `oversized text is capped and ellipsised`() {
        val result = XCPngManagerActivity.safeText("x".repeat(5000))
        assertEquals(161, result.length)
        assertTrue(result.endsWith("…"))
    }

    @Test
    fun `an explicit cap is honoured`() {
        val result = XCPngManagerActivity.safeText("y".repeat(200), 64)
        assertEquals(65, result.length)
    }

    @Test
    fun `text exactly at the cap is not ellipsised`() {
        val exact = "z".repeat(64)
        assertEquals(exact, XCPngManagerActivity.safeText(exact, 64))
    }

    @Test
    fun `null blank and control-only input become a placeholder`() {
        assertEquals("unknown", XCPngManagerActivity.safeText(null))
        assertEquals("unknown", XCPngManagerActivity.safeText(""))
        assertEquals("unknown", XCPngManagerActivity.safeText("   "))
        assertEquals("unknown", XCPngManagerActivity.safeText("\u0000\u0007\n"))
    }

    @Test
    fun `surrounding whitespace is trimmed`() {
        assertEquals("pool-a", XCPngManagerActivity.safeText("  pool-a  "))
    }
}
