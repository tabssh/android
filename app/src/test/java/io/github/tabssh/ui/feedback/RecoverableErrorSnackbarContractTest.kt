package io.github.tabssh.ui.feedback

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoverableErrorSnackbarContractTest {
    @Test
    fun recoverableFailureMessagesDoNotUseToast() {
        val errorResources = mapOf(
            "app/src/main/java/io/github/tabssh/ui/fragments/CloudAccountsFragment.kt" to listOf(
                "cloud_no_file_selected",
                "cloud_config_read_failed",
                "cloud_key_read_failed",
                "cloud_token_missing",
                "cloud_manager_toast_unknown_provider"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/AuthSshFragment.kt" to listOf(
                "identity_name_username_required",
                "identity_no_connections_available",
                "identity_no_connections_selected",
                "identity_apply_failed_fmt"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/AuthKeysFragment.kt" to listOf(
                "identity_read_public_key_failed_toast",
                "identity_read_key_export_failed_toast"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/containers/ContainerVolumesFragment.kt" to listOf(
                "container_error_name_required",
                "container_error_name_format",
                "container_error_driver_format"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/containers/ContainerNetworksFragment.kt" to listOf(
                "container_error_name_required",
                "container_error_name_format",
                "container_error_driver_format"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/containers/ContainerSnapshotsFragment.kt" to listOf(
                "container_error_instance_required",
                "container_error_name_required",
                "container_error_name_format"
            ),
            "app/src/main/java/io/github/tabssh/ui/fragments/containers/ContainerUpdatesFragment.kt" to listOf(
                "container_updates_settings_save_failed",
                "container_updates_check_failed"
            ),
            "app/src/main/java/io/github/tabssh/ui/dialogs/RegistryCredentialDialog.kt" to listOf(
                "container_registry_verify_failed_fmt",
                "container_registry_save_failed",
                "container_registry_delete_failed"
            ),
            "app/src/main/java/io/github/tabssh/ui/dialogs/TextImportDialog.kt" to listOf(
                "text_import_clipboard_empty",
                "text_import_empty_error"
            ),
            "app/src/main/java/io/github/tabssh/ui/activities/LinkHandlerActivity.kt" to listOf(
                "link_handler_invalid_link", "link_handler_could_not_parse", "virt_viewer_unreadable_file",
                "jnlp_unreadable_file", "main_quick_connect_error_enter_hostname", "jnlp_invalid_port",
                "virt_viewer_max_tabs", "virt_viewer_vnc_tls_only", "virt_viewer_password_required"
            ),
            "app/src/main/java/io/github/tabssh/ui/activities/ProxmoxManagerActivity.kt" to listOf(
                "proxmox_snapshot_name_invalid",
                "xcpng_error_create_snapshot",
                "xcpng_error_revert",
                "xcpng_error_delete_snapshot",
                "hypervisor_error_prefix_fmt"
            ),
            "app/src/main/java/io/github/tabssh/ui/activities/OciManagerActivity.kt" to listOf(
                "hypervisor_not_connected_wait",
                "oci_error_no_public_ip",
                "oci_error_unusable_address"
            ),
            "app/src/main/java/io/github/tabssh/ui/activities/SingleContainerConfigEditorActivity.kt" to listOf(
                "container_run_error_image",
                "container_run_error_name",
                "container_run_container_not_found",
                "error_mapper_generic"
            )
        )

        errorResources.forEach { (path, resources) ->
            val source = projectFile(path).readText()
            resources.forEach { resource ->
                val toastCalls = toastCalls(source)
                assertFalse("$path shows $resource in a Toast", toastCalls.any { resource in it })
            }
        }
    }

    @Test
    fun linkHandlerUsesBlockingDialogsForInvalidInputAndUnreadableFiles() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/LinkHandlerActivity.kt").readText()
        listOf(
            "link_handler_invalid_link",
            "link_handler_could_not_parse",
            "virt_viewer_unreadable_file",
            "jnlp_unreadable_file",
            "virt_viewer_max_tabs"
        ).forEach { resource ->
            assertTrue("$resource should use the blocking input dialog", "showInvalidInput(R.string.$resource)" in source)
        }
    }

    private fun toastCalls(source: String): List<String> {
        val calls = mutableListOf<String>()
        val token = "Toast.makeText("
        var searchFrom = 0
        while (true) {
            val start = source.indexOf(token, searchFrom)
            if (start < 0) return calls
            val open = source.indexOf('(', start)
            var depth = 0
            var inString = false
            var escaped = false
            var close = -1
            for (index in open until source.length) {
                val char = source[index]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (char == '\\') {
                        escaped = true
                    } else if (char == '"') {
                        inString = false
                    }
                    continue
                }
                when (char) {
                    '"' -> inString = true

                    '(' -> depth++

                    ')' -> {
                        depth--
                        if (depth == 0) {
                            close = index
                            break
                        }
                    }
                }
            }
            check(close >= 0) { "Unclosed Toast call" }
            calls += source.substring(start, close + 1)
            searchFrom = close + 1
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
