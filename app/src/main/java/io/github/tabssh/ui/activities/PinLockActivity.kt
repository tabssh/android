package io.github.tabssh.ui.activities

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.pairing.PairingDecryptor
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.tabSSHApp
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wave 3.2 — PIN code app lock.
 *
 * Two modes selected via [EXTRA_MODE]:
 *  - "set"    — first-time setup. Asks for PIN twice; on match, stores a
 *               salted Argon2id hash (`v2:<salt>:<hash>`) in the
 *               `app_lock_pin_hash` preference and enables
 *               `app_lock_enabled = true`. Returns RESULT_OK.
 *  - "verify" — gate. Asks for PIN; on match, returns RESULT_OK. On 5
 *               failed attempts, finishes with RESULT_CANCELED (caller
 *               typically `finishAffinity()`s the app).
 *
 * Coexists with biometric — this is a *supplement*, not a replacement.
 * Biometric flows in `SecurePasswordManager` are unaffected.
 *
 * The PIN hash is salted Argon2id (per-device random salt, 64 MiB / t=3
 * via the pairing subsystem's tuned KDF) so a leaked hash — from a backup
 * or a rooted device — is not trivially rainbow-tableable the way a bare
 * unsalted SHA-256 of a 4–8 digit PIN would be. The ~1s derivation also
 * rate-limits on-device brute force, complementing the 5-attempt lockout.
 * PINs set under the old unsalted-SHA-256 scheme are upgraded transparently
 * on the next successful unlock. Every five consecutive fails arms a
 * persisted, escalating lockout window (30s doubling, capped) enforced
 * across relaunches. No PIN history / strength meter.
 */
class PinLockActivity :
    AppCompatActivity(),
    io.github.tabssh.ui.utils.AlwaysSecureScreen {

    companion object {
        private const val TAG = "PinLockActivity"
        const val EXTRA_MODE = "mode"
        const val MODE_SET = "set"
        const val MODE_VERIFY = "verify"

        // Failed-attempt counter is persisted so a brute-force attacker can't
        // simply rotate the activity (rotate device / kill task) to reset it.
        private const val PREF_PIN_FAIL_COUNT = "app_lock_pin_fail_count"
        private const val MAX_ATTEMPTS = 5

        // Escalating brute-force lockout: every MAX_ATTEMPTS consecutive fails
        // arms a lockout window (30s, doubling per window, capped at 32min).
        // The until-timestamp persists in the same prefs as the fail counter so
        // relaunching the activity cannot bypass it.
        private const val PREF_PIN_LOCKOUT_UNTIL = "app_lock_pin_lockout_until"
        private const val LOCKOUT_BASE_MS = 30_000L
        private const val LOCKOUT_MAX_MS = 32 * 60_000L

        /**
         * Constant-time comparison of two SHA-256 hex strings — short-circuit
         * equality on the PIN hash would leak whether the first byte matched
         * via timing. Strings are already fixed length (64 hex chars) so a
         * length mismatch fails fast and is not a timing concern.
         */
        private fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
            return diff == 0
        }

        fun verifyIntent(context: Context): Intent = Intent(context, PinLockActivity::class.java).putExtra(EXTRA_MODE, MODE_VERIFY)

        fun setupIntent(context: Context): Intent = Intent(context, PinLockActivity::class.java).putExtra(EXTRA_MODE, MODE_SET)

        // Storage format for the app-lock PIN hash. "v2:" is salted Argon2id
        // ("v2:<saltB64>:<hashB64>"); a bare 64-char SHA-256 hex string is the
        // legacy scheme, kept only for transparent upgrade on next unlock.
        private const val PIN_SCHEME_V2_PREFIX = "v2:"
        private const val PIN_SALT_BYTES = 16
        private const val B64_FLAGS = android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP

        private fun newSalt(): ByteArray = ByteArray(PIN_SALT_BYTES).also { SecureRandom().nextBytes(it) }

        // Salted, memory-hard Argon2id hash of [pin]. Reuses the pairing
        // subsystem's tuned Argon2id (64 MiB, t=3) — intentionally ~1s, so it
        // must run off the UI thread. Returns "v2:<saltB64>:<hashB64>".
        fun hashPinV2(pin: String, salt: ByteArray = newSalt()): String {
            val digest = PairingDecryptor.deriveKey(pin, salt)
            val saltB64 = android.util.Base64.encodeToString(salt, B64_FLAGS)
            val hashB64 = android.util.Base64.encodeToString(digest, B64_FLAGS)
            return "$PIN_SCHEME_V2_PREFIX$saltB64:$hashB64"
        }

        // Legacy unsalted single-round SHA-256 hex — verify-only, for migrating
        // PINs set before the Argon2id scheme landed.
        private fun legacyHashPin(pin: String): String = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private lateinit var app: TabSSHApplication
    private lateinit var pinInput: EditText
    private lateinit var status: TextView
    private var firstPin: String? = null
    private var attempts = 0
    private var mode: String = MODE_VERIFY

    // Guards against re-entrant submits while an Argon2id derivation (~1s) is
    // running on a background thread.
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Block screenshots of the lock screen.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        app = tabSSHApp
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_VERIFY
        // Restore the persisted failed-attempt count so a relaunch can't reset
        // the brute-force budget. MODE_SET starts fresh.
        attempts = if (mode == MODE_VERIFY) {
            app.preferencesManager.getInt(PREF_PIN_FAIL_COUNT, 0)
        } else {
            0
        }

        // Modern back-press: in MODE_VERIFY we eat the back press
        // (don't let the user dismiss the gate); otherwise let the
        // dispatcher fall through to the default Activity finish.
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (mode == MODE_VERIFY) return
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24))
            layoutParams = ViewGroup.LayoutParams(match, match)
        }

        val title = TextView(this).apply {
            text = if (mode == MODE_SET) getString(R.string.pin_lock_title_set) else getString(R.string.pin_lock_title_enter)
            textSize = 22f
            gravity = Gravity.CENTER
        }
        root.addView(title)

        status = TextView(this).apply {
            text = if (mode == MODE_SET) getString(R.string.pin_lock_status_enter_digits) else ""
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(status)

        // Views are built in code, which bypasses the Material view inflater —
        // a plain Button/EditText here renders unthemed next to the rest of the
        // app, so the Material widgets are constructed explicitly.
        pinInput = com.google.android.material.textfield.TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            gravity = Gravity.CENTER
            textSize = 28f
            hint = "••••"
            filters = arrayOf(android.text.InputFilter.LengthFilter(8))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    onSubmit()
                    true
                } else {
                    false
                }
            }
        }
        val inputField = com.google.android.material.textfield.TextInputLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(pinInput)
        }
        root.addView(inputField)

        val submit = com.google.android.material.button.MaterialButton(this).apply {
            text = if (mode == MODE_SET) getString(R.string.restore_mode_continue) else getString(R.string.pin_lock_unlock)
            layoutParams = LinearLayout.LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            }
        }
        submit.setOnClickListener { onSubmit() }
        root.addView(submit)

        if (mode == MODE_SET) {
            val cancel = com.google.android.material.button.MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = getString(R.string.cancel)
                layoutParams = LinearLayout.LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            }
            cancel.setOnClickListener {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
            root.addView(cancel)
        }

        setContentView(root)
        pinInput.requestFocus()

        if (mode == MODE_VERIFY) {
            enforceLockout()
            offerBiometricUnlock()
        }
    }

    /**
     * With "Biometric Authentication" on and a biometric enrolled, offers fingerprint/face as a
     * faster way past the PIN screen. The PIN stays available: cancelling the prompt, or a device
     * with no biometric enrolled, simply leaves the PIN entry in front of the user. Skipped while a
     * brute-force lockout window is running, so biometrics cannot sidestep it.
     */
    private fun offerBiometricUnlock() {
        if (!app.preferencesManager.isRequireBiometricForSensitive()) return
        if (lockoutRemainingMs() > 0) return
        val canUse = androidx.biometric.BiometricManager.from(this)
            .canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
        if (!canUse) return
        val prompt = androidx.biometric.BiometricPrompt(
            this,
            androidx.core.content.ContextCompat.getMainExecutor(this),
            object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                    app.preferencesManager.setInt(PREF_PIN_FAIL_COUNT, 0)
                    app.preferencesManager.setString(PREF_PIN_LOCKOUT_UNTIL, "0")
                    attempts = 0
                    app.markAppUnlocked()
                    setResult(Activity.RESULT_OK)
                    finish()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    Logger.d(TAG, "Biometric unlock not used ($errorCode): $errString")
                }
            }
        )
        prompt.authenticate(
            androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.pin_lock_biometric_title))
                .setNegativeButtonText(getString(R.string.pin_lock_biometric_use_pin))
                .setAllowedAuthenticators(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build()
        )
    }

    private fun lockoutRemainingMs(): Long {
        val until = app.preferencesManager.getString(PREF_PIN_LOCKOUT_UNTIL, "0").toLongOrNull() ?: 0L
        return until - System.currentTimeMillis()
    }

    // While a persisted lockout window is active, keep input disabled and show
    // a live countdown; re-enable input when the window expires.
    private fun enforceLockout() {
        if (lockoutRemainingMs() <= 0) return
        setBusy(true)
        lifecycleScope.launch {
            while (true) {
                val remaining = lockoutRemainingMs()
                if (remaining <= 0) break
                status.text = getString(
                    R.string.pin_lock_status_locked_out_fmt,
                    io.github.tabssh.utils.Format.duration(this@PinLockActivity, remaining)
                )
                kotlinx.coroutines.delay(1_000)
            }
            status.text = ""
            setBusy(false)
        }
    }

    private fun onSubmit() {
        if (busy) return
        // Re-check the persisted window on every submit — setBusy(false) could
        // race a clock change, and the timestamp in prefs is the ground truth.
        if (mode == MODE_VERIFY && lockoutRemainingMs() > 0) {
            enforceLockout()
            return
        }
        val pin = pinInput.text.toString().trim()
        if (pin.length !in 4..8) {
            status.text = getString(R.string.pin_lock_status_pin_length)
            return
        }
        when (mode) {
            MODE_SET -> handleSetSubmit(pin)
            MODE_VERIFY -> handleVerifySubmit(pin)
        }
    }

    // Toggle the input's interactivity while a background derivation runs.
    private fun setBusy(value: Boolean) {
        busy = value
        pinInput.isEnabled = !value
    }

    private fun handleSetSubmit(pin: String) {
        if (firstPin == null) {
            firstPin = pin
            pinInput.setText("")
            status.text = getString(R.string.pin_lock_status_confirm)
            return
        }
        if (firstPin != pin) {
            firstPin = null
            pinInput.setText("")
            status.text = getString(R.string.pin_lock_status_mismatch)
            return
        }
        // Match — derive the salted Argon2id hash off the UI thread (~1s),
        // then persist. Also reset the failed-attempt counter; setting a new
        // PIN should give the user a full retry budget on next unlock.
        setBusy(true)
        status.text = getString(R.string.pin_lock_status_saving)
        lifecycleScope.launch {
            val stored = withContext(Dispatchers.Default) { hashPinV2(pin) }
            app.preferencesManager.setAppLockPinHash(stored)
            app.preferencesManager.setAppLockEnabled(true)
            app.preferencesManager.setInt(PREF_PIN_FAIL_COUNT, 0)
            app.preferencesManager.setString(PREF_PIN_LOCKOUT_UNTIL, "0")
            setBusy(false)
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.pin_lock_toast_pin_set), Snackbar.LENGTH_SHORT).show()
            Logger.i(TAG, "PIN configured")
            app.markAppUnlocked()
            setResult(Activity.RESULT_OK)
            finish()
        }
    }

    private fun handleVerifySubmit(pin: String) {
        val expected = app.preferencesManager.getAppLockPinHash()
        if (expected.isBlank()) {
            // App lock is on but no hash is stored — the lock cannot be
            // satisfied by anyone, so it is not a lock. Previously this just
            // waved the caller through while leaving app_lock_enabled set, so
            // the UI kept claiming the app was locked and every later launch
            // silently bypassed. Clear the flag instead: the user is let in
            // (no soft-brick) and Settings now honestly shows the lock off.
            Logger.w(TAG, "Verify mode without a stored hash — disabling app lock")
            app.preferencesManager.setAppLockEnabled(false)
            app.preferencesManager.setInt(PREF_PIN_FAIL_COUNT, 0)
            app.markAppUnlocked()
            setResult(Activity.RESULT_OK)
            finish()
            return
        }
        // Derive/compare off the UI thread (Argon2id is intentionally ~1s).
        setBusy(true)
        status.text = getString(R.string.pin_lock_status_checking)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.Default) { verifyPin(pin, expected) }
            setBusy(false)
            if (ok) {
                // Successful unlock clears the persisted fail counter and any
                // armed lockout window so a future session starts fresh.
                app.preferencesManager.setInt(PREF_PIN_FAIL_COUNT, 0)
                app.preferencesManager.setString(PREF_PIN_LOCKOUT_UNTIL, "0")
                attempts = 0
                app.markAppUnlocked()
                setResult(Activity.RESULT_OK)
                finish()
                return@launch
            }
            // Persist the attempt counter so killing/relaunching the activity
            // does not reset the brute-force budget — load → increment → store
            // on every failed entry.
            val persisted = app.preferencesManager.getInt(PREF_PIN_FAIL_COUNT, 0) + 1
            app.preferencesManager.setInt(PREF_PIN_FAIL_COUNT, persisted)
            attempts = persisted
            pinInput.setText("")
            if (attempts % MAX_ATTEMPTS == 0) {
                // Arm the escalating lockout window: 30s after the first five
                // fails, doubling per window (capped), persisted so a relaunch
                // lands straight back in the countdown.
                val step = attempts / MAX_ATTEMPTS
                val duration = (LOCKOUT_BASE_MS shl (step - 1).coerceAtMost(6))
                    .coerceAtMost(LOCKOUT_MAX_MS)
                app.preferencesManager.setString(
                    PREF_PIN_LOCKOUT_UNTIL,
                    (System.currentTimeMillis() + duration).toString()
                )
                status.text = getString(R.string.pin_lock_status_too_many_attempts)
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.pin_lock_toast_too_many_attempts_closing), Snackbar.LENGTH_LONG).show()
                finishAffinity()
                return@launch
            }
            status.text = getString(R.string.pin_lock_status_incorrect, MAX_ATTEMPTS - (attempts % MAX_ATTEMPTS))
        }
    }

    // Verify [pin] against the [stored] hash. Handles both the salted Argon2id
    // "v2:" scheme and the legacy unsalted SHA-256 hex, transparently upgrading
    // a matched legacy hash to Argon2id in place. Runs on a background thread.
    private fun verifyPin(pin: String, stored: String): Boolean {
        if (stored.startsWith(PIN_SCHEME_V2_PREFIX)) {
            val parts = stored.removePrefix(PIN_SCHEME_V2_PREFIX).split(":")
            if (parts.size != 2) return false
            val salt = try {
                android.util.Base64.decode(parts[0], B64_FLAGS)
            } catch (_: IllegalArgumentException) {
                return false
            }
            val candidate = hashPinV2(pin, salt)
            return constantTimeEquals(candidate, stored)
        }
        // Legacy unsalted SHA-256 — verify, then upgrade the stored hash to the
        // salted Argon2id scheme so the weak form is never persisted again.
        if (constantTimeEquals(legacyHashPin(pin), stored)) {
            app.preferencesManager.setAppLockPinHash(hashPinV2(pin))
            return true
        }
        return false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
}
