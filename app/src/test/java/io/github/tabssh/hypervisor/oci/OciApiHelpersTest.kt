package io.github.tabssh.hypervisor.oci

import io.github.tabssh.utils.UiTextResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Unit tests for the OCID guard that protects every OCI request path. OCIDs
 * arrive from stored profiles and from the server's own responses, and are
 * interpolated straight into the URL, so anything carrying a path or query
 * separator must be rejected before the request is built.
 */
class OciApiHelpersTest {
    private val resolver = UiTextResolver { id, _ -> id.toString() }

    @Test
    fun `requireValidOcid accepts a real instance ocid`() {
        val ocid = "ocid1.instance.oc1.iad.anuwcljtqz4xrpycabcd1234efgh5678"
        assertEquals(ocid, OciApiClient.requireValidOcid(ocid, uiTextResolver = resolver))
    }

    @Test
    fun `requireValidOcid rejects a path separator`() {
        assertThrows(IllegalArgumentException::class.java) {
            OciApiClient.requireValidOcid("ocid1.instance.oc1..abc/../users/me", uiTextResolver = resolver)
        }
    }

    @Test
    fun `requireValidOcid rejects a query separator`() {
        assertThrows(IllegalArgumentException::class.java) {
            OciApiClient.requireValidOcid("ocid1.instance.oc1..abc?action=stop", uiTextResolver = resolver)
        }
    }

    @Test
    fun `requireValidOcid rejects a value with the wrong prefix`() {
        assertThrows(IllegalArgumentException::class.java) {
            OciApiClient.requireValidOcid("instance-1", uiTextResolver = resolver)
        }
    }

    @Test
    fun `requireValidOcid rejects an empty value`() {
        assertThrows(IllegalArgumentException::class.java) {
            OciApiClient.requireValidOcid("", uiTextResolver = resolver)
        }
    }

    @Test
    fun `requireValidOcid rejects an oversized value`() {
        assertThrows(IllegalArgumentException::class.java) {
            OciApiClient.requireValidOcid("ocid1.instance.oc1..".padEnd(300, 'a'), uiTextResolver = resolver)
        }
    }

    @Test
    fun `list response status rejects HTTP failures instead of treating them as empty results`() {
        assertThrows(java.io.IOException::class.java) {
            OciApiClient.requireSuccessfulListStatus(403, uiTextResolver = resolver)
        }
    }

    @Test
    fun `list response status accepts successful HTTP status`() {
        OciApiClient.requireSuccessfulListStatus(200, uiTextResolver = resolver)
    }

    @Test
    fun `single resource status accepts success and not found but rejects server failure`() {
        OciApiClient.requireResourceStatus(200, uiTextResolver = resolver)
        OciApiClient.requireResourceStatus(404, uiTextResolver = resolver)
        assertThrows(java.io.IOException::class.java) {
            OciApiClient.requireResourceStatus(500, uiTextResolver = resolver)
        }
    }

    @Test
    fun `pagination accepts a new next page token`() {
        val seen = mutableSetOf<String>()
        OciApiClient.validateNextPageToken("page-1", seen, pageCount = 1, maxPages = 2, uiTextResolver = resolver)
        assertEquals(setOf("page-1"), seen)
    }

    @Test
    fun `pagination rejects a repeated next page token`() {
        val seen = mutableSetOf("page-1")
        assertThrows(java.io.IOException::class.java) {
            OciApiClient.validateNextPageToken("page-1", seen, pageCount = 2, maxPages = 5, uiTextResolver = resolver)
        }
    }

    @Test
    fun `pagination rejects a next page beyond the configured limit`() {
        assertThrows(java.io.IOException::class.java) {
            OciApiClient.validateNextPageToken("page-3", mutableSetOf(), pageCount = 3, maxPages = 3, uiTextResolver = resolver)
        }
    }

    @Test
    fun `pagination accepts the final page without a next token`() {
        OciApiClient.validateNextPageToken(null, mutableSetOf(), pageCount = 3, maxPages = 3, uiTextResolver = resolver)
    }
}
