package io.github.tabssh.utils

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat

/**
 * This context with the language picked in the app. Below API 33 only activities get that language,
 * so services, workers and the application context would otherwise show the system one.
 */
fun Context.localized(): Context = ContextCompat.getContextForLanguage(this)

fun Context.localized(@StringRes id: Int, vararg args: Any?): String = localized().getString(id, *args)

fun Context.localizedQuantity(@PluralsRes id: Int, quantity: Int, vararg args: Any?): String = localized().resources.getQuantityString(id, quantity, *args)
