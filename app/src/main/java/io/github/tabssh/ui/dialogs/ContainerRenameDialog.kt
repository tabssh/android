package io.github.tabssh.ui.dialogs

import android.app.AlertDialog
import android.content.Context
import android.view.LayoutInflater
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import io.github.tabssh.R
import io.github.tabssh.ui.utils.ContainerNames
import io.github.tabssh.ui.utils.ContainerText

/**
 * Rename prompt for a container. Validation only —
 * the caller performs the actual transport rename.
 */
object ContainerRenameDialog {

    /** Prompt for a new name, pre-filled with [currentName]. */
    fun show(context: Context, currentName: String, onRename: (String) -> Unit) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_rename, null)
        val editName = view.findViewById<TextInputEditText>(R.id.edit_name)
        // The pre-fill comes from the daemon; a control or bidi character in it
        // would otherwise be edited back into the new name.
        val safeCurrent = ContainerText.display(currentName, ContainerNames.MAX_NAME_LENGTH)
        editName.setText(safeCurrent)
        editName.setSelection(safeCurrent.length)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.container_rename_title)
            .setView(view)
            .setPositiveButton(R.string.container_action_rename, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newName = editName.text?.toString()?.trim().orEmpty()
            // The new name becomes a `docker rename` argument — enforce the
            // daemon's own grammar before it reaches the transport.
            val error = when {
                newName.isEmpty() || newName == safeCurrent -> R.string.container_rename_error
                !ContainerNames.isValidResourceName(newName) -> R.string.container_error_name_format
                else -> null
            }
            if (error != null) {
                com.google.android.material.snackbar.Snackbar.make(
                    view,
                    error,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            } else {
                dialog.dismiss()
                onRename(newName)
            }
        }
    }
}
