package io.github.tabssh.ui.utils

import android.content.Context
import io.github.tabssh.R

/**
 * Localized names for the power actions the hypervisor and cloud screens pass around as wire values
 * ("start", "reboot", OCI's "SOFTSTOP"), so a toast or error never mixes an English verb into a translated sentence.
 */
object PowerActionLabels {

    /** The string resource for a wire value, or null when the action has no label of its own. */
    fun labelRes(action: String): Int? = when (action.lowercase()) {
        "start" -> R.string.power_action_label_start
        "stop" -> R.string.power_action_label_stop
        "shutdown" -> R.string.power_action_label_shutdown
        "reboot", "restart" -> R.string.power_action_label_reboot
        "reset" -> R.string.power_action_label_reset
        "softstop" -> R.string.power_action_label_soft_stop
        "softreset" -> R.string.power_action_label_soft_reset
        else -> null
    }

    /** The localized name of [action]; an unknown wire value is shown as it is. */
    fun label(context: Context, action: String): String =
        labelRes(action)?.let { context.getString(it) } ?: action
}
