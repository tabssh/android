package io.github.tabssh.ui.activities

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanIntentResult
import com.journeyapps.barcodescanner.ScanOptions
import io.github.tabssh.R
import io.github.tabssh.pairing.FailureReason
import io.github.tabssh.pairing.PairingDecryptor
import io.github.tabssh.pairing.PairingImporter
import io.github.tabssh.pairing.PairingPayload
import io.github.tabssh.pairing.PairingResult
import io.github.tabssh.ui.dialogs.DialogFields
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Pair from desktop" flow — see IDEA.md (pairing) for the spec.
 *
 * State machine:
 *
 *   onCreate
 *      ↓ (request CAMERA if not granted)
 *   launchScanner ── ZXing CaptureActivity ──┐
 *      ↓                                      │
 *   handleScanResult(scannedText)             │ user cancels → finish()
 *      ↓
 *   promptForCode
 *      ↓ (user types 6 digits)               retry up to 3× on WRONG_CODE
 *   decryptAndDecode (Argon2id, on IO)
 *      ↓
 *   showImportPreview(payload)
 *      ↓ (user confirms)
 *   importToDatabase
 *      ↓
 *   show success feedback → finish()
 *
 * The activity itself is a thin shell — most of the user-facing work
 * happens in modal dialogs.
 */
class ImportFromQrActivity : TabSSHActivity() {

    companion object {
        private const val TAG = "ImportFromQrActivity"
        private const val MAX_CODE_ATTEMPTS = 3
        private const val STATE_SCANNED_TEXT = "scanned_text"
        private const val STATE_ATTEMPTS = "code_attempts_remaining"
    }

    private lateinit var statusText: TextView
    private var scannedText: String? = null
    private var codeAttemptsRemaining = MAX_CODE_ATTEMPTS
    private var awaitingCameraSettings = false

    private val scanLauncher: ActivityResultLauncher<ScanOptions> =
        registerForActivityResult(ScanContract()) { result -> onScanFinished(result) }

    private val cameraPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchScanner() else abortWith(getString(R.string.import_qr_camera_permission_required))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_import_from_qr)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setTitle(R.string.activity_label_pair_from_desktop)
        statusText = findViewById(R.id.text_status)

        if (savedInstanceState == null) {
            ensureCameraPermissionThenScan()
        } else {
            // Rotation/recreation dismisses the modal dialogs and would leave
            // the activity idle. Restore the scanned envelope and resume at the
            // code prompt; without a scan yet, restart the scanner flow.
            scannedText = savedInstanceState.getString(STATE_SCANNED_TEXT)
            codeAttemptsRemaining = savedInstanceState.getInt(STATE_ATTEMPTS, MAX_CODE_ATTEMPTS)
            if (scannedText != null) promptForCode() else ensureCameraPermissionThenScan()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SCANNED_TEXT, scannedText)
        outState.putInt(STATE_ATTEMPTS, codeAttemptsRemaining)
    }

    override fun onResume() {
        super.onResume()
        if (awaitingCameraSettings) {
            awaitingCameraSettings = false
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) launchScanner() else abortWith(getString(R.string.import_qr_camera_permission_required))
        }
    }

    private fun ensureCameraPermissionThenScan() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchScanner()
            return
        }
        val preferences = io.github.tabssh.storage.preferences.PreferenceManager.of(this)
        when (
            io.github.tabssh.utils.PermissionRequestPolicy.action(
                shouldShowRequestPermissionRationale(Manifest.permission.CAMERA),
                preferences.wasPairingCameraPermissionRequested()
            )
        ) {
            io.github.tabssh.utils.PermissionRequestAction.OPEN_SETTINGS -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.import_qr_camera_permission_title)
                    .setMessage(R.string.import_qr_camera_permission_settings)
                    .setNegativeButton(R.string.cancel) { _, _ -> finish() }
                    .setPositiveButton(R.string.import_qr_open_settings) { _, _ ->
                        awaitingCameraSettings = true
                        openCameraPermissionSettings()
                    }
                    .show()
            }

            io.github.tabssh.utils.PermissionRequestAction.REQUEST,
            io.github.tabssh.utils.PermissionRequestAction.SHOW_RATIONALE -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.import_qr_camera_permission_title)
                    .setMessage(R.string.import_qr_camera_permission_rationale)
                    .setNegativeButton(R.string.cancel) { _, _ -> finish() }
                    .setPositiveButton(R.string.import_qr_camera_permission_continue) { _, _ ->
                        preferences.setPairingCameraPermissionRequested(true)
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                    .show()
            }
        }
    }

    private fun openCameraPermissionSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$packageName"))
        )
    }

    private fun launchScanner() {
        statusText.setText(R.string.import_qr_status_scan)
        val options = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt(getString(R.string.import_qr_scanner_prompt))
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .setBarcodeImageEnabled(false)
        scanLauncher.launch(options)
    }

    private fun onScanFinished(result: ScanIntentResult) {
        val text = result.contents
        if (text.isNullOrBlank()) {
            // User pressed back / cancelled the scanner.
            finish()
            return
        }
        scannedText = text
        Logger.d(TAG, "QR scanned, ${text.length} chars; prompting for code")
        promptForCode()
    }

    private fun promptForCode() {
        statusText.setText(R.string.import_qr_status_enter_code)

        val form = DialogFields.form(this)
        val edit = DialogFields.addText(
            form,
            getString(R.string.import_qr_code_hint),
            inputType = InputType.TYPE_CLASS_NUMBER
        ).apply {
            setSelectAllOnFocus(true)
            // Soft keyboard hint; doesn't enforce length (we validate on confirm).
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        }

        val attemptsHint = if (codeAttemptsRemaining < MAX_CODE_ATTEMPTS) {
            resources.getQuantityString(
                R.plurals.import_qr_attempts_left,
                codeAttemptsRemaining,
                codeAttemptsRemaining
            )
        } else {
            ""
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_qr_dialog_title)
            .setMessage(getString(R.string.import_qr_dialog_message) + attemptsHint)
            .setView(form.root)
            .setPositiveButton(R.string.import_qr_decrypt) { _, _ ->
                val code = edit.text.toString().trim()
                if (code.length != 6 || !code.all { it.isDigit() }) {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), R.string.import_qr_code_invalid, Snackbar.LENGTH_SHORT).show()
                    promptForCode()
                    return@setPositiveButton
                }
                runDecrypt(code)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun runDecrypt(code: String) {
        val text = scannedText ?: return abortWith(getString(R.string.import_qr_no_scan_data))
        statusText.setText(R.string.import_qr_status_decrypting)

        // Argon2id is intentionally slow (~1s on a phone). Do not run on main.
        lifecycleScope.launch(Dispatchers.Default) {
            val outcome = PairingDecryptor.decryptAndDecode(text, code)
            withContext(Dispatchers.Main) { handleDecryptResult(outcome) }
        }
    }

    private fun handleDecryptResult(outcome: PairingResult) {
        when (outcome) {
            is PairingResult.Success -> showImportPreview(outcome.payload)
            is PairingResult.Failure -> handleFailure(outcome)
        }
    }

    private fun handleFailure(failure: PairingResult.Failure) {
        Logger.w(TAG, "Pairing failed: ${failure.reason} — ${failure.message}")
        when (failure.reason) {
            FailureReason.WRONG_CODE -> {
                codeAttemptsRemaining--
                if (codeAttemptsRemaining > 0) {
                    promptForCode()
                } else {
                    showFatalError(getString(R.string.import_qr_error_too_many_attempts))
                }
            }

            FailureReason.EXPIRED ->
                showFatalError(getString(R.string.import_qr_error_expired))

            FailureReason.UNSUPPORTED_VERSION, FailureReason.UNSUPPORTED_PAYLOAD_VERSION ->
                showFatalError(getString(R.string.import_qr_error_unsupported_version))

            FailureReason.BAD_ENVELOPE, FailureReason.BAD_PAYLOAD ->
                showFatalError(getString(R.string.import_qr_error_bad_payload))

            FailureReason.INTERNAL_ERROR ->
                showFatalError(getString(R.string.error_mapper_generic))
        }
    }

    private fun showImportPreview(payload: PairingPayload) {
        statusText.setText(R.string.import_qr_status_confirm)

        val separator = getString(R.string.import_qr_list_separator)
        val deviceLine = payload.deviceLabel
            ?.let { getString(R.string.import_qr_source_device_fmt, it) }
            ?: getString(R.string.import_qr_source_desktop)
        val title = resources.getQuantityString(
            R.plurals.import_qr_preview_title,
            payload.connections.size,
            payload.connections.size,
            deviceLine
        )

        val body = StringBuilder()
        if (payload.connections.isNotEmpty()) {
            body.append(getString(R.string.import_qr_preview_connections_header))
            payload.connections.forEach { c ->
                body.append(
                    getString(
                        R.string.import_qr_preview_connection_line_fmt,
                        c.name,
                        c.username,
                        c.host,
                        c.port
                    )
                )
            }
        }
        if (payload.groups.isNotEmpty()) {
            body.append(
                getString(
                    R.string.import_qr_preview_groups_fmt,
                    payload.groups.joinToString(separator) { it.name }
                )
            )
        }
        if (payload.identities.isNotEmpty()) {
            body.append(
                getString(
                    R.string.import_qr_preview_identities_fmt,
                    payload.identities.joinToString(separator) { it.name }
                )
            )
        }
        body.append(getString(R.string.import_qr_preview_footer))

        // Wrap the body in a scrollable TextView so very large imports
        // don't push the dialog buttons off-screen.
        val message = TextView(this).apply {
            text = body.toString()
            setPadding(resources.getDimensionPixelSize(R.dimen.space_lg))
            textSize = 14f
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(message)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.menu_import) { _, _ -> runImport(payload) }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun runImport(payload: PairingPayload) {
        statusText.setText(R.string.import_qr_status_importing)
        // Rotation would recreate the activity and cancel this lifecycleScope
        // coroutine mid-insert; lock the current orientation until we finish().
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
        // Block any other interaction while DB inserts run.
        lifecycleScope.launch(Dispatchers.IO) {
            val summary = try {
                PairingImporter.import(this@ImportFromQrActivity, payload)
            } catch (e: Exception) {
                Logger.e(TAG, "Import failed", e)
                withContext(Dispatchers.Main) {
                    showFatalError(
                        getString(R.string.error_mapper_generic)
                    )
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                showImportSuccess(summary)
            }
        }
    }

    private fun showImportSuccess(summary: PairingImporter.ImportSummary) {
        val separator = getString(R.string.import_qr_list_separator)
        val parts = buildList {
            add(
                resources.getQuantityString(
                    R.plurals.import_qr_summary_connections,
                    summary.connections,
                    summary.connections
                )
            )
            if (summary.groups > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.import_qr_summary_groups,
                        summary.groups,
                        summary.groups
                    )
                )
            }
            if (summary.identities > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.import_qr_summary_identities,
                        summary.identities,
                        summary.identities
                    )
                )
            }
        }
        val msg = getString(R.string.import_qr_summary_fmt, parts.joinToString(separator))
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), msg, Snackbar.LENGTH_LONG).show()
        if (summary.skipped.isNotEmpty()) {
            Logger.w(TAG, "Skipped: ${summary.skipped.joinToString(", ")}")
        }
        // Return to caller (MainActivity) so the new connections show up live.
        setResult(RESULT_OK)
        finish()
    }

    private fun showFatalError(message: String) {
        // Issue #167 — route through DialogUtils for the Copy button. Add a
        // dismiss callback so back/outside-tap still finish()s the activity.
        io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
            this,
            getString(R.string.import_qr_failed_title),
            message,
            onDismiss = { finish() }
        )
    }

    private fun abortWith(message: String) {
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), message, Snackbar.LENGTH_LONG).show()
        finish()
    }
}
