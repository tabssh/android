package io.github.tabssh.ui.utils

import android.os.Build
import android.view.View
import android.view.ViewGroup

/**
 * With a hardware keyboard, Android draws its default focus highlight over whichever view holds focus. On a list or a
 * scrolling form that washes out the whole screen, so containers get none; their items keep their own indicator.
 */
object ContainerFocusHighlight {

    /** True for a group that only holds or scrolls content; a clickable row or card is an item, not a container. */
    fun isContainer(view: View): Boolean = view is ViewGroup && !view.isClickable && !view.isLongClickable

    /** Watch focus under [root] and drop the highlight from any container as it takes focus. */
    fun suppressUnder(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
            if (focused != null && isContainer(focused)) focused.defaultFocusHighlightEnabled = false
        }
    }
}
