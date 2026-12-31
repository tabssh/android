package io.github.tabssh

import io.github.tabssh.utils.UiTextResolver

internal val testUiTextResolver = UiTextResolver { id, _ -> "resource:$id" }
