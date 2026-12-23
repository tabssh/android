package io.github.tabssh.ssh.connection

import android.content.Context
import androidx.annotation.StringRes
import com.jcraft.jsch.JSchException
import io.github.tabssh.R
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.Format
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * What went wrong, independent of the language the title is shown in
 */
enum class SSHErrorKind(@StringRes val titleRes: Int, val isAuth: Boolean = false) {
    CLOSED(R.string.ssh_err_title_closed),
    TIMEOUT(R.string.ssh_err_title_timeout),
    UNKNOWN_HOST(R.string.ssh_err_title_unknown_host),
    REFUSED(R.string.ssh_err_title_refused),
    NO_ROUTE(R.string.ssh_err_title_no_route),
    NETWORK(R.string.ssh_err_title_network),
    HOST_KEY(R.string.ssh_err_title_host_key),
    TOO_MANY_AUTH(R.string.ssh_err_title_too_many_auth, isAuth = true),
    SESSION_CLOSED(R.string.ssh_err_title_session_closed),
    PASSPHRASE(R.string.ssh_err_title_passphrase),
    KEY_REJECTED(R.string.ssh_err_title_key_rejected),
    AUTH_METHOD(R.string.ssh_err_title_auth_method, isAuth = true),
    AUTH_FAILED(R.string.ssh_err_title_auth_failed, isAuth = true),
    ALGORITHM(R.string.ssh_err_title_algorithm),
    SSH(R.string.ssh_err_title_ssh),
    PROXY(R.string.ssh_err_title_proxy),
    SSH_CONNECTION(R.string.ssh_err_title_ssh_connection),
    UNKNOWN(R.string.ssh_err_title_unknown)
}

/**
 * Detailed error information for SSH connection failures
 */
data class SSHConnectionErrorInfo(
    val kind: SSHErrorKind,
    val errorType: String,
    val userMessage: String,
    val technicalDetails: String,
    val possibleSolutions: List<String>,
    val exception: Exception?
)

/**
 * Turns a connection exception into the text the error dialog shows.
 *
 * [route] describes the proxy or jump host in use and [keyRefused] is true when the stored key
 * was offered and there is no password to fall back on.
 */
class SSHErrorClassifier(
    private val context: Context,
    private val profile: ConnectionProfile,
    private val loginUser: String,
    private val route: () -> String,
    private val keyRefused: Boolean
) {

    fun classify(error: Exception): SSHConnectionErrorInfo = classify(error, error, depth = 0)

    /**
     * Matches [effective], starting from [original] and following `.cause` so a JSch-wrapped
     * timeout or resolver error reaches its own branch. [original] stays in the technical details
     * and [depth] bounds the unwrap against a cyclic cause chain.
     */
    private fun classify(effective: Exception, original: Exception, depth: Int): SSHConnectionErrorInfo = when (effective) {
        is AuthDroppedException -> info(
            SSHErrorKind.CLOSED,
            text(R.string.ssh_err_msg_closed, profile.host, profile.port),
            details(original, target(), message(effective)),
            listOf(solution(R.string.ssh_err_sol_retry_busy), solution(R.string.ssh_err_sol_grace_time)),
            original
        )

        is SocketTimeoutException -> info(
            SSHErrorKind.TIMEOUT,
            text(R.string.ssh_err_msg_timeout, profile.host, profile.port, timeout()),
            details(
                original,
                exceptionName(effective),
                target(),
                text(R.string.ssh_err_detail_timeout, timeout()),
                text(R.string.ssh_err_detail_proxy, route()),
                // The knock sequence is the shared secret that opens the firewall, so only
                // the fact that knocking is configured is reported
                if (profile.portKnockEnabled == true) text(R.string.ssh_err_detail_knock) else null
            ),
            listOf(
                solution(R.string.ssh_err_sol_server_running),
                solution(R.string.ssh_err_sol_verify_address),
                solution(R.string.ssh_err_sol_port_blocked, profile.port),
                solution(R.string.ssh_err_sol_increase_timeout),
                solution(R.string.ssh_err_sol_check_network),
                solution(R.string.ssh_err_sol_knock_sequence)
            ),
            original
        )

        is UnknownHostException -> unknownHost(
            effective,
            original,
            listOf(
                solution(R.string.ssh_err_sol_spelling),
                solution(R.string.ssh_err_sol_use_ip),
                solution(R.string.ssh_err_sol_dns),
                solution(R.string.ssh_err_sol_internet),
                solution(R.string.ssh_err_sol_test_hostname)
            )
        )

        is ConnectException -> refused(
            effective,
            original,
            listOf(
                solution(R.string.ssh_err_sol_ssh_running_port, profile.port),
                solution(R.string.ssh_err_sol_firewall_blocking),
                solution(R.string.ssh_err_sol_default_port),
                solution(R.string.ssh_err_sol_not_accepting),
                solution(R.string.ssh_err_sol_other_device)
            )
        )

        is NoRouteToHostException -> info(
            SSHErrorKind.NO_ROUTE,
            text(R.string.ssh_err_msg_no_route, profile.host, profile.port),
            details(original, exceptionName(effective), target(), message(effective)),
            listOf(
                solution(R.string.ssh_err_sol_reachable),
                solution(R.string.ssh_err_sol_subnet),
                solution(R.string.ssh_err_sol_switch_network),
                solution(R.string.ssh_err_sol_vpn_connected)
            ),
            original
        )

        is SocketException -> info(
            SSHErrorKind.NETWORK,
            text(R.string.ssh_err_msg_network, effective.message.orEmpty()),
            details(original, exceptionName(effective), target(), message(effective)),
            listOf(
                solution(R.string.ssh_err_sol_check_network),
                solution(R.string.ssh_err_sol_switch_network),
                solution(R.string.ssh_err_sol_dropped),
                solution(R.string.ssh_err_sol_proxy_interfering),
                solution(R.string.ssh_err_sol_restart_network)
            ),
            original
        )

        is JSchException -> classifyJsch(effective, original, depth)

        is JumpHostException -> info(
            SSHErrorKind.PROXY,
            effective.message.orEmpty(),
            details(
                original,
                exceptionName(effective),
                target(),
                text(R.string.ssh_err_detail_proxy, route()),
                message(effective),
                causedBy(effective)
            ),
            listOf(
                solution(R.string.ssh_err_sol_jump_reachable),
                solution(R.string.ssh_err_sol_jump_key),
                solution(R.string.ssh_err_sol_proxy_config),
                solution(R.string.ssh_err_sol_jump_direct)
            ),
            original
        )

        is SSHException -> info(
            SSHErrorKind.SSH_CONNECTION,
            effective.message.orEmpty(),
            details(original, exceptionName(effective), target(), message(effective), causedBy(effective)),
            listOf(
                solution(R.string.ssh_err_sol_review_settings),
                solution(R.string.ssh_err_sol_server_access),
                solution(R.string.ssh_err_sol_standard_tools),
                solution(R.string.ssh_err_sol_permissions),
                solution(R.string.ssh_err_sol_debug_details)
            ),
            original
        )

        else -> unwrap(effective, original, depth) ?: info(
            SSHErrorKind.UNKNOWN,
            effective.message ?: text(R.string.ssh_err_msg_unexpected),
            details(original, exceptionName(effective), target(), message(effective)),
            listOf(
                solution(R.string.ssh_err_sol_restart_app),
                solution(R.string.ssh_err_sol_memory),
                solution(R.string.ssh_err_sol_clear_cache),
                solution(R.string.ssh_err_sol_report_logs),
                solution(R.string.ssh_err_sol_other_way)
            ),
            original
        )
    }

    private fun classifyJsch(effective: JSchException, original: Exception, depth: Int): SSHConnectionErrorInfo {
        val msg = effective.message.orEmpty()
        fun has(vararg parts: String) = parts.any { msg.contains(it, ignoreCase = true) }
        val plain = { details(original, exceptionName(effective), target(), message(effective)) }
        val withAuthType = {
            details(original, exceptionName(effective), target(), authType(), message(effective))
        }
        return when {
            has("HostKey has been changed", "host key", "UnknownHostKey") -> info(
                SSHErrorKind.HOST_KEY,
                text(R.string.ssh_err_msg_host_key, profile.host, profile.port),
                plain(),
                listOf(
                    solution(R.string.ssh_err_sol_mitm),
                    solution(R.string.ssh_err_sol_verify_host_key),
                    solution(R.string.ssh_err_sol_remove_key),
                    solution(R.string.ssh_err_sol_do_not_proceed)
                ),
                original
            )

            has("Too many authentication failures") -> info(
                SSHErrorKind.TOO_MANY_AUTH,
                text(R.string.ssh_err_msg_too_many_auth),
                withAuthType(),
                listOf(
                    solution(R.string.ssh_err_sol_max_auth_tries),
                    solution(R.string.ssh_err_sol_remove_keys),
                    solution(R.string.ssh_err_sol_correct_secret),
                    solution(R.string.ssh_err_sol_server_logs_reject)
                ),
                original
            )

            has("session is down", "channel is not opened", "SSH_MSG_DISCONNECT") -> info(
                SSHErrorKind.SESSION_CLOSED,
                text(R.string.ssh_err_msg_session_closed),
                plain(),
                listOf(
                    solution(R.string.ssh_err_sol_idle_timeout),
                    solution(R.string.ssh_err_sol_server_logs_terminated),
                    solution(R.string.ssh_err_sol_under_load),
                    solution(R.string.ssh_err_sol_reconnect)
                ),
                original
            )

            has("invalid privatekey") -> info(
                SSHErrorKind.PASSPHRASE,
                text(R.string.ssh_err_msg_passphrase),
                details(original, exceptionName(effective), target(), keyId(), message(effective)),
                listOf(
                    solution(R.string.ssh_err_sol_reenter_passphrase),
                    solution(R.string.ssh_err_sol_correct_key),
                    solution(R.string.ssh_err_sol_reimport_passphrase)
                ),
                original
            )

            // The usual cause: the server refused the stored key and the connection has no saved
            // password, so every other method the server offered had nothing to send
            has("Auth cancel", "no methods available") -> info(
                if (keyRefused) SSHErrorKind.KEY_REJECTED else SSHErrorKind.AUTH_METHOD,
                text(if (keyRefused) R.string.ssh_err_msg_key_rejected else R.string.ssh_err_msg_auth_method),
                withAuthType(),
                if (keyRefused) {
                    listOf(
                        solution(R.string.ssh_err_sol_add_public_key, loginUser),
                        solution(R.string.ssh_err_sol_trusted_key),
                        solution(R.string.ssh_err_sol_save_password)
                    )
                } else {
                    listOf(
                        solution(R.string.ssh_err_sol_sshd_auth),
                        solution(R.string.ssh_err_sol_other_auth_type),
                        solution(R.string.ssh_err_sol_method_allowed)
                    )
                },
                original
            )

            has("Auth fail") -> authFailed(effective, original)

            has("Connection refused") -> refused(
                effective,
                original,
                listOf(
                    solution(R.string.ssh_err_sol_systemctl),
                    solution(R.string.ssh_err_sol_firewall_port, profile.port),
                    solution(R.string.ssh_err_sol_default_port),
                    solution(R.string.ssh_err_sol_not_accepting),
                    solution(R.string.ssh_err_sol_sshd_users)
                )
            )

            // Fallback for a wrapped resolver error that carries no .cause and only names the class
            has("UnknownHostException") -> unknownHost(
                effective,
                original,
                listOf(
                    solution(R.string.ssh_err_sol_spelling),
                    solution(R.string.ssh_err_sol_use_ip),
                    solution(R.string.ssh_err_sol_dns),
                    solution(R.string.ssh_err_sol_internet)
                )
            )

            has("Algorithm") -> info(
                SSHErrorKind.ALGORITHM,
                text(R.string.ssh_err_msg_algorithm),
                plain(),
                listOf(
                    solution(R.string.ssh_err_sol_deprecated_algorithms),
                    solution(R.string.ssh_err_sol_legacy_algorithms),
                    solution(R.string.ssh_err_sol_update_server),
                    solution(R.string.ssh_err_sol_sshd_ciphers),
                    solution(R.string.ssh_err_sol_upgrade_version)
                ),
                original
            )

            else -> unwrap(effective, original, depth) ?: info(
                SSHErrorKind.SSH,
                effective.message ?: text(R.string.ssh_err_msg_unexpected),
                plain(),
                listOf(
                    solution(R.string.ssh_err_sol_check_parameters),
                    solution(R.string.ssh_err_sol_command_line),
                    solution(R.string.ssh_err_sol_auth_log),
                    solution(R.string.ssh_err_sol_debug_logging),
                    solution(R.string.ssh_err_sol_report)
                ),
                original
            )
        }
    }

    private fun authFailed(effective: Exception, original: Exception): SSHConnectionErrorInfo {
        val usesKey = profile.authType == AuthType.PUBLIC_KEY.name
        return info(
            SSHErrorKind.AUTH_FAILED,
            text(R.string.ssh_err_msg_auth_failed, loginUser, profile.host),
            details(
                original,
                exceptionName(effective),
                target(),
                authType(),
                message(effective),
                if (usesKey) keyId() else null
            ),
            if (usesKey) {
                listOf(
                    solution(R.string.ssh_err_sol_key_authorized),
                    solution(R.string.ssh_err_sol_authorized_keys),
                    solution(R.string.ssh_err_sol_key_pair),
                    solution(R.string.ssh_err_sol_try_password),
                    solution(R.string.ssh_err_sol_check_passphrase),
                    solution(R.string.ssh_err_sol_key_types)
                )
            } else {
                listOf(
                    solution(R.string.ssh_err_sol_credentials),
                    solution(R.string.ssh_err_sol_user_exists),
                    solution(R.string.ssh_err_sol_account_locked),
                    solution(R.string.ssh_err_sol_try_key),
                    solution(R.string.ssh_err_sol_server_logs_auth),
                    solution(R.string.ssh_err_sol_other_method)
                )
            },
            original
        )
    }

    private fun refused(effective: Exception, original: Exception, solutions: List<String>) = info(
        SSHErrorKind.REFUSED,
        text(R.string.ssh_err_msg_refused, profile.host, profile.port),
        details(original, exceptionName(effective), target(), message(effective)),
        solutions,
        original
    )

    private fun unknownHost(effective: Exception, original: Exception, solutions: List<String>) = info(
        SSHErrorKind.UNKNOWN_HOST,
        text(R.string.ssh_err_msg_unknown_host, profile.host),
        details(
            original,
            exceptionName(effective),
            text(R.string.ssh_err_detail_hostname, profile.host),
            text(R.string.ssh_err_detail_port, profile.port),
            message(effective)
        ),
        solutions,
        original
    )

    private fun unwrap(effective: Exception, original: Exception, depth: Int): SSHConnectionErrorInfo? {
        val next = effective.cause as? Exception
        if (depth >= MAX_CAUSE_DEPTH || next == null || next === effective) return null
        return classify(next, original, depth + 1)
    }

    private fun info(
        kind: SSHErrorKind,
        userMessage: String,
        technicalDetails: String,
        solutions: List<String>,
        original: Exception
    ) = SSHConnectionErrorInfo(kind, text(kind.titleRes), userMessage, technicalDetails, solutions, original)

    private fun details(original: Exception, vararg lines: String?) = buildString {
        lines.filterNotNull().forEach { appendLine(it) }
        appendLine(text(R.string.terminal_error_stack_trace_label))
        appendLine(original.stackTraceToString())
    }

    private fun exceptionName(error: Exception) = text(R.string.terminal_error_exception_fmt, error.javaClass.simpleName)

    private fun message(error: Exception) = text(R.string.terminal_error_message_fmt, error.message)

    private fun target() = text(R.string.ssh_err_detail_target, "$loginUser@${profile.host}:${profile.port}")

    private fun authType() = text(R.string.ssh_err_detail_auth_type, profile.authType)

    private fun keyId() = text(R.string.ssh_err_detail_key_id, profile.keyId ?: text(R.string.ssh_err_detail_no_key))

    private fun causedBy(error: Exception) = error.cause?.let {
        text(R.string.ssh_err_detail_caused_by) + "\n" + it.javaClass.simpleName + ": " + it.message
    }

    private fun timeout() = Format.duration(context, profile.connectTimeout * MILLIS_PER_SECOND)

    private fun solution(@StringRes id: Int, vararg args: Any) = BULLET + text(id, *args)

    private fun text(@StringRes id: Int, vararg args: Any?): String = context.getString(id, *args)

    companion object {
        const val BULLET = "• "
        private const val MAX_CAUSE_DEPTH = 5
        private const val MILLIS_PER_SECOND = 1000L
    }
}
