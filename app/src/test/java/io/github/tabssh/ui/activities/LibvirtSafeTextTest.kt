package io.github.tabssh.ui.activities

import android.app.Application
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for the libvirt string clamp.
 *
 * Domain names, snapshot names and virsh error text arrive from the remote
 * hypervisor over SSH. Before the fix they were interpolated straight into
 * confirmation dialogs, status lines and log entries, so a hostile or broken
 * host could forge log lines with an embedded newline, reorder dialog text with
 * a bidi override, or push an unbounded virsh error body into an AlertDialog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LibvirtSafeTextTest {

    @Test
    fun `plain domain name passes through unchanged`() {
        assertEquals("kvm-guest-1", LibvirtManagerActivity.safeText("kvm-guest-1"))
    }

    @Test
    fun `newlines in virsh output cannot forge log lines`() {
        assertEquals(
            "dom W/Libvirt: forged",
            LibvirtManagerActivity.safeText("dom\nW/Libvirt: forged")
        )
    }

    @Test
    fun `bidi overrides are stripped from a snapshot name`() {
        assertEquals("snap-1", LibvirtManagerActivity.safeText("‮snap-1‬"))
    }

    @Test
    fun `unbounded virsh error text is capped`() {
        val result = LibvirtManagerActivity.safeText("e".repeat(10_000), 200)
        assertEquals(201, result.length)
        assertTrue(result.endsWith("…"))
    }

    @Test
    fun `null and blank input become a placeholder`() {
        assertEquals("unknown", LibvirtManagerActivity.safeText(null))
        assertEquals("unknown", LibvirtManagerActivity.safeText("\u0000\u0007"))
    }

    @Test
    fun `text exactly at the cap is not ellipsised`() {
        val exact = "d".repeat(64)
        assertEquals(exact, LibvirtManagerActivity.safeText(exact, 64))
    }
}
