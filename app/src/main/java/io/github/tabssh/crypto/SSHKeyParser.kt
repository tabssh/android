package io.github.tabssh.crypto

import android.util.Base64
import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Security
import java.security.interfaces.DSAPrivateKey
import java.security.interfaces.DSAPublicKey
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder

/**
 * Comprehensive SSH key parser supporting all major formats
 * Supports: RSA, ECDSA (P-256, P-384, P-521), Ed25519, DSA
 * Formats: OpenSSH, PEM (PKCS#1, PKCS#8), PuTTY
 */
class SSHKeyParser(private val uiTextResolver: UiTextResolver) {

    data class ParsedKey(
        val privateKey: PrivateKey?,
        val publicKey: PublicKey,
        val type: KeyType,
        val comment: String = "",
        val fingerprint: String
    )

    enum class KeyType {
        RSA,
        ECDSA_P256,
        ECDSA_P384,
        ECDSA_P521,
        ED25519,
        DSA
    }

    init {
        // Register BouncyCastle provider
        Security.removeProvider("BC")
        Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())
    }

    /**
     * Parse SSH key from string content
     * Auto-detects format: OpenSSH, PEM, or PuTTY
     */
    fun parse(keyContent: String, passphrase: String? = null): ParsedKey {
        val trimmed = keyContent.trim()

        return when {
            // OpenSSH private key format
            trimmed.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----") -> {
                parseOpenSSHPrivateKey(trimmed, passphrase)
            }

            // PEM private key formats
            trimmed.startsWith("-----BEGIN") && trimmed.contains("PRIVATE KEY") -> {
                parsePEMPrivateKey(trimmed, passphrase)
            }

            // OpenSSH public key format
            trimmed.startsWith("ssh-") || trimmed.startsWith("ecdsa-") -> {
                parseOpenSSHPublicKey(trimmed)
            }

            // PuTTY private key format
            trimmed.startsWith("PuTTY-User-Key-File-2:") || trimmed.startsWith("PuTTY-User-Key-File-3:") -> {
                parsePuTTYPrivateKey(trimmed, passphrase)
            }

            else -> {
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_format))
            }
        }
    }

    /**
     * Parse OpenSSH private key format
     */
    private fun parseOpenSSHPrivateKey(keyContent: String, passphrase: String?): ParsedKey {
        val base64Content = keyContent
            .replace("-----BEGIN OPENSSH PRIVATE KEY-----", "")
            .replace("-----END OPENSSH PRIVATE KEY-----", "")
            .replace("\\s".toRegex(), "")

        val decoded = Base64.decode(base64Content, Base64.DEFAULT)
        val buffer = ByteBuffer.wrap(decoded)

        // Read magic bytes
        val magic = ByteArray(15)
        buffer.get(magic)
        if (!String(magic, StandardCharsets.UTF_8).equals("openssh-key-v1\u0000")) {
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_openssh_format))
        }

        // Read cipher name
        val cipherNameBytes = readString(buffer)
        val cipherName = String(cipherNameBytes, StandardCharsets.UTF_8)
        // Read KDF name
        val kdfNameBytes = readString(buffer)
        val kdfName = String(kdfNameBytes, StandardCharsets.UTF_8)
        // Read KDF options
        val kdfOptions = readString(buffer)

        // Read number of keys
        val numKeys = buffer.int
        if (numKeys != 1) {
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_multiple))
        }

        // Read public key
        val publicKeyBytes = readString(buffer)
        val publicKeyBuffer = ByteBuffer.wrap(publicKeyBytes)
        val keyTypeNameBytes = readString(publicKeyBuffer)
        val keyTypeName = String(keyTypeNameBytes, StandardCharsets.UTF_8)

        // Read private key section
        var privateKeyBytes = readString(buffer)

        // Decrypt if encrypted
        if (cipherName != "none") {
            if (passphrase == null) {
                throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_passphrase_required), missing = true)
            }
            privateKeyBytes = decryptOpenSSHPrivateKey(privateKeyBytes, cipherName, kdfName, kdfOptions, passphrase)
        }

        val privateBuffer = ByteBuffer.wrap(privateKeyBytes)

        // Check bytes (should match)
        val check1 = privateBuffer.int
        val check2 = privateBuffer.int
        if (check1 != check2) {
            throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_passphrase_wrong), missing = false)
        }

        // Re-read key type from private section
        val privateKeyTypeNameBytes = readString(privateBuffer)

        val parsed = when {
            keyTypeName.startsWith("ssh-rsa") -> parseOpenSSHRSAKey(publicKeyBuffer, privateBuffer)
            keyTypeName.startsWith("ecdsa-") -> parseOpenSSHECDSAKey(keyTypeName, publicKeyBuffer, privateBuffer)
            keyTypeName.startsWith("ssh-ed25519") -> parseOpenSSHEd25519Key(publicKeyBuffer, privateBuffer)
            keyTypeName.startsWith("ssh-dss") -> parseOpenSSHDSAKey(publicKeyBuffer, privateBuffer)
            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, keyTypeName))
        }

        // OpenSSH v1 binary format: after each key's material in the private
        // section comes the comment field (4-byte length-prefixed string).
        // The key-specific helpers above advance privateBuffer past the key
        // material; the next readable string is the comment.
        val comment = try {
            if (privateBuffer.hasRemaining()) {
                val bytes = readString(privateBuffer)
                val raw = String(bytes, StandardCharsets.UTF_8).trim()
                // Discard the comment if it contains non-printable bytes —
                // some keys have no comment and the parser may read adjacent
                // key material instead, producing binary garbage.
                if (raw.all { it.code in 32..126 || it.code > 160 }) raw else ""
            } else {
                ""
            }
        } catch (e: Exception) {
            Logger.d("SSHKeyParser", "parseOpenSSHPrivateKey failed: ${e.javaClass.simpleName}: ${e.message}")
            ""
        }

        return if (comment.isNotBlank()) parsed.copy(comment = comment) else parsed
    }

    /**
     * Parse PEM format private key (PKCS#1 or PKCS#8)
     */
    private fun parsePEMPrivateKey(keyContent: String, passphrase: String?): ParsedKey {
        val reader = StringReader(keyContent)
        val pemParser = PEMParser(reader)

        try {
            var obj = pemParser.readObject()
            val converter = JcaPEMKeyConverter().setProvider("BC")

            // Handle legacy encrypted PEM (DEK-Info header)
            if (obj is org.bouncycastle.openssl.PEMEncryptedKeyPair) {
                if (passphrase == null) {
                    throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_passphrase_required), missing = true)
                }
                val decryptor = JcePEMDecryptorProviderBuilder().build(passphrase.toCharArray())
                val decryptedKeyPair = obj.decryptKeyPair(decryptor)
                obj = decryptedKeyPair
            }

            // Handle PKCS#8 EncryptedPrivateKeyInfo ("BEGIN ENCRYPTED
            // PRIVATE KEY") — the format SSHKeyGenerator's encrypted export
            // produces, and what modern OpenSSL emits by default
            if (obj is org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo) {
                if (passphrase == null) {
                    throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_passphrase_required), missing = true)
                }
                val decryptor = JceOpenSSLPKCS8DecryptorProviderBuilder()
                    .setProvider("BC")
                    .build(passphrase.toCharArray())
                obj = obj.decryptPrivateKeyInfo(decryptor)
            }

            val keyPair = when (obj) {
                is PEMKeyPair -> converter.getKeyPair(obj)
                is PrivateKeyInfo -> KeyPair(null, converter.getPrivateKey(obj))
                is SubjectPublicKeyInfo -> KeyPair(converter.getPublicKey(obj), null)
                else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_pem_object, obj?.javaClass))
            }

            val privateKey = keyPair.private
            val publicKey = keyPair.public ?: derivePublicKey(privateKey)

            val type = detectKeyType(publicKey)
            val fingerprint = generateFingerprint(publicKey)

            return ParsedKey(
                privateKey = privateKey,
                publicKey = publicKey,
                type = type,
                fingerprint = fingerprint
            )
        } finally {
            pemParser.close()
            reader.close()
        }
    }

    /**
     * Parse OpenSSH public key format
     */
    private fun parseOpenSSHPublicKey(keyContent: String): ParsedKey {
        val parts = keyContent.trim().split("\\s+".toRegex())
        if (parts.size < 2) {
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_public_format))
        }

        val keyTypeName = parts[0]
        val base64Key = parts[1]
        val comment = if (parts.size > 2) parts.drop(2).joinToString(" ") else ""

        val decoded = Base64.decode(base64Key, Base64.DEFAULT)
        val buffer = ByteBuffer.wrap(decoded)

        // Read and verify key type
        val typeFromDataBytes = readString(buffer)
        val typeFromData = String(typeFromDataBytes, StandardCharsets.UTF_8)
        if (typeFromData != keyTypeName) {
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type_mismatch, keyTypeName, typeFromData))
        }

        val (publicKey, type) = when {
            keyTypeName.startsWith("ssh-rsa") -> {
                val e = readMPInt(buffer)
                val n = readMPInt(buffer)
                val keyFactory = KeyFactory.getInstance("RSA")
                val pubSpec = java.security.spec.RSAPublicKeySpec(n, e)
                Pair(keyFactory.generatePublic(pubSpec), KeyType.RSA)
            }

            keyTypeName.startsWith("ecdsa-sha2-nistp") -> {
                val curveNameBytes = readString(buffer)
                val curveName = String(curveNameBytes, StandardCharsets.UTF_8)
                val point = readString(buffer)
                val type = when (curveName) {
                    "nistp256" -> KeyType.ECDSA_P256
                    "nistp384" -> KeyType.ECDSA_P384
                    "nistp521" -> KeyType.ECDSA_P521
                    else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve, curveName))
                }
                val publicKey = parseECPoint(point, curveName)
                Pair(publicKey, type)
            }

            keyTypeName.startsWith("ssh-ed25519") -> {
                val publicKeyBytes = readString(buffer)
                // Raw Ed25519 public key is 32 bytes - need to wrap in SubjectPublicKeyInfo
                // X509EncodedKeySpec expects ASN.1/DER format, not raw bytes
                val publicKeyInfo = SubjectPublicKeyInfo(
                    org.bouncycastle.asn1.x509.AlgorithmIdentifier(
                        org.bouncycastle.asn1.edec.EdECObjectIdentifiers.id_Ed25519
                    ),
                    publicKeyBytes
                )
                val keyFactory = KeyFactory.getInstance("Ed25519", "BC")
                val pubSpec = X509EncodedKeySpec(publicKeyInfo.encoded)
                Pair(keyFactory.generatePublic(pubSpec), KeyType.ED25519)
            }

            keyTypeName.startsWith("ssh-dss") -> {
                val p = readMPInt(buffer)
                val q = readMPInt(buffer)
                val g = readMPInt(buffer)
                val y = readMPInt(buffer)
                val keyFactory = KeyFactory.getInstance("DSA", "BC")
                val pubSpec = java.security.spec.DSAPublicKeySpec(y, p, q, g)
                Pair(keyFactory.generatePublic(pubSpec), KeyType.DSA)
            }

            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, keyTypeName))
        }

        return ParsedKey(
            privateKey = null,
            publicKey = publicKey,
            type = type,
            comment = comment,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    /**
     * Parse PuTTY format private key
     */
    private fun parsePuTTYPrivateKey(keyContent: String, passphrase: String?): ParsedKey {
        val lines = keyContent.lines()
        val headers = mutableMapOf<String, String>()
        val publicLines = mutableListOf<String>()
        val privateLines = mutableListOf<String>()

        var currentSection = ""
        for (line in lines) {
            when {
                line.contains(":") && !line.startsWith(" ") -> {
                    val (key, value) = line.split(":", limit = 2)
                    headers[key.trim()] = value.trim()
                    currentSection = key.trim()
                }

                currentSection == "Public-Lines" || (currentSection.isEmpty() && publicLines.isNotEmpty()) -> {
                    if (line.isNotBlank()) publicLines.add(line.trim())
                }

                currentSection == "Private-Lines" || (currentSection.isEmpty() && privateLines.isNotEmpty()) -> {
                    if (line.isNotBlank()) privateLines.add(line.trim())
                }
            }
        }

        // V3 keys use Argon2 for KDF and a different MAC derivation; we don't ship
        // an Argon2 implementation for the parser, so V3 is rejected here. V2 is
        // fully supported.
        val keyType: String
        val puttyVersion: Int
        val v2Type = headers["PuTTY-User-Key-File-2"]
        val v3Type = headers["PuTTY-User-Key-File-3"]
        when {
            v2Type != null -> {
                keyType = v2Type
                puttyVersion = 2
            }

            v3Type != null -> {
                keyType = v3Type
                puttyVersion = 3
            }

            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_putty_header))
        }

        val encryption = headers["Encryption"] ?: "none"
        val comment = headers["Comment"] ?: ""
        val storedMac = headers["Private-MAC"]
            ?: throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_putty_no_mac))

        val publicBlob = Base64.decode(publicLines.joinToString(""), Base64.DEFAULT)
        val privateBlob = Base64.decode(privateLines.joinToString(""), Base64.DEFAULT)

        if (puttyVersion == 3 && encryption != "none") {
            throw IllegalArgumentException(
                uiTextResolver.uiText(R.string.key_error_putty_v3)
            )
        }

        // Decrypt private blob if needed (v2 only — v3 encrypted is rejected above).
        val decryptedPrivateBlob = if (encryption != "none") {
            if (passphrase == null) {
                throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_passphrase_required), missing = true)
            }
            decryptPuTTYPrivateBlob(privateBlob, passphrase, encryption)
        } else {
            privateBlob
        }

        // Verify the Private-MAC before trusting the decrypted bytes. PuTTY v2 uses
        // HMAC-SHA-1 with key = SHA-1("putty-private-key-file-mac-key" || passphrase).
        // For v3, the MAC key is HMAC-SHA-256 derived via Argon2 — since v3 is plain
        // here (encryption == none) the spec defines MAC key = empty-string SHA-256;
        // we implement that branch directly.
        if (puttyVersion == 2) {
            val macInput = puttyV2MacInput(keyType, encryption, comment, publicBlob, decryptedPrivateBlob)
            val macKey = sha1(
                "putty-private-key-file-mac-key".toByteArray(StandardCharsets.UTF_8) +
                    (passphrase?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0))
            )
            val expected = hmacHex("HmacSHA1", macKey, macInput)
            if (!constantTimeEquals(expected.lowercase(), storedMac.lowercase())) {
                throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_putty_mac), missing = false)
            }
        } else {
            // v3 unencrypted: MAC key = SHA-256(empty), HMAC-SHA-256 over the same input layout.
            val macInput = puttyV2MacInput(keyType, encryption, comment, publicBlob, decryptedPrivateBlob)
            val macKey = java.security.MessageDigest.getInstance("SHA-256").digest(ByteArray(0))
            val expected = hmacHex("HmacSHA256", macKey, macInput)
            if (!constantTimeEquals(expected.lowercase(), storedMac.lowercase())) {
                throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_putty_mac), missing = false)
            }
        }

        // Parse based on key type
        return when (keyType) {
            "ssh-rsa" -> parsePuTTYRSA(publicBlob, decryptedPrivateBlob, comment)
            "ssh-dss" -> parsePuTTYDSA(publicBlob, decryptedPrivateBlob, comment)
            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_putty_type, keyType))
        }
    }

    // Helper methods for parsing specific key types

    private fun parseOpenSSHRSAKey(publicBuffer: ByteBuffer, privateBuffer: ByteBuffer): ParsedKey {
        // Public key components
        val e = readMPInt(publicBuffer)
        val n = readMPInt(publicBuffer)

        // Private key components
        val n2 = readMPInt(privateBuffer)
        val e2 = readMPInt(privateBuffer)
        val d = readMPInt(privateBuffer)
        val iqmp = readMPInt(privateBuffer)
        val p = readMPInt(privateBuffer)
        val q = readMPInt(privateBuffer)

        val keyFactory = KeyFactory.getInstance("RSA", "BC")
        val publicKey = keyFactory.generatePublic(java.security.spec.RSAPublicKeySpec(n, e)) as RSAPublicKey
        val privateKey = keyFactory.generatePrivate(
            java.security.spec.RSAPrivateCrtKeySpec(
                n,
                e,
                d,
                p,
                q,
                d.mod(p.subtract(java.math.BigInteger.ONE)),
                d.mod(q.subtract(java.math.BigInteger.ONE)),
                iqmp
            )
        )

        return ParsedKey(
            privateKey = privateKey,
            publicKey = publicKey,
            type = KeyType.RSA,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    private fun parseOpenSSHECDSAKey(keyTypeName: String, publicBuffer: ByteBuffer, privateBuffer: ByteBuffer): ParsedKey {
        val curveNameBytes = readString(publicBuffer)
        val curveName = String(curveNameBytes, StandardCharsets.UTF_8)
        val publicPoint = readString(publicBuffer)

        val curveName2Bytes = readString(privateBuffer)
        val publicPoint2 = readString(privateBuffer)
        val privateScalar = readMPInt(privateBuffer)

        val type = when (curveName) {
            "nistp256" -> KeyType.ECDSA_P256
            "nistp384" -> KeyType.ECDSA_P384
            "nistp521" -> KeyType.ECDSA_P521
            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve, curveName))
        }

        // Map SSH curve name to Java standard curve name
        val javaName = when (curveName) {
            "nistp256" -> "secp256r1"
            "nistp384" -> "secp384r1"
            "nistp521" -> "secp521r1"
            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve, curveName))
        }

        // Parse public key
        val publicKey = parseECPoint(publicPoint, curveName)

        // Parse private key using BouncyCastle
        try {
            val ecSpec = org.bouncycastle.jce.ECNamedCurveTable.getParameterSpec(javaName)
            val privKeySpec = org.bouncycastle.jce.spec.ECPrivateKeySpec(privateScalar, ecSpec)
            val keyFactory = KeyFactory.getInstance("EC", "BC")
            val privateKey = keyFactory.generatePrivate(privKeySpec)

            return ParsedKey(
                privateKey = privateKey,
                publicKey = publicKey,
                type = type,
                fingerprint = generateFingerprint(publicKey)
            )
        } catch (e: Exception) {
            Logger.e("SSHKeyParser", "Failed to construct EC private key", e)
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_parse, e.message), e)
        }
    }

    private fun parseOpenSSHEd25519Key(publicBuffer: ByteBuffer, privateBuffer: ByteBuffer): ParsedKey {
        // OpenSSH Ed25519 private-section layout (after checkints and keytype have been consumed):
        //   string  pk   — 32-byte public key copy (identical to the public section)
        //   string  sk   — 64 bytes: 32-byte seed followed by 32-byte public key copy
        // The comment field is read by the caller (parseOpenSSHPrivateKey) after this
        // function returns, so we must consume exactly pk + sk and nothing more.
        val publicKeyBytes = readString(publicBuffer)
        // Skip the public-key copy stored redundantly in the private section.
        readString(privateBuffer)
        // Read the 64-byte private key blob (seed || pubkey).
        val privateKeyBytes = readString(privateBuffer)

        // Use BouncyCastle Ed25519 parameters to handle raw bytes
        // (X509EncodedKeySpec/PKCS8EncodedKeySpec expect ASN.1/DER format, not raw)
        val bcPublicKey = Ed25519PublicKeyParameters(publicKeyBytes, 0)
        // Ed25519PrivateKeyParameters reads exactly 32 bytes from offset 0 (the seed).
        val bcPrivateKey = Ed25519PrivateKeyParameters(privateKeyBytes, 0)

        // Convert BouncyCastle keys to Java KeyPair format
        val keyFactory = KeyFactory.getInstance("Ed25519", "BC")

        // Build proper ASN.1 encoded specs from BouncyCastle parameters
        val publicKeyInfo = SubjectPublicKeyInfo(
            org.bouncycastle.asn1.x509.AlgorithmIdentifier(
                org.bouncycastle.asn1.edec.EdECObjectIdentifiers.id_Ed25519
            ),
            publicKeyBytes
        )
        // PrivateKeyInfo wraps only the 32-byte seed, not the full 64-byte blob.
        val privateKeyInfo = PrivateKeyInfo(
            org.bouncycastle.asn1.x509.AlgorithmIdentifier(
                org.bouncycastle.asn1.edec.EdECObjectIdentifiers.id_Ed25519
            ),
            org.bouncycastle.asn1.DEROctetString(privateKeyBytes.copyOfRange(0, 32))
        )

        val publicKey = keyFactory.generatePublic(X509EncodedKeySpec(publicKeyInfo.encoded))
        val privateKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateKeyInfo.encoded))

        return ParsedKey(
            privateKey = privateKey,
            publicKey = publicKey,
            type = KeyType.ED25519,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    private fun parseOpenSSHDSAKey(publicBuffer: ByteBuffer, privateBuffer: ByteBuffer): ParsedKey {
        // Public key components
        val p = readMPInt(publicBuffer)
        val q = readMPInt(publicBuffer)
        val g = readMPInt(publicBuffer)
        val y = readMPInt(publicBuffer)

        // Private key components
        val p2 = readMPInt(privateBuffer)
        val q2 = readMPInt(privateBuffer)
        val g2 = readMPInt(privateBuffer)
        val y2 = readMPInt(privateBuffer)
        val x = readMPInt(privateBuffer)

        val keyFactory = KeyFactory.getInstance("DSA", "BC")
        val publicKey = keyFactory.generatePublic(java.security.spec.DSAPublicKeySpec(y, p, q, g))
        val privateKey = keyFactory.generatePrivate(java.security.spec.DSAPrivateKeySpec(x, p, q, g))

        return ParsedKey(
            privateKey = privateKey,
            publicKey = publicKey,
            type = KeyType.DSA,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    private fun parsePuTTYRSA(publicBlob: ByteArray, privateBlob: ByteArray, comment: String): ParsedKey {
        val pubBuffer = ByteBuffer.wrap(publicBlob)
        val privBuffer = ByteBuffer.wrap(privateBlob)

        // Public key
        // algorithm name
        readString(pubBuffer)
        val e = readMPInt(pubBuffer)
        val n = readMPInt(pubBuffer)

        // Private key
        val d = readMPInt(privBuffer)
        val p = readMPInt(privBuffer)
        val q = readMPInt(privBuffer)
        val iqmp = readMPInt(privBuffer)

        val keyFactory = KeyFactory.getInstance("RSA", "BC")
        val publicKey = keyFactory.generatePublic(java.security.spec.RSAPublicKeySpec(n, e))
        val privateKey = keyFactory.generatePrivate(
            java.security.spec.RSAPrivateCrtKeySpec(
                n,
                e,
                d,
                p,
                q,
                d.mod(p.subtract(java.math.BigInteger.ONE)),
                d.mod(q.subtract(java.math.BigInteger.ONE)),
                iqmp
            )
        )

        return ParsedKey(
            privateKey = privateKey,
            publicKey = publicKey,
            type = KeyType.RSA,
            comment = comment,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    private fun parsePuTTYDSA(publicBlob: ByteArray, privateBlob: ByteArray, comment: String): ParsedKey {
        val pubBuffer = ByteBuffer.wrap(publicBlob)
        val privBuffer = ByteBuffer.wrap(privateBlob)

        // Public key
        // algorithm name
        readString(pubBuffer)
        val p = readMPInt(pubBuffer)
        val q = readMPInt(pubBuffer)
        val g = readMPInt(pubBuffer)
        val y = readMPInt(pubBuffer)

        // Private key
        val x = readMPInt(privBuffer)

        val keyFactory = KeyFactory.getInstance("DSA", "BC")
        val publicKey = keyFactory.generatePublic(java.security.spec.DSAPublicKeySpec(y, p, q, g))
        val privateKey = keyFactory.generatePrivate(java.security.spec.DSAPrivateKeySpec(x, p, q, g))

        return ParsedKey(
            privateKey = privateKey,
            publicKey = publicKey,
            type = KeyType.DSA,
            comment = comment,
            fingerprint = generateFingerprint(publicKey)
        )
    }

    // Utility methods

    private fun readString(buffer: ByteBuffer): ByteArray {
        val length = buffer.int
        val bytes = ByteArray(length)
        buffer.get(bytes)
        return bytes
    }

    private fun readMPInt(buffer: ByteBuffer): java.math.BigInteger {
        val bytes = readString(buffer)
        return java.math.BigInteger(1, bytes)
    }

    private fun parseECPoint(pointBytes: ByteArray, curveName: String): PublicKey {
        // Map SSH curve names to Java standard curve names
        val javaName = when (curveName) {
            "nistp256" -> "secp256r1"
            "nistp384" -> "secp384r1"
            "nistp521" -> "secp521r1"
            else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve, curveName))
        }

        try {
            // Use BouncyCastle to construct EC public key from point
            val ecSpec = org.bouncycastle.jce.ECNamedCurveTable.getParameterSpec(javaName)
            val point = ecSpec.curve.decodePoint(pointBytes)
            val pubKeySpec = org.bouncycastle.jce.spec.ECPublicKeySpec(point, ecSpec)
            val keyFactory = KeyFactory.getInstance("EC", "BC")
            return keyFactory.generatePublic(pubKeySpec)
        } catch (e: Exception) {
            Logger.e("SSHKeyParser", "Failed to parse EC point for curve $curveName", e)
            throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_parse, e.message), e)
        }
    }

    private fun decryptOpenSSHPrivateKey(
        encrypted: ByteArray,
        cipherName: String,
        kdfName: String,
        kdfOptions: ByteArray,
        passphrase: String
    ): ByteArray {
        fun getCipher(): Cipher {
            val cbc = Cipher.getInstance("AES/CBC/NoPadding")
            val ctr = Cipher.getInstance("AES/CTR/NoPadding")
            return when {
                cipherName.contains("cbc") -> cbc
                cipherName.contains("ctr") -> ctr
                else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_encryption, cipherName))
            }
        }

        try {
            // openssh-key-v1 defines exactly one KDF for encrypted keys
            if (kdfName != "bcrypt") {
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_encryption, kdfName))
            }

            // Parse KDF options to get salt and rounds
            val kdfBuffer = ByteBuffer.wrap(kdfOptions)
            val salt = readString(kdfBuffer)
            val rounds = kdfBuffer.getInt()

            // Derive key and IV using bcrypt KDF
            val keyIvLength = when (cipherName) {
                // 128-bit key + 128-bit IV
                "aes128-cbc", "aes128-ctr" -> 16 + 16

                // 256-bit key + 128-bit IV
                "aes256-cbc", "aes256-ctr" -> 32 + 16

                else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_encryption, cipherName))
            }

            // Use BCrypt KDF (OpenSSH uses bcrypt_pbkdf)
            val keyIv = bcryptPbkdf(passphrase.toByteArray(), salt, rounds, keyIvLength)
            val key = keyIv.copyOfRange(0, keyIvLength - 16)
            val iv = keyIv.copyOfRange(keyIvLength - 16, keyIvLength)

            // Decrypt using appropriate cipher; BC provider required for NoPadding modes
            // used by OpenSSH private key format. Lint DeprecatedProvider: BC is
            // deprecated but no alternative supports AES/CBC/NoPadding on all API
            // levels — we suppress per-call.
            val cipher = getCipher()

            val secretKey = javax.crypto.spec.SecretKeySpec(key, "AES")
            val ivSpec = javax.crypto.spec.IvParameterSpec(iv)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey, ivSpec)

            return cipher.doFinal(encrypted)
        } catch (e: IllegalArgumentException) {
            // Already a precise, user-facing message (unsupported cipher/KDF) — never
            // rewrap it as a passphrase problem. A genuinely wrong passphrase does not
            // throw here at all: AES-CBC/CTR with NoPadding decrypts garbage silently
            // and the check1 != check2 test in parseOpenSSHPrivateKey catches it.
            Logger.e("SSHKeyParser", "Failed to decrypt OpenSSH private key", e)
            throw e
        } catch (e: Exception) {
            Logger.e("SSHKeyParser", "Failed to decrypt OpenSSH private key", e)
            throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_decrypt, e.message), missing = false, cause = e)
        }
    }

    // OpenSSH's bcrypt_pbkdf (the only KDF openssh-key-v1 uses for encrypted keys) is a
    // custom construction — bcrypt-hash core with "OxychromaticBlowfishSwatDynamite"
    // magic, little-endian output — that BouncyCastle does not expose. Rather than
    // hand-rolling Blowfish + EksBlowfishSetup, delegate to the implementation already
    // bundled in the JSch dependency (com.jcraft.jsch.jbcrypt.BCrypt#pbkdf), the exact
    // code JSch itself uses to load these keys.
    private fun bcryptPbkdf(password: ByteArray, salt: ByteArray, rounds: Int, keyLen: Int): ByteArray {
        val output = ByteArray(keyLen)
        com.jcraft.jsch.jbcrypt.BCrypt().pbkdf(password, salt, rounds, output)
        return output
    }

    private fun decryptPuTTYPrivateBlob(blob: ByteArray, passphrase: String, encryption: String): ByteArray {
        fun getPuttyCipher(): Cipher {
            val cbc = Cipher.getInstance("AES/CBC/NoPadding")
            return cbc
        }

        try {
            when (encryption) {
                "aes256-cbc" -> {
                    // PuTTY v2 KDF (per docs/sshpubk.but in the PuTTY source):
                    //   key = SHA-1(0x00000000 || passphrase) || SHA-1(0x00000001 || passphrase)
                    // The counter is a 4-byte BIG-ENDIAN integer — NOT the ASCII characters
                    // "0" / "1" the previous code used. MD5 is also wrong; PuTTY v2 uses SHA-1.
                    val pass = passphrase.toByteArray(StandardCharsets.UTF_8)
                    val sha1 = java.security.MessageDigest.getInstance("SHA-1")
                    fun derive(counter: Int): ByteArray {
                        sha1.reset()
                        sha1.update(byteArrayOf(0, 0, 0, counter.toByte()))
                        sha1.update(pass)
                        return sha1.digest()
                    }
                    val keyMaterial = derive(0) + derive(1)
                    // AES-256 wants 32 bytes; SHA-1 || SHA-1 = 40 bytes — truncate to first 32.
                    val key = keyMaterial.copyOf(32)
                    val iv = ByteArray(16)
                    // BC provider required for NoPadding mode used by PuTTY private key format.
                    // Lint DeprecatedProvider: BC is deprecated but no alternative supports
                    // AES/CBC/NoPadding on all API levels — suppress per-call.
                    val cipher = getPuttyCipher()
                    val secretKey = javax.crypto.spec.SecretKeySpec(key, "AES")
                    val ivSpec = javax.crypto.spec.IvParameterSpec(iv)
                    cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey, ivSpec)
                    return cipher.doFinal(blob)
                }

                "none" -> return blob

                else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_encryption, encryption))
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            Logger.e("SSHKeyParser", "Failed to decrypt PuTTY private key", e)
            throw KeyPassphraseException(uiTextResolver.uiText(R.string.key_error_decrypt, e.message), missing = false, cause = e)
        }
    }

    // PuTTY v2/v3 Private-MAC input layout:
    //   string keytype | string encryption | string comment | string public-blob | string private-blob
    // where `string` = 4-byte big-endian length || bytes.
    private fun puttyV2MacInput(
        keyType: String,
        encryption: String,
        comment: String,
        publicBlob: ByteArray,
        privateBlob: ByteArray
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun put(b: ByteArray) {
            out.write(ByteBuffer.allocate(4).putInt(b.size).array())
            out.write(b)
        }
        put(keyType.toByteArray(StandardCharsets.UTF_8))
        put(encryption.toByteArray(StandardCharsets.UTF_8))
        put(comment.toByteArray(StandardCharsets.UTF_8))
        put(publicBlob)
        put(privateBlob)
        return out.toByteArray()
    }

    private fun sha1(data: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-1").digest(data)

    private fun hmacHex(algo: String, key: ByteArray, data: ByteArray): String {
        val mac = javax.crypto.Mac.getInstance(algo)
        mac.init(javax.crypto.spec.SecretKeySpec(key, algo))
        val digest = mac.doFinal(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    private fun derivePublicKey(privateKey: PrivateKey): PublicKey = when (privateKey) {
        is java.security.interfaces.RSAPrivateCrtKey -> {
            // RSA: Derive public key from private CRT key
            val spec = java.security.spec.RSAPublicKeySpec(
                privateKey.modulus,
                privateKey.publicExponent
            )
            val keyFactory = KeyFactory.getInstance("RSA")
            keyFactory.generatePublic(spec)
        }

        is DSAPrivateKey -> {
            // DSA: Derive public key (y = g^x mod p)
            val params = privateKey.params
            val y = params.g.modPow(privateKey.x, params.p)
            val spec = java.security.spec.DSAPublicKeySpec(y, params.p, params.q, params.g)
            val keyFactory = KeyFactory.getInstance("DSA", "BC")
            keyFactory.generatePublic(spec)
        }

        is ECPrivateKey -> {
            // EC: Derive public key using BouncyCastle
            try {
                val bcPrivateKey = org.bouncycastle.jce.provider.BouncyCastleProvider().run {
                    val keyFactory = KeyFactory.getInstance("EC", this)
                    keyFactory.getKeySpec(privateKey, org.bouncycastle.jce.spec.ECPrivateKeySpec::class.java)
                }
                val ecSpec = bcPrivateKey.params
                val q = ecSpec.g.multiply(bcPrivateKey.d)
                val pubKeySpec = org.bouncycastle.jce.spec.ECPublicKeySpec(q, ecSpec)
                val keyFactory = KeyFactory.getInstance("EC", "BC")
                keyFactory.generatePublic(pubKeySpec)
            } catch (e: Exception) {
                Logger.e("SSHKeyParser", "Failed to derive EC public key", e)
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_parse, e.message), e)
            }
        }

        else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, privateKey.javaClass.simpleName))
    }

    private fun detectKeyType(publicKey: PublicKey): KeyType = when (publicKey) {
        is RSAPublicKey -> KeyType.RSA

        is DSAPublicKey -> KeyType.DSA

        is ECPublicKey -> {
            val params = publicKey.params
            when (params.order.bitLength()) {
                256 -> KeyType.ECDSA_P256
                384 -> KeyType.ECDSA_P384
                521 -> KeyType.ECDSA_P521
                else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_curve_unknown))
            }
        }

        else -> {
            if (publicKey.algorithm == "Ed25519") {
                KeyType.ED25519
            } else {
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type, publicKey.algorithm))
            }
        }
    }

    private fun generateFingerprint(publicKey: PublicKey): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // ssh-keygen hashes the OpenSSH wire blob, not the X.509/SPKI DER encoding
        val hash = digest.digest(encodePublicKeyBlob(publicKey))
        return "SHA256:" + Base64.encodeToString(hash, Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun openSSHKeyType(publicKey: PublicKey): String = when (publicKey) {
        is RSAPublicKey -> "ssh-rsa"

        is DSAPublicKey -> "ssh-dss"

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
                throw IllegalArgumentException(uiTextResolver.uiText(R.string.key_error_type_unknown))
            }
        }
    }

    /**
     * Encode a public key as the RFC 4253 OpenSSH wire blob
     * (the bytes that get base64-encoded in an authorized_keys line).
     */
    private fun encodePublicKeyBlob(publicKey: PublicKey): ByteArray {
        val keyType = openSSHKeyType(publicKey)
        val buffer = java.io.ByteArrayOutputStream()
        writeString(buffer, keyType.toByteArray(StandardCharsets.UTF_8))

        when (publicKey) {
            is RSAPublicKey -> {
                writeMPInt(buffer, publicKey.publicExponent)
                writeMPInt(buffer, publicKey.modulus)
            }

            is DSAPublicKey -> {
                writeMPInt(buffer, publicKey.params.p)
                writeMPInt(buffer, publicKey.params.q)
                writeMPInt(buffer, publicKey.params.g)
                writeMPInt(buffer, publicKey.y)
            }

            is ECPublicKey -> {
                // Wire payload: curve name string + uncompressed point string
                val curveNameSSH = keyType.removePrefix("ecdsa-sha2-")
                writeString(buffer, curveNameSSH.toByteArray(StandardCharsets.UTF_8))
                writeString(buffer, encodeECPoint(publicKey.w, publicKey.params.order.bitLength()))
            }

            else -> {
                // Ed25519: raw 32-byte public key is the tail of the X.509 encoding
                writeString(buffer, publicKey.encoded.takeLast(32).toByteArray())
            }
        }

        return buffer.toByteArray()
    }

    /**
     * Export public key in OpenSSH format
     */
    fun exportPublicKey(publicKey: PublicKey, comment: String = ""): String {
        val keyType = openSSHKeyType(publicKey)
        val encoded = Base64.encodeToString(encodePublicKeyBlob(publicKey), Base64.NO_WRAP)
        return "$keyType $encoded${if (comment.isNotEmpty()) " $comment" else ""}"
    }

    private fun encodeECPoint(point: java.security.spec.ECPoint, bitLength: Int): ByteArray {
        val coordLength = (bitLength + 7) / 8
        val x = point.affineX.toByteArray()
        val y = point.affineY.toByteArray()

        val result = ByteArray(1 + 2 * coordLength)
        // Uncompressed point
        result[0] = 0x04

        // Copy X coordinate, left-padded to the curve's coordinate length
        System.arraycopy(
            x,
            Math.max(0, x.size - coordLength),
            result,
            1 + Math.max(0, coordLength - x.size),
            Math.min(x.size, coordLength)
        )

        // Copy Y coordinate, left-padded to the curve's coordinate length
        System.arraycopy(
            y,
            Math.max(0, y.size - coordLength),
            result,
            1 + coordLength + Math.max(0, coordLength - y.size),
            Math.min(y.size, coordLength)
        )

        return result
    }

    private fun writeString(output: java.io.OutputStream, data: ByteArray) {
        output.write(ByteBuffer.allocate(4).putInt(data.size).array())
        output.write(data)
    }

    private fun writeMPInt(output: java.io.OutputStream, value: java.math.BigInteger) {
        val bytes = value.toByteArray()
        output.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
        output.write(bytes)
    }
}

/** A key that needs a passphrase ([missing]) or was given the wrong one. */
class KeyPassphraseException(message: String, val missing: Boolean, cause: Throwable? = null) : IllegalArgumentException(message, cause)
