package io.github.tabssh.hypervisor.oci

import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.StringReader
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo

/**
 * Holds an unlocked OCI API-key keypair plus its OCI-style fingerprint.
 *
 * OCI displays public keys by fingerprint = MD5(SubjectPublicKeyInfo DER),
 * formatted as colon-separated lowercase hex pairs (e.g.
 * `f1:c0:fe:...`). We round-trip imported PEMs through this fingerprint
 * to give the user "this is the right key" certainty during onboarding.
 *
 * Networking-free, Android-API-free — pure JCA + BouncyCastle so it can
 * be exercised from a unit test if we ever add one.
 */
class OciKeyMaterial private constructor(
    val privateKey: RSAPrivateKey,
    val publicKey: RSAPublicKey,
    val fingerprint: String
) {
    val keyPair: KeyPair get() = KeyPair(publicKey, privateKey)

    companion object {
        init {
            // TabSSHApplication.onCreate() installs the full external BC provider
            // at app startup. This guard is a safety net for unit tests or any
            // context where Application.onCreate() hasn't run yet.
            if (java.security.Security.getProvider("BC")
                    ?.javaClass?.name
                    ?.contains("bouncycastle") == false
            ) {
                java.security.Security.removeProvider("BC")
                java.security.Security.insertProviderAt(
                    org.bouncycastle.jce.provider.BouncyCastleProvider(),
                    1
                )
            }
        }

        /**
         * Parse a PEM-encoded RSA private key (PKCS#1 or PKCS#8, encrypted
         * or unencrypted). Returns the loaded keypair plus its OCI
         * fingerprint. `passphrase` may be null/empty when the key is
         * unencrypted; pass the user-entered passphrase for encrypted PEMs.
         *
         * Throws on parse error, wrong passphrase, or non-RSA keys.
         */
        fun fromPem(pem: String, passphrase: CharArray? = null, uiTextResolver: UiTextResolver): OciKeyMaterial {
            val parser = PEMParser(StringReader(pem))
            val obj = parser.readObject()
                ?: throw IllegalArgumentException(uiTextResolver.uiText(R.string.err_hv_oci_not_pem))
            val converter = JcaPEMKeyConverter().setProvider("BC")

            val keyPair: KeyPair = when (obj) {
                is PEMEncryptedKeyPair -> {
                    val pp = passphrase ?: throw IllegalArgumentException(
                        uiTextResolver.uiText(R.string.err_hv_oci_passphrase)
                    )
                    val decryptor = JcePEMDecryptorProviderBuilder()
                        .setProvider("BC").build(pp)
                    converter.getKeyPair(obj.decryptKeyPair(decryptor))
                }

                is PEMKeyPair -> try {
                    converter.getKeyPair(obj)
                } catch (e: Exception) {
                    Logger.w("OciKeyMaterial", "Failed to convert PEM keypair: ${e.message}")
                    throw IllegalArgumentException(uiTextResolver.uiText(R.string.err_hv_oci_load_failed, e.message), e)
                }

                is PKCS8EncryptedPrivateKeyInfo -> {
                    val pp = passphrase ?: throw IllegalArgumentException(
                        uiTextResolver.uiText(R.string.err_hv_oci_passphrase)
                    )
                    val decryptor = JceOpenSSLPKCS8DecryptorProviderBuilder()
                        .setProvider("BC").build(pp)
                    val info = obj.decryptPrivateKeyInfo(decryptor)
                    privateKeyInfoToKeyPair(info, converter, uiTextResolver)
                }

                is PrivateKeyInfo -> try {
                    privateKeyInfoToKeyPair(obj, converter, uiTextResolver)
                } catch (e: IllegalArgumentException) {
                    Logger.w("OciKeyMaterial", "Failed to load private key info: ${e.message}")
                    throw e
                } catch (e: Exception) {
                    Logger.w("OciKeyMaterial", "Failed to load private key info: ${e.message}")
                    throw IllegalArgumentException(uiTextResolver.uiText(R.string.err_hv_oci_load_failed, e.message), e)
                }

                else -> throw IllegalArgumentException(
                    uiTextResolver.uiText(R.string.err_hv_oci_pem_object, obj::class.java.simpleName)
                )
            }

            val rsaPrivate = keyPair.private as? RSAPrivateKey
                ?: throw IllegalArgumentException(
                    uiTextResolver.uiText(R.string.err_hv_oci_private_rsa, keyPair.private::class.java.simpleName)
                )
            val rsaPublic = keyPair.public as? RSAPublicKey
                ?: throw IllegalArgumentException(
                    uiTextResolver.uiText(R.string.err_hv_oci_public_rsa, keyPair.public::class.java.simpleName)
                )
            val fingerprint = computeFingerprint(rsaPublic)
            return OciKeyMaterial(rsaPrivate, rsaPublic, fingerprint)
        }

        private fun privateKeyInfoToKeyPair(
            info: PrivateKeyInfo,
            converter: JcaPEMKeyConverter,
            uiTextResolver: UiTextResolver
        ): KeyPair {
            val priv = converter.getPrivateKey(info)
            require(priv is RSAPrivateKey) {
                uiTextResolver.uiText(R.string.err_hv_oci_rsa, priv::class.java.simpleName)
            }
            // Derive the matching public key from the modulus + public exponent
            // we'd otherwise lose: PKCS#8 unencrypted PrivateKeyInfo carries them
            // for RSA via the inner RSAPrivateKey ASN.1 sequence. We use the
            // CRT private-key fields if present, else fall back to the standard
            // RSAPrivateKey accessors (which all RSAPrivateKey impls expose).
            val pubExp = (priv as? java.security.interfaces.RSAPrivateCrtKey)?.publicExponent
                ?: java.math.BigInteger.valueOf(65537L)
            val publicSpec = RSAPublicKeySpec(priv.modulus, pubExp)
            val pub = KeyFactory.getInstance("RSA").generatePublic(publicSpec) as? RSAPublicKey
                ?: throw IllegalArgumentException(uiTextResolver.uiText(R.string.err_hv_oci_keyfactory))
            return KeyPair(pub, priv)
        }

        /**
         * Compute the OCI public-key fingerprint: MD5 of the X.509
         * SubjectPublicKeyInfo DER, displayed as colon-separated lowercase
         * hex pairs. Matches the format the OCI Console shows alongside an
         * uploaded API key.
         */
        fun computeFingerprint(publicKey: RSAPublicKey): String {
            // RSAPublicKey.encoded is the SubjectPublicKeyInfo DER.
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(publicKey.encoded)
            return digest.joinToString(":") { "%02x".format(it) }
        }
    }
}
