package io.github.tabssh.utils

internal enum class PermissionRequestAction {
    REQUEST,
    SHOW_RATIONALE,
    OPEN_SETTINGS
}

internal object PermissionRequestPolicy {
    fun action(shouldShowRationale: Boolean, wasRequested: Boolean): PermissionRequestAction = when {
        shouldShowRationale -> PermissionRequestAction.SHOW_RATIONALE
        wasRequested -> PermissionRequestAction.OPEN_SETTINGS
        else -> PermissionRequestAction.REQUEST
    }
}
