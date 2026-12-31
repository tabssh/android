package io.github.tabssh.utils

import android.content.Context
import androidx.annotation.StringRes

/** Resolves user-facing string resources using an explicitly owned context. */
fun interface UiTextResolver {
    fun resolve(@StringRes id: Int, vararg args: Any?): String
}

/** Creates a resolver that retains only the application context. */
fun Context.createUiTextResolver(): UiTextResolver {
    val appContext = applicationContext ?: this
    return UiTextResolver { id, args -> appContext.localized(id, *args) }
}

/** Resolves a string without exposing Android resource access to the caller. */
fun UiTextResolver.uiText(@StringRes id: Int, vararg args: Any?): String = resolve(id, *args)
