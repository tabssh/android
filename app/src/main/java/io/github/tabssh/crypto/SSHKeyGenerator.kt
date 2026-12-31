package io.github.tabssh.crypto

import android.util.Base64
import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.uiText
import java.io.StringWriter
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Security
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder

/**
 * SSH key generator supporting all major key types
 * Supports: RSA (2048, 3072, 4096), ECDSA (P-256, P-384, P-521), Ed25519
 */
class SSHKeyGenerator(private val uiTextResolver: UiTextResolver) {

    data class GeneratedKeyPair(
        val privateKey: PrivateKey,
        val publicKey: PublicKey,
        val type: SSHKeyParser.KeyType,
        val privateKeyPEM: String,
        val publicKeyOpenSSH: String,
        val fingerprint: String,
        val comment: String = ""
    )

    enum class RSAKeySize(val bits: Int) {
        RSA_2048(2048),
        RSA_3072(3072),
        RSA_4096(4096)
    }

    enum class ECDSACurve(val curveName: String, val type: SSHKeyParser.KeyType) {
        NIST_P256("secp256r1", SSHKeyParser.KeyType.ECDSA_P256),
        NIST_P384("secp384r1", SSHKeyParser.KeyType.ECDSA_P384),
        NIST_P521("secp521r1", SSHKeyParser.KeyType.ECDSA_P521)
    }

    init {
        // Register BouncyCastle provider
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
    }

    /**
     * Generate RSA key pair
     */
    fun generateRSAKeyPair(
        keySize: RSAKeySize = RSAKeySize.RSA_2048,
        comment: String = "",
        passphrase: String? = null
    ): GeneratedKeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA", "BC")
        keyPairGenerator.initialize(keySize.bits, SecureRandom())
        val keyPair = keyPairGenerator.generateKeyPair()

        val privateKeyPEM = exportPrivateKeyPEM(keyPair.private, passphrase)
        val publicKeyOpenSSH = exportPublicKeyOpenSSH(keyPair.public, comment)
        val fingerprint = generateFingerprint(keyPair.public)

        return GeneratedKeyPair(
            privateKey = keyPair.private,
            publicKey = keyPair.public,
            type = SSHKeyParser.KeyType.RSA,
            privateKeyPEM = privateKeyPEM,
            publicKeyOpenSSH = publicKeyOpenSSH,
            fingerprint = fingerprint,
            comment = comment
        )
    }

    /**
     * Generate ECDSA key pair
     */
    fun generateECDSAKeyPair(
        curve: ECDSACurve = ECDSACurve.NIST_P256,
        comment: String = "",
        passphrase: String? = null
    ): GeneratedKeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC", "BC")
        val ecSpec = ECGenParameterSpec(curve.curveName)
        keyPairGenerator.initialize(ecSpec, SecureRandom())
        val keyPair = keyPairGenerator.generateKeyPair()

        val privateKeyPEM = exportPrivateKeyPEM(keyPair.private, passphrase)
        val publicKeyOpenSSH = exportPublicKeyOpenSSH(keyPair.public, comment)
        val fingerprint = generateFingerprint(keyPair.public)

        return GeneratedKeyPair(
            privateKey = keyPair.private,
            publicKey = keyPair.public,
            type = curve.type,
            privateKeyPEM = privateKeyPEM,
            publicKeyOpenSSH = publicKeyOpenSSH,
            fingerprint = fingerprint,
            comment = comment
        )
    }

    /**
     * Generate Ed25519 key pair
     */
    fun generateEd25519KeyPair(
        comment: String = "",
        passphrase: String? = null
    ): GeneratedKeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("Ed25519", "BC")
        keyPairGenerator.initialize(255, SecureRandom())
        val keyPair = keyPairGenerator.generateKeyPair()

        val privateKeyPEM = exportPrivateKeyPEM(keyPair.private, passphrase)
        val publicKeyOpenSSH = exportPublicKeyOpenSSH(keyPair.public, comment)
        val fingerprint = generateFingerprint(keyPair.public)

        return GeneratedKeyPair(
            privateKey = keyPair.private,
            publicKey = keyPair.public,
            type = SSHKeyParser.KeyType.ED25519,
            privateKeyPEM = privateKeyPEM,
            publicKeyOpenSSH = publicKeyOpenSSH,
            fingerprint = fingerprint,
            comment = comment
        )
    }

    /**
     * Export private key in PEM format (PKCS#8)
     */
    private fun exportPrivateKeyPEM(privateKey: PrivateKey, passphrase: String?): String {
        val stringWriter = StringWriter()
        val pemWriter = JcaPEMWriter(stringWriter)

        try {
            if (passphrase != null && passphrase.isNotEmpty()) {
                // Standard PKCS#8 EncryptedPrivateKeyInfo ("BEGIN ENCRYPTED
                // PRIVATE KEY") — OpenSSL, ssh-keygen, and PuTTY all read it.
                // The legacy JcePEMEncryptorBuilder DEK-Info path has no valid
                // form for Ed25519 PKCS#8 keys: it emitted a "BEGIN PRIVATE
                // KEY" header over an encrypted body no parser could read.
                val encryptor = JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC)
                    .setProvider("BC")
                    .setPassword(passphrase.toCharArray())
                    .build()
                pemWriter.writeObject(JcaPKCS8Generator(privateKey, encryptor))
            } else {
                // Unencrypted PEM
                pemWriter.writeObject(privateKey)
            }
            pemWriter.flush()
            return stringWriter.toString()
        } finally {
            pemWriter.close()
            stringWriter.close()
        }
    }

    /**
     * Export public key in OpenSSH format
     */
    private fun exportPublicKeyOpenSSH(publicKey: PublicKey, comment: String): String {
        val keyType = when (publicKey) {
            is RSAPublicKey -> "ssh-rsa"

            is ECPublicKey -> {
                when (publicKey.params.order.bitLength()) {
                    256 -> "ecdsa-sha2-nistp256"
                    384 -> "ecdsa-sha2-nistp384"
                    521 -> "ecdsa-sha2-nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }
            }

            else -> {
                if (publicKey.algorithm == "Ed25519") {
                    "ssh-ed25519"
                } else {
                    throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, publicKey.algorithm))
                }
            }
        }

        val buffer = java.io.ByteArrayOutputStream()

        // Write key type
        val keyTypeBytes = keyType.toByteArray(StandardCharsets.UTF_8)
        buffer.write(ByteBuffer.allocate(4).putInt(keyTypeBytes.size).array())
        buffer.write(keyTypeBytes)

        // Write key-specific data
        when (publicKey) {
            is RSAPublicKey -> {
                writeMPInt(buffer, publicKey.publicExponent)
                writeMPInt(buffer, publicKey.modulus)
            }

            is ECPublicKey -> {
                val curveNameSSH = when (publicKey.params.order.bitLength()) {
                    256 -> "nistp256"
                    384 -> "nistp384"
                    521 -> "nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }

                // Write curve name
                val curveBytes = curveNameSSH.toByteArray(StandardCharsets.UTF_8)
                buffer.write(ByteBuffer.allocate(4).putInt(curveBytes.size).array())
                buffer.write(curveBytes)

                // Write EC point
                val point = publicKey.w
                val pointBytes = encodeECPoint(point, publicKey.params.order.bitLength())
                buffer.write(ByteBuffer.allocate(4).putInt(pointBytes.size).array())
                buffer.write(pointBytes)
            }

            else -> {
                // Ed25519
                if (publicKey.algorithm == "Ed25519") {
                    val encoded = publicKey.encoded
                    // Ed25519 public key is 32 bytes, extract from X.509 encoding
                    val keyBytes = encoded.takeLast(32).toByteArray()
                    buffer.write(ByteBuffer.allocate(4).putInt(keyBytes.size).array())
                    buffer.write(keyBytes)
                } else {
                    throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, publicKey.algorithm))
                }
            }
        }

        val encoded = Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP)
        return "$keyType $encoded${if (comment.isNotEmpty()) " $comment" else ""}"
    }

    /**
     * Export key pair in OpenSSH private key format.
     *
     * Passphrase-protected export: the OpenSSH v1 binary format requires
     * `bcrypt_pbkdf` key derivation. Import (SSHKeyParser) delegates that to
     * JSch's bundled implementation, but rather than also hand-assembling the
     * encrypted v1 container here, an encrypted export is routed through the
     * standard PKCS#8 path (BouncyCastle's `JcaPKCS8Generator` +
     * `JceOpenSSLPKCS8EncryptorBuilder`, which produce a standard
     * `-----BEGIN ENCRYPTED PRIVATE KEY-----` PEM that OpenSSL, PuTTY,
     * ssh-keygen, and SSHKeyParser all read). Unencrypted export stays on
     * the native OpenSSH v1 binary path.
     */
    fun exportOpenSSHPrivateKey(
        privateKey: PrivateKey,
        publicKey: PublicKey,
        comment: String = "",
        passphrase: String? = null
    ): String {
        if (!passphrase.isNullOrEmpty()) {
            // PKCS#8 EncryptedPrivateKeyInfo PEM — standard, tool-readable
            return exportPrivateKeyPEM(privateKey, passphrase)
        }
        val buffer = java.io.ByteArrayOutputStream()

        // Magic bytes
        buffer.write("openssh-key-v1\u0000".toByteArray(StandardCharsets.UTF_8))

        // Unencrypted export only — encrypted exports are routed to the PEM
        // branch above. cipher / kdf / kdf-options are therefore all "none" / empty.
        writeString(buffer, "none".toByteArray(StandardCharsets.UTF_8))
        writeString(buffer, "none".toByteArray(StandardCharsets.UTF_8))
        writeString(buffer, ByteArray(0))

        // Number of keys
        buffer.write(ByteBuffer.allocate(4).putInt(1).array())

        // Public key
        val publicKeyBytes = encodePublicKeyForOpenSSH(publicKey)
        writeString(buffer, publicKeyBytes)

        // Private key section (unencrypted — see kdoc).
        val privateKeySection = encodePrivateKeySectionForOpenSSH(privateKey, publicKey, comment)
        writeString(buffer, privateKeySection)

        // Base64 encode the entire structure
        val encoded = Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP)

        // Format with line breaks (70 characters per line)
        val formattedKey = StringBuilder()
        formattedKey.append("-----BEGIN OPENSSH PRIVATE KEY-----\n")
        encoded.chunked(70).forEach { line ->
            formattedKey.append(line).append("\n")
        }
        formattedKey.append("-----END OPENSSH PRIVATE KEY-----\n")

        return formattedKey.toString()
    }

    private fun encodePublicKeyForOpenSSH(publicKey: PublicKey): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()

        val keyType = when (publicKey) {
            is RSAPublicKey -> "ssh-rsa"

            is ECPublicKey -> {
                when (publicKey.params.order.bitLength()) {
                    256 -> "ecdsa-sha2-nistp256"
                    384 -> "ecdsa-sha2-nistp384"
                    521 -> "ecdsa-sha2-nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }
            }

            else -> if (publicKey.algorithm == "Ed25519") {
                "ssh-ed25519"
            } else {
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type_unknown))
            }
        }

        writeString(buffer, keyType.toByteArray(StandardCharsets.UTF_8))

        when (publicKey) {
            is RSAPublicKey -> {
                writeMPInt(buffer, publicKey.publicExponent)
                writeMPInt(buffer, publicKey.modulus)
            }

            is ECPublicKey -> {
                val curveNameSSH = when (publicKey.params.order.bitLength()) {
                    256 -> "nistp256"
                    384 -> "nistp384"
                    521 -> "nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }
                writeString(buffer, curveNameSSH.toByteArray(StandardCharsets.UTF_8))
                val pointBytes = encodeECPoint(publicKey.w, publicKey.params.order.bitLength())
                writeString(buffer, pointBytes)
            }

            else -> {
                // Ed25519
                val encoded = publicKey.encoded
                val keyBytes = encoded.takeLast(32).toByteArray()
                writeString(buffer, keyBytes)
            }
        }

        return buffer.toByteArray()
    }

    private fun encodePrivateKeySectionForOpenSSH(
        privateKey: PrivateKey,
        publicKey: PublicKey,
        comment: String
    ): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()

        // Check bytes — two identical random uint32 values used by the
        // parser to verify the passphrase (or detect corruption).
        val checkBytes = SecureRandom().nextInt()
        buffer.write(ByteBuffer.allocate(4).putInt(checkBytes).array())
        buffer.write(ByteBuffer.allocate(4).putInt(checkBytes).array())

        // Key type string
        val keyType = when (publicKey) {
            is RSAPublicKey -> "ssh-rsa"

            is ECPublicKey -> {
                when (publicKey.params.order.bitLength()) {
                    256 -> "ecdsa-sha2-nistp256"
                    384 -> "ecdsa-sha2-nistp384"
                    521 -> "ecdsa-sha2-nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }
            }

            else -> if (publicKey.algorithm == "Ed25519") {
                "ssh-ed25519"
            } else {
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type_unknown))
            }
        }
        writeString(buffer, keyType.toByteArray(StandardCharsets.UTF_8))

        // Per-type layout.  Each block writes exactly the fields that
        // OpenSSH/sshd expects in the private section for that key type.
        when {
            // ── RSA ──────────────────────────────────────────────────────────
            // Private-section order: n e d iqmp p q  (n BEFORE e, unlike the
            // public-section order which is e n).
            publicKey is RSAPublicKey && privateKey is java.security.interfaces.RSAPrivateCrtKey -> {
                // n
                writeMPInt(buffer, publicKey.modulus)
                // e
                writeMPInt(buffer, publicKey.publicExponent)
                // d
                writeMPInt(buffer, privateKey.privateExponent)
                // iqmp
                writeMPInt(buffer, privateKey.crtCoefficient)
                // p
                writeMPInt(buffer, privateKey.primeP)
                // q
                writeMPInt(buffer, privateKey.primeQ)
            }

            // ── ECDSA ─────────────────────────────────────────────────────────
            // Private-section order: curvename Q d
            publicKey is ECPublicKey && privateKey is java.security.interfaces.ECPrivateKey -> {
                val curveNameSSH = when (publicKey.params.order.bitLength()) {
                    256 -> "nistp256"
                    384 -> "nistp384"
                    521 -> "nistp521"
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
                }
                writeString(buffer, curveNameSSH.toByteArray(StandardCharsets.UTF_8))
                val pointBytes = encodeECPoint(publicKey.w, publicKey.params.order.bitLength())
                writeString(buffer, pointBytes)
                // d (private scalar)
                writeMPInt(buffer, privateKey.s)
            }

            // ── Ed25519 ───────────────────────────────────────────────────────
            // Private-section order: pk  sk
            //   pk = 32-byte public key
            //   sk = 64 bytes: 32-byte seed || 32-byte public key copy
            // The PKCS8 DER encoding for Ed25519 is 48 bytes; the last 32
            // bytes are the raw seed.  The X.509 public-key encoding is 44
            // bytes; the last 32 bytes are the raw public key.
            publicKey.algorithm == "Ed25519" -> {
                val pkBytes = publicKey.encoded.takeLast(32).toByteArray()
                val seed = privateKey.encoded.takeLast(32).toByteArray()
                // sk blob = seed || pubkey (64 bytes total)
                val skBlob = seed + pkBytes
                writeString(buffer, pkBytes)
                writeString(buffer, skBlob)
            }

            else -> throw IllegalArgumentException(
                uiTextResolver.uiText(R.string.key_error_type, publicKey.algorithm)
            )
        }

        // Comment
        writeString(buffer, comment.toByteArray(StandardCharsets.UTF_8))

        // NUL-terminated padding: bytes 1, 2, 3 … up to the next 8-byte boundary.
        val paddingLength = 8 - (buffer.size() % 8)
        for (i in 1..paddingLength) {
            buffer.write(i)
        }

        return buffer.toByteArray()
    }

    private fun encodeECPoint(point: java.security.spec.ECPoint, bitLength: Int): ByteArray {
        val coordLength = (bitLength + 7) / 8
        val x = point.affineX.toByteArray()
        val y = point.affineY.toByteArray()

        val result = ByteArray(1 + 2 * coordLength)
        // Uncompressed point
        result[0] = 0x04

        // Copy X coordinate
        System.arraycopy(
            x,
            Math.max(0, x.size - coordLength),
            result,
            1 + Math.max(0, coordLength - x.size),
            Math.min(x.size, coordLength)
        )

        // Copy Y coordinate
        System.arraycopy(
            y,
            Math.max(0, y.size - coordLength),
            result,
            1 + coordLength + Math.max(0, coordLength - y.size),
            Math.min(y.size, coordLength)
        )

        return result
    }

    private fun generateFingerprint(publicKey: PublicKey): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // ssh-keygen hashes the OpenSSH wire blob, not the X.509/SPKI DER encoding
        val hash = digest.digest(encodePublicKeyForOpenSSH(publicKey))
        return "SHA256:" + Base64.encodeToString(hash, Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun writeString(output: java.io.OutputStream, data: ByteArray) {
        output.write(ByteBuffer.allocate(4).putInt(data.size).array())
        output.write(data)
    }

    private fun writeMPInt(output: java.io.OutputStream, value: BigInteger) {
        val bytes = value.toByteArray()
        output.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
        output.write(bytes)
    }
}
