package io.github.tabssh.hypervisor.xcpng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XcpngResponseParsingTest {

    @Test
    fun `numeric responses accept nonnegative whole values and reject malformed values`() {
        assertEquals(0L, XCPngApiClient.parseNonNegativeLong("0"))
        assertEquals(42L, XCPngApiClient.parseNonNegativeLong("42"))
        assertNull(XCPngApiClient.parseNonNegativeLong("not-a-number"))
        assertNull(XCPngApiClient.parseNonNegativeLong("-1"))
        assertNull(XCPngApiClient.parseNonNegativeLong("9223372036854775808"))
        assertEquals(16, XCPngApiClient.parseNonNegativeInt("16"))
        assertNull(XCPngApiClient.parseNonNegativeInt("2147483648"))
    }

    @Test
    fun `boolean responses reject unknown words instead of mapping them to false`() {
        assertEquals(true, XCPngApiClient.parseBooleanValue(true))
        assertEquals(false, XCPngApiClient.parseBooleanValue(false))
        assertEquals(true, XCPngApiClient.parseBooleanValue("true"))
        assertEquals(false, XCPngApiClient.parseBooleanValue("false"))
        assertNull(XCPngApiClient.parseBooleanValue("unknown"))
        assertNull(XCPngApiClient.parseBooleanValue("ask"))
    }

    @Test
    fun `array responses distinguish an empty array from an invalid response shape`() {
        assertEquals(emptyList<String>(), XCPngApiClient.parseStringArray(emptyList<Any>()))
        assertEquals(listOf("OpaqueRef:vm"), XCPngApiClient.parseStringArray(listOf("OpaqueRef:vm")))
        assertNull(XCPngApiClient.parseStringArray(mapOf("error" to "bad response")))
        assertNull(XCPngApiClient.parseStringArray(listOf(12)))
        assertNull(XCPngApiClient.parseStringArray(listOf("")))
    }
}
