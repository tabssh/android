package io.github.tabssh.crypto.storage

import android.content.Context
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Single source of truth for hypervisor (Proxmox / XCP-ng / Xen Orchestra
 * / VMware) credentials — keeps them in `SecurePasswordManager` (Keystore-
 * backed prefs). The `hypervisors` table has no password column at all as
 * of schema v14; nothing here ever writes a secret to the database.
 *
 * Keystore alias namespace: `hypervisor_${id}`. Mirrors the cloud-account
 * pattern (`cloud_token_${id}`) so future audit greps find both with the
 * same regex shape.
 */
object HypervisorPasswordStore {
    private const val TAG = "HypervisorPwdStore"
    private const val KEY_PREFIX = "hypervisor_"
    private const val ACCOUNT_KEY_PREFIX = "hypervisor_account_"
    const val OCI_KEY_ACCOUNT_PREFIX = "oci_private_key_account_"
    const val OCI_PASS_ACCOUNT_PREFIX = "oci_passphrase_account_"

    private fun aliasFor(id: Long): String = "$KEY_PREFIX$id"
    private fun accountAliasFor(id: Long): String = "$ACCOUNT_KEY_PREFIX$id"

    /**
     * Resolved credentials a hypervisor client uses for one connection.
     * Either an account-backed reuse, or the per-host inline fields.
     */
    data class Credentials(
        val username: String,
        val password: String,
        val realm: String?,
        val authType: String = "password"
    )

    /**
     * Resolve the effective username/password/realm for a hypervisor
     * profile, accounting for an optional linked `HypervisorAccount`.
     *
     * Resolution rules (mirrors the kdoc on `HypervisorProfile.accountId`):
     *   * `profile.accountId == null` (or account row missing):
     *     fall back to per-host `username` + Keystore password under
     *     `hypervisor_${profile.id}` + per-host `realm`.
     *   * `profile.accountId != null` (and account exists):
     *     use `account.username` + Keystore password under
     *     `hypervisor_account_${account.id}`. Realm: profile.realm wins
     *     if non-blank (per-host override), else account.realm.
     *
     * Carry-over draining on the per-host path is preserved —
     * `retrieve(profile)` is still called in that branch.
     */
    suspend fun resolveCredentials(context: Context, profile: HypervisorProfile): Credentials = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication
            ?: return@withContext Credentials(profile.username, "", profile.realm, profile.authType)
        val accountId = profile.accountId
        if (accountId != null) {
            val account = try {
                app.database.hypervisorAccountDao().getById(accountId)
            } catch (e: Exception) {
                Logger.w(TAG, "hypervisorAccountDao.getById($accountId) threw — falling back to per-host", e)
                null
            }
            if (account != null) {
                val pw = retrieveAccountPassword(context, account.id) ?: ""
                val realm = profile.realm?.takeIf { it.isNotBlank() } ?: account.realm
                return@withContext Credentials(account.username, pw, realm, account.authType)
            }
            Logger.w(TAG, "accountId=$accountId set but row not found — using per-host inline credentials")
        }
        Credentials(profile.username, retrieve(context, profile), profile.realm, profile.authType)
    }

    /** Fetch a stored account password from the Keystore. Returns null
     *  if nothing is stored — caller may want to prompt. */
    suspend fun retrieveAccountPassword(context: Context, accountId: Long): String? = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext null
        try {
            app.securePasswordManager.retrievePassword(accountAliasFor(accountId))
        } catch (e: Exception) {
            Logger.w(TAG, "retrieveAccountPassword($accountId) threw", e)
            null
        }
    }

    /** Persist an account password to the Keystore. Returns Keystore-write success. */
    suspend fun storeAccountPassword(context: Context, accountId: Long, password: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext false
        try {
            app.securePasswordManager.storePassword(
                accountAliasFor(accountId),
                password,
                SecurePasswordManager.StorageLevel.ENCRYPTED
            )
        } catch (e: Exception) {
            Logger.w(TAG, "storeAccountPassword($accountId) threw", e)
            false
        }
    }

    /** Delete the Keystore-stored account password — call from account delete. */
    suspend fun clearAccountPassword(context: Context, accountId: Long) {
        val app = context.applicationContext as? TabSSHApplication ?: return
        try {
            app.securePasswordManager.clearPassword(accountAliasFor(accountId))
        } catch (e: Exception) {
            Logger.w(TAG, "clearAccountPassword($accountId) threw", e)
        }
    }

    /**
     * Legacy schema compatibility hook. Current infrastructure TLS clients
     * do not capture certificate pins, so callers pass null and this is a
     * no-op. Keep accepting a value while old call sites are removed.
     */
    suspend fun persistCapturedPinIfAny(
        context: Context,
        profile: HypervisorProfile,
        capturedSha: String?
    ) = withContext(Dispatchers.IO) {
        val sha = capturedSha?.takeIf { it.isNotBlank() } ?: return@withContext
        if (sha.equals(profile.pinnedCertSha256, ignoreCase = true)) return@withContext
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext
        try {
            app.database.hypervisorDao().updatePinnedCertSha256(profile.id, sha)
            Logger.i(TAG, "Updated legacy certificate pin for ${profile.name} (id=${profile.id})")
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to persist captured pin for ${profile.name}", e)
        }
    }

    /**
     * Get the current password for this hypervisor from the Keystore.
     * Returns `""` if no password is stored — caller decides whether to prompt.
     */
    suspend fun retrieve(context: Context, profile: HypervisorProfile): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication
            ?: return@withContext ""
        val pm = app.securePasswordManager
        val alias = aliasFor(profile.id)

        val fromKeystore = try {
            pm.retrievePassword(alias)
        } catch (e: Exception) {
            Logger.w(TAG, "retrievePassword($alias) threw", e)
            null
        }
        fromKeystore.orEmpty()
    }

    /**
     * Persist a (possibly new) password for a hypervisor in the Keystore.
     * Returns true if the Keystore write succeeded.
     */
    suspend fun store(context: Context, id: Long, password: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication
            ?: return@withContext false
        val pm = app.securePasswordManager
        val alias = aliasFor(id)
        val ok = try {
            pm.storePassword(alias, password, SecurePasswordManager.StorageLevel.ENCRYPTED)
        } catch (e: Exception) {
            Logger.w(TAG, "storePassword($alias) threw", e)
            false
        }
        ok
    }

    /** Delete the stored password — call from hypervisor delete paths. */
    suspend fun clear(context: Context, id: Long) = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext
        try {
            app.securePasswordManager.clearPassword(aliasFor(id))
        } catch (e: Exception) {
            Logger.w(TAG, "clearPassword threw", e)
        }
    }

    // ─── OCI account-keyed Keystore operations ───────────────────────────────
    // PEM private key and passphrase stored under `oci_private_key_account_${id}`
    // / `oci_passphrase_account_${id}` — account-scoped rather than profile-
    // scoped so one identity can serve multiple OCI hypervisor profiles.

    /** Persist an OCI API private key PEM for an account. */
    suspend fun storeOciAccountKey(context: Context, accountId: Long, pem: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext false
        try {
            app.securePasswordManager.storePassword(
                "$OCI_KEY_ACCOUNT_PREFIX$accountId",
                pem,
                SecurePasswordManager.StorageLevel.ENCRYPTED
            )
        } catch (e: Exception) {
            Logger.w(TAG, "storeOciAccountKey($accountId) threw", e)
            false
        }
    }

    /**
     * Retrieve an OCI API private key PEM for an account.
     *
     * The account alias is the only alias used by this release.
     */
    suspend fun retrieveOciAccountKey(context: Context, accountId: Long): String? = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext null
        try {
            app.securePasswordManager.retrievePassword("$OCI_KEY_ACCOUNT_PREFIX$accountId")
        } catch (e: Exception) {
            Logger.w(TAG, "retrieveOciAccountKey($accountId) threw", e)
            null
        }
    }

    /** Persist an OCI API key passphrase for an account. */
    suspend fun storeOciAccountPassphrase(context: Context, accountId: Long, passphrase: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext false
        try {
            app.securePasswordManager.storePassword(
                "$OCI_PASS_ACCOUNT_PREFIX$accountId",
                passphrase,
                SecurePasswordManager.StorageLevel.ENCRYPTED
            )
        } catch (e: Exception) {
            Logger.w(TAG, "storeOciAccountPassphrase($accountId) threw", e)
            false
        }
    }

    /** Retrieve an OCI API key passphrase for an account. */
    suspend fun retrieveOciAccountPassphrase(context: Context, accountId: Long): String? = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? TabSSHApplication ?: return@withContext null
        try {
            app.securePasswordManager.retrievePassword("$OCI_PASS_ACCOUNT_PREFIX$accountId")
        } catch (e: Exception) {
            Logger.w(TAG, "retrieveOciAccountPassphrase($accountId) threw", e)
            null
        }
    }

    /** Delete all Keystore entries for an OCI account. Call from the delete path. */
    suspend fun clearOciAccountSecrets(context: Context, accountId: Long) {
        val app = context.applicationContext as? TabSSHApplication ?: return
        val pm = app.securePasswordManager
        listOf("$OCI_KEY_ACCOUNT_PREFIX$accountId", "$OCI_PASS_ACCOUNT_PREFIX$accountId").forEach { alias ->
            try {
                pm.clearPassword(alias)
            } catch (e: Exception) {
                Logger.w(TAG, "clearOciAccountSecrets($alias) threw", e)
            }
        }
    }
}
