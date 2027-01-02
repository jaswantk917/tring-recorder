package io.github.jaswantk917.tring.recorder.adb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Persistent RSA-2048 identity for built-in Wireless Debugging (`_adb-tls-pairing` and
 * `_adb-tls-connect`).
 *
 * - Private key is encrypted at rest via AndroidKeyStore AES-256-GCM inside `noBackupFilesDir`
 *   (falling back to owner-only storage in `noBackupFilesDir` if AndroidKeyStore is unavailable).
 * - Generates a pure-Kotlin RFC 5280 DER self-signed X.509v3 certificate (`SHA256withRSA`, zero
 *   BouncyCastle dependency).
 * - Encodes Android's exact 524-byte `RSAPublicKey` struct (`android_pubkey_encode`) for both
 *   `PeerInfo` during pairing and `A_AUTH` fallback.
 */
class AdbKey internal constructor(
    private val privateKey: RSAPrivateCrtKey,
    private val publicKey: RSAPublicKey,
    val name: String = DEFAULT_NAME,
) {
    /** ADB public key string bytes: `"<base64(524-byte RSAPublicKey)> <name>\u0000"`. */
    val adbPublicKey: ByteArray = encodeAdbPublicKey(publicKey, name)

    /** Self-signed X.509v3 certificate bound to the same RSA-2048 keypair. */
    val certificate: X509Certificate = buildSelfSignedCertificate(privateKey, publicKey, name)

    /**
     * Builds a TLSv1.3 [SSLContext] presenting our client certificate regardless of the server's
     * client-CA list (required by `adbd` for both pairing and SHA-256-fingerprint TLS connect),
     * and accepting the local device's self-signed ephemeral `adbd` certificate.
     */
    fun sslContext(): SSLContext {
        val keyManager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
                if (keyType == null || keyType.contains("RSA", ignoreCase = true)) arrayOf(CERT_ALIAS) else null

            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String? = chooseRsaAlias(keyType)

            override fun chooseEngineClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?,
            ): String? = chooseRsaAlias(keyType)

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String? = null

            override fun chooseEngineServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?,
            ): String? = null

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                if (alias == CERT_ALIAS) arrayOf(certificate) else null

            override fun getPrivateKey(alias: String?): PrivateKey? =
                if (alias == CERT_ALIAS) privateKey else null

            private fun chooseRsaAlias(keyTypes: Array<out String>?): String? {
                if (keyTypes.isNullOrEmpty()) return CERT_ALIAS
                return if (keyTypes.any { it.contains("RSA", ignoreCase = true) }) CERT_ALIAS else null
            }
        }

        // Security note: during pairing, authentication is provided by SPAKE2 bound to the TLS
        // session via RFC 5705/8446 exported keying material; during _adb-tls-connect on loopback,
        // adbd presents a self-signed ephemeral device certificate (matching AOSP pairing_connection.cpp).
        val trustManager = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        return SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf(keyManager), arrayOf(trustManager), SecureRandom())
        }
    }

    /**
     * Signs a 20-byte `ADB_AUTH_TOKEN` challenge for legacy non-TLS `A_AUTH` (`ADB_AUTH_SIGNATURE`).
     * `adbd` verifies the token as a pre-computed SHA-1 digest via PKCS#1 v1.5 DigestInfo padding.
     */
    fun sign(token: ByteArray): ByteArray {
        val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
        SHA1_DIGEST_INFO_PREFIX.copyInto(digestInfo, 0)
        token.copyInto(digestInfo, SHA1_DIGEST_INFO_PREFIX.size)
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(privateKey)
        sig.update(digestInfo)
        return sig.sign()
    }

    companion object {
        private const val TAG = "AdbKey"
        private const val DEFAULT_NAME = "tring++"
        private const val CERT_ALIAS = "adb"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "tring_adb_rsa_wrap_v1"
        private const val ENCRYPTED_KEY_FILE = "adb_key.enc"
        private const val FALLBACK_KEY_FILE = "adb_key.der"
        private const val STORAGE_VERSION: Byte = 1
        private const val GCM_IV_LEN = 12
        private const val GCM_TAG_BITS = 128

        internal const val ANDROID_PUBKEY_MODULUS_SIZE = 256
        internal const val ANDROID_PUBKEY_MODULUS_SIZE_WORDS = ANDROID_PUBKEY_MODULUS_SIZE / 4
        internal const val ANDROID_PUBKEY_ENCODED_SIZE = 4 + 4 + ANDROID_PUBKEY_MODULUS_SIZE + ANDROID_PUBKEY_MODULUS_SIZE + 4

        /** ASN.1 DER DigestInfo prefix for SHA-1 (`30 21 30 09 06 05 2b 0e 03 02 1a 05 00 04 14`). */
        private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        /** OID 1.2.840.113549.1.1.11 (`sha256WithRSAEncryption`). */
        private val OID_SHA256_WITH_RSA = derTlv(
            0x06,
            byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b),
        )

        /** OID 2.5.4.3 (`commonName`). */
        private val OID_COMMON_NAME = derTlv(0x06, byteArrayOf(0x55, 0x04, 0x03))

        private val lock = Any()

        @Volatile
        private var cached: AdbKey? = null

        /** Loads the persisted RSA-2048 ADB key or generates and persists a new one. */
        fun loadOrCreate(context: Context, name: String = DEFAULT_NAME): AdbKey = synchronized(lock) {
            val appCtx = context.applicationContext
            cached?.takeIf { it.name == name && hasKey(appCtx) }?.let { return it }

            val dir = appCtx.noBackupFilesDir
            val encFile = File(dir, ENCRYPTED_KEY_FILE)
            val rawFile = File(dir, FALLBACK_KEY_FILE)

            val loadedPkcs8 = loadPersistedPkcs8(encFile, rawFile)
            val key = if (loadedPkcs8 != null) {
                runCatching { fromPkcs8(loadedPkcs8, name) }.getOrNull()
            } else {
                null
            }
            if (key != null) {
                cached = key
                return key
            }

            val fresh = generateEphemeral(name)
            persistPkcs8(fresh.privateKey.encoded, encFile, rawFile)
            cached = fresh
            return fresh
        }

        fun hasKey(context: Context): Boolean {
            val dir = context.applicationContext.noBackupFilesDir
            return File(dir, ENCRYPTED_KEY_FILE).isFile || File(dir, FALLBACK_KEY_FILE).isFile
        }

        fun clear(context: Context) = synchronized(lock) {
            cached = null
            val dir = context.applicationContext.noBackupFilesDir
            runCatching { File(dir, ENCRYPTED_KEY_FILE).delete() }
            runCatching { File(dir, FALLBACK_KEY_FILE).delete() }
        }

        /** Generates an in-memory RSA-2048 [AdbKey] (used directly in JVM tests and key creation). */
        internal fun generateEphemeral(name: String = DEFAULT_NAME): AdbKey {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val pair = kpg.generateKeyPair()
            return AdbKey(pair.private as RSAPrivateCrtKey, pair.public as RSAPublicKey, name)
        }

        internal fun fromPkcs8(pkcs8: ByteArray, name: String = DEFAULT_NAME): AdbKey {
            val kf = KeyFactory.getInstance("RSA")
            val priv = kf.generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as RSAPrivateCrtKey
            val pub = kf.generatePublic(RSAPublicKeySpec(priv.modulus, priv.publicExponent)) as RSAPublicKey
            return AdbKey(priv, pub, name)
        }

        /**
         * Encodes [publicKey] into Android's exact 524-byte `RSAPublicKey` binary struct
         * (`libcrypto_utils/android_pubkey.cpp:android_pubkey_encode`).
         */
        internal fun encodeAndroidPublicKeyStruct(publicKey: RSAPublicKey): ByteArray {
            val n = publicKey.modulus
            require(n.bitLength() in 2041..2048) {
                "ADB requires a 2048-bit RSA modulus, got ${n.bitLength()} bits"
            }
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).toInt()
            val rr = BigInteger.ONE.shiftLeft(ANDROID_PUBKEY_MODULUS_SIZE * 8).modPow(BigInteger.TWO, n)

            val buf = ByteBuffer.allocate(ANDROID_PUBKEY_ENCODED_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(ANDROID_PUBKEY_MODULUS_SIZE_WORDS)
            buf.putInt(n0inv)
            buf.put(bigIntToLittleEndianPadded(n, ANDROID_PUBKEY_MODULUS_SIZE))
            buf.put(bigIntToLittleEndianPadded(rr, ANDROID_PUBKEY_MODULUS_SIZE))
            buf.putInt(publicKey.publicExponent.toInt())
            return buf.array()
        }

        private fun encodeAdbPublicKey(publicKey: RSAPublicKey, name: String): ByteArray {
            val b64 = Base64.getEncoder().encodeToString(encodeAndroidPublicKeyStruct(publicKey))
            return "$b64 $name\u0000".toByteArray(Charsets.UTF_8)
        }

        private fun bigIntToLittleEndianPadded(value: BigInteger, length: Int): ByteArray {
            val out = ByteArray(length)
            val be = value.toByteArray()
            var srcStart = 0
            while (srcStart < be.size && be[srcStart] == 0.toByte()) {
                srcStart++
            }
            val sigLen = be.size - srcStart
            require(sigLen <= length) { "BigInteger ($sigLen bytes) exceeds fixed field width $length" }
            for (i in 0 until sigLen) {
                out[i] = be[be.size - 1 - i]
            }
            return out
        }

        private fun loadPersistedPkcs8(encFile: File, rawFile: File): ByteArray? {
            if (encFile.isFile) {
                val decrypted = runCatching { decryptWithKeystore(encFile.readBytes()) }
                    .onFailure { Log.w(TAG, "failed to decrypt persisted ADB key", it) }
                    .getOrNull()
                if (decrypted != null) return decrypted
            }
            if (rawFile.isFile) {
                return runCatching { rawFile.readBytes() }.getOrNull()
            }
            return null
        }

        private fun persistPkcs8(pkcs8: ByteArray, encFile: File, rawFile: File) {
            val encrypted = runCatching { encryptWithKeystore(pkcs8) }
                .onFailure { Log.w(TAG, "AndroidKeyStore wrap unavailable, falling back to private file", it) }
                .getOrNull()
            if (encrypted != null) {
                atomicWriteOwnerOnly(encFile, encrypted)
                runCatching { rawFile.delete() }
            } else {
                atomicWriteOwnerOnly(rawFile, pkcs8)
                runCatching { encFile.delete() }
            }
        }

        private fun atomicWriteOwnerOnly(target: File, data: ByteArray) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(data)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(target)) {
                target.writeBytes(data)
                target.setReadable(false, false)
                target.setReadable(true, true)
                target.setWritable(false, false)
                target.setWritable(true, true)
                tmp.delete()
            }
        }

        private fun getOrCreateWrapKey(): SecretKey {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
            gen.init(spec)
            return gen.generateKey()
        }

        private fun encryptWithKeystore(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrapKey())
            val iv = cipher.iv
            require(iv.size == GCM_IV_LEN) { "Unexpected GCM IV length ${iv.size}" }
            val ct = cipher.doFinal(plaintext)
            return ByteArray(1 + GCM_IV_LEN + ct.size).apply {
                this[0] = STORAGE_VERSION
                iv.copyInto(this, 1)
                ct.copyInto(this, 1 + GCM_IV_LEN)
            }
        }

        private fun decryptWithKeystore(blob: ByteArray): ByteArray {
            require(blob.size > 1 + GCM_IV_LEN + 16 && blob[0] == STORAGE_VERSION) {
                "Invalid encrypted ADB key blob"
            }
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val wrapKey = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                ?: error("AndroidKeyStore wrap key missing")
            val iv = blob.copyOfRange(1, 1 + GCM_IV_LEN)
            val ct = blob.copyOfRange(1 + GCM_IV_LEN, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ct)
        }

        /** Pure-Kotlin RFC 5280 DER self-signed X.509v3 certificate (`SHA256withRSA`, valid 20 years). */
        internal fun buildSelfSignedCertificate(
            privateKey: PrivateKey,
            publicKey: RSAPublicKey,
            commonName: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): X509Certificate {
            val serialBytes = ByteArray(16)
            SecureRandom().nextBytes(serialBytes)
            serialBytes[0] = (serialBytes[0].toInt() and 0x7f).toByte()
            serialBytes[15] = (serialBytes[15].toInt() or 0x01).toByte()
            val serial = BigInteger(1, serialBytes)

            val algId = derSequence(OID_SHA256_WITH_RSA, derNull())
            val dn = derSequence(derSet(derSequence(OID_COMMON_NAME, derUtf8String(commonName))))

            val notBefore = nowMillis - 24L * 60L * 60L * 1000L
            val notAfterCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = nowMillis
                add(Calendar.YEAR, 20)
            }
            val validity = derSequence(derTime(notBefore), derTime(notAfterCal.timeInMillis))
            val version = derTlv(0xa0, derInteger(BigInteger.valueOf(2))) // v3

            val tbsCert = derSequence(
                version,
                derInteger(serial),
                algId,
                dn,
                validity,
                dn,
                publicKey.encoded, // DER SubjectPublicKeyInfo
            )

            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(privateKey)
            signer.update(tbsCert)
            val sigBytes = signer.sign()

            val certDer = derSequence(tbsCert, algId, derBitString(sigBytes))
            val cf = CertificateFactory.getInstance("X.509")
            return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        }

        private fun derTlv(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(content.size + 6)
            out.write(tag)
            val len = content.size
            when {
                len < 0x80 -> out.write(len)
                len <= 0xff -> {
                    out.write(0x81)
                    out.write(len)
                }
                len <= 0xffff -> {
                    out.write(0x82)
                    out.write((len ushr 8) and 0xff)
                    out.write(len and 0xff)
                }
                else -> {
                    out.write(0x83)
                    out.write((len ushr 16) and 0xff)
                    out.write((len ushr 8) and 0xff)
                    out.write(len and 0xff)
                }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun derSequence(vararg items: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (item in items) body.write(item)
            return derTlv(0x30, body.toByteArray())
        }

        private fun derSet(vararg items: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (item in items) body.write(item)
            return derTlv(0x31, body.toByteArray())
        }

        private fun derInteger(value: BigInteger): ByteArray = derTlv(0x02, value.toByteArray())

        private fun derBitString(bytes: ByteArray): ByteArray {
            val content = ByteArray(bytes.size + 1)
            content[0] = 0x00 // 0 unused bits
            bytes.copyInto(content, 1)
            return derTlv(0x03, content)
        }

        private fun derUtf8String(text: String): ByteArray =
            derTlv(0x0c, text.toByteArray(Charsets.UTF_8))

        private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

        /** Encodes [epochMillis] as `UTCTime` (<= 2049) or `GeneralizedTime` (>= 2050) per RFC 5280 §4.1.2.5. */
        private fun derTime(epochMillis: Long): ByteArray {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = epochMillis
            }
            val year = cal.get(Calendar.YEAR)
            val month = cal.get(Calendar.MONTH) + 1
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val min = cal.get(Calendar.MINUTE)
            val sec = cal.get(Calendar.SECOND)
            return if (year in 1950..2049) {
                val formatted = String.format(
                    Locale.US,
                    "%02d%02d%02d%02d%02d%02dZ",
                    year % 100, month, day, hour, min, sec,
                )
                derTlv(0x17, formatted.toByteArray(Charsets.US_ASCII))
            } else {
                val formatted = String.format(
                    Locale.US,
                    "%04d%02d%02d%02d%02d%02dZ",
                    year, month, day, hour, min, sec,
                )
                derTlv(0x18, formatted.toByteArray(Charsets.US_ASCII))
            }
        }
    }
}
