package io.github.tabssh.utils

import androidx.annotation.StringRes
import io.github.tabssh.TabSSHApplication

/**
 * A message for the user from code that holds no Context, in the language picked in the app. Without a running
 * application, as in a plain JVM test, it names the resource and its arguments instead.
 */
fun uiText(@StringRes id: Int, vararg args: Any?): String = TabSSHApplication.instanceOrNull()?.localized(id, *args)
    ?: "string/$id ${args.joinToString()}".trim()
