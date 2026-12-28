package io.github.tabssh.ui.activities

import kotlin.test.assertEquals
import org.junit.Test

class PermissionRequestPolicyTest {
    @Test
    fun requestAfterUserActionFollowsAndroidDenialState() {
        val cases = listOf(
            Triple(false, false, io.github.tabssh.utils.PermissionRequestAction.REQUEST),
            Triple(true, true, io.github.tabssh.utils.PermissionRequestAction.SHOW_RATIONALE),
            Triple(false, true, io.github.tabssh.utils.PermissionRequestAction.OPEN_SETTINGS)
        )
        cases.forEach { (shouldShowRationale, wasRequested, expected) ->
            assertEquals(
                expected,
                io.github.tabssh.utils.PermissionRequestPolicy.action(shouldShowRationale, wasRequested)
            )
        }
    }
}
