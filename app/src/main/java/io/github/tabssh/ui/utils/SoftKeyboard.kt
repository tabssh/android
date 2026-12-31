package io.github.tabssh.ui.utils

import android.os.Build
import android.view.View
import android.view.inputmethod.InputMethodManager

/** Show the IME explicitly while retaining legacy behavior on Android 24–36. */
internal fun InputMethodManager.showSoftInputExplicitly(view: View): Boolean = if (Build.VERSION.SDK_INT >= 37) {
    showSoftInput(view, 0)
} else {
    showSoftInputForcedCompat(view)
}

@Suppress("DEPRECATION")
private fun InputMethodManager.showSoftInputForcedCompat(view: View): Boolean = showSoftInput(view, InputMethodManager.SHOW_FORCED)
