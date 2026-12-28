package io.github.tabssh.utils

import kotlin.test.assertEquals
import org.junit.Test

class StoragePermissionPolicyTest {
    @Test
    fun legacyPermissionRequestDoesNotLoopAfterPermanentDenial() {
        val cases = listOf(
            Triple(false, false, PermissionRequestAction.REQUEST),
            Triple(true, true, PermissionRequestAction.SHOW_RATIONALE),
            Triple(false, true, PermissionRequestAction.OPEN_SETTINGS)
        )
        cases.forEach { (shouldShowRationale, wasRequested, expected) ->
            assertEquals(
                expected,
                PermissionRequestPolicy.action(shouldShowRationale, wasRequested)
            )
        }
    }
}
