package io.github.tabssh.ssh.connection

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** A host that connected over one address family is tried over that family first. */
class AddressOrderTest {
    private val v6 = InetAddress.getByName("2001:db8::1")
    private val v4 = InetAddress.getByName("192.0.2.1")

    @Test
    fun theResolverOrderIsKeptUntilSomethingHasConnected() {
        assertEquals(listOf(v6, v4), orderAddresses(listOf(v6, v4), "auto", null))
    }

    @Test
    fun theFamilyThatLastWorkedGoesFirst() {
        assertEquals(listOf(v4, v6), orderAddresses(listOf(v6, v4), "auto", true))
        assertEquals(listOf(v6, v4), orderAddresses(listOf(v4, v6), "auto", false))
    }

    @Test
    fun anExplicitModeWins() {
        assertEquals(listOf(v6, v4), orderAddresses(listOf(v4, v6), "ipv6", true))
    }
}
