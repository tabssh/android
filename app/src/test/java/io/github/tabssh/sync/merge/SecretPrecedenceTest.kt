package io.github.tabssh.sync.merge

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** A differing secret goes to the newer side, judged by whatever evidence exists. */
class SecretPrecedenceTest {

    private fun keeps(base: String?, own: Boolean = false, storedAt: Long? = null) = SecretPrecedence.keepsLocal("local", base, own, storedAt, 100L)

    @Test
    fun `a value unchanged since the last sync gives way to the file`() {
        assertFalse(keeps("local", own = true, storedAt = 200L))
    }

    @Test
    fun `a value changed since the last sync stays`() {
        assertTrue(keeps("older"))
    }

    @Test
    fun `without a base hash a file this device wrote cannot replace the value`() {
        assertTrue(keeps(null, own = true))
    }

    @Test
    fun `without a base hash a value saved after the file was written stays`() {
        assertTrue(keeps(null, storedAt = 101L))
    }

    @Test
    fun `without a base hash a file written after the value was saved wins`() {
        assertFalse(keeps(null, storedAt = 99L))
        assertFalse(keeps(null, storedAt = null))
    }
}
