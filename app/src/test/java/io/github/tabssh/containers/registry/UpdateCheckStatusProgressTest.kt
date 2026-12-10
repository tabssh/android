package io.github.tabssh.containers.registry

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckStatusProgressTest {

    @After
    fun reset() {
        UpdateCheckStatus.setRunning(false)
    }

    @Test
    fun `progress counts finished hosts and drops their activity`() {
        UpdateCheckStatus.setRunning(true)
        UpdateCheckStatus.begin(3)
        UpdateCheckStatus.activity(1L, "one: connecting")
        UpdateCheckStatus.activity(2L, "two: checking web (1 of 4)")
        UpdateCheckStatus.hostFinished(1L)

        val progress = UpdateCheckStatus.progress.value
        assertNotNull(progress)
        assertEquals(3, progress!!.total)
        assertEquals(1, progress.finished)
        assertEquals(mapOf(2L to "two: checking web (1 of 4)"), progress.active)
    }

    @Test
    fun `ending the cycle clears progress and the cancel action`() {
        var cancelled = false
        UpdateCheckStatus.setRunning(true)
        UpdateCheckStatus.begin(1)
        UpdateCheckStatus.onCancel { cancelled = true }
        UpdateCheckStatus.setRunning(false)

        assertNull(UpdateCheckStatus.progress.value)
        assertFalse(UpdateCheckStatus.requestCancel())
        assertFalse(cancelled)
    }

    @Test
    fun `cancel runs the registered action while a cycle is running`() {
        var cancelled = false
        UpdateCheckStatus.setRunning(true)
        UpdateCheckStatus.onCancel { cancelled = true }

        assertTrue(UpdateCheckStatus.requestCancel())
        assertTrue(cancelled)
    }

    @Test
    fun `progress calls without a running cycle do nothing`() {
        UpdateCheckStatus.activity(1L, "x")
        UpdateCheckStatus.hostFinished(1L)
        assertNull(UpdateCheckStatus.progress.value)
    }
}
