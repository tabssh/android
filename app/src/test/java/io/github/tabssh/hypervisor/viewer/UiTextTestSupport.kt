package io.github.tabssh.hypervisor.viewer

import io.github.tabssh.utils.UiTextResolver

internal val testUiTextResolver = UiTextResolver { id, _ -> id.toString() }
