package io.github.jaswantk917.tring.recorder.adb

import android.net.ssl.SSLSockets
import android.os.Build
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket

/** Result of a successful Wireless Debugging pairing handshake. */
data class PairingResult(val peerGuid: String)

/** Typed errors raised during Wireless Debugging pairing. */
sealed class AdbPairingException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** The 6-digit pairing code did not match (AEAD failure or peer closed during PeerInfo). */
    class InvalidCode(
        message: String = "Pairing code did not match",
        cause: Throwable? = null,
    ) : AdbPairingException(message, cause)

    /** Malformed wire frame, unexpected packet type, or TLS keying-material export failure. */
    class ProtocolError(
        message: String,
        cause: Throwable? = null,
    ) : AdbPairingException(message, cause)

    /** Device Android version lacks TLS 1.3 keying-material export support. */
    class UnsupportedAndroidVersion(
        message: String,
        cause: Throwable? = null,
    ) : AdbPairingException(message, cause)
}

/**
 * Pure-Kotlin Wireless Debugging pairing client (`_adb-tls-pairing._tcp`) matching AOSP
 * `packages/modules/adb/pairing_connection/pairing_connection.cpp`,
 * `pairing_auth/pairing_auth.cpp`, `pairing_auth/aes_128_gcm.cpp`, and `tls/tls_connection.cpp`.
 */
class AdbPairingClient(
    private val host: String,
    private val port: Int,
    private val pairingCode: String,
    private val key: AdbKey,
    private val connectTimeoutMs: Int = 10_000,
    private val ioTimeoutMs: Int = 15_000,
) : Closeable {

    @Volatile
    private var rawSocket: Socket? = null

    @Volatile
    private var tlsSocket: SSLSocket? = null

    /**
     * Connects over TLS 1.3, exports 64 bytes of keying material (`"adb-label\u0000"`), runs
     * BoringSSL-compatible SPAKE2-Ed25519 + HKDF-SHA256 + AES-128-GCM, and exchanges the 8192-byte
     * `PeerInfo` struct containing our ADB RSA public key.
     *
     * Always closes the underlying sockets before returning.
     */
    fun pair(): PairingResult {
        val normalizedCode = normalizeCode(pairingCode)
        if (normalizedCode.isEmpty()) {
            throw AdbPairingException.InvalidCode("Pairing code is empty")
        }
        try {
            val socket = Socket()
            rawSocket = socket
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = ioTimeoutMs

            val sslSocket = key.sslContext().socketFactory
                .createSocket(socket, host, port, true) as SSLSocket
            tlsSocket = sslSocket
            sslSocket.enabledProtocols = arrayOf("TLSv1.3")
            sslSocket.soTimeout = ioTimeoutMs
            sslSocket.startHandshake()

            val exportedKey = exportKeyingMaterial(sslSocket)
            val input = DataInputStream(sslSocket.inputStream)
            val output = DataOutputStream(sslSocket.outputStream)
            return exchangeProtocol(
                input = input,
                output = output,
                exportedKeyingMaterial = exportedKey,
                pairingCode = normalizedCode,
                adbPublicKey = key.adbPublicKey,
            )
        } finally {
            close()
        }
    }

    override fun close() {
        runCatching { tlsSocket?.close() }
        runCatching { rawSocket?.close() }
        tlsSocket = null
        rawSocket = null
    }

    internal data class PacketHeader(
        val version: Byte,
        val type: Byte,
        val payloadSize: Int,
    ) {
        fun encode(): ByteArray = ByteBuffer.allocate(HEADER_SIZE)
            .order(ByteOrder.BIG_ENDIAN)
            .put(version)
            .put(type)
            .putInt(payloadSize)
            .array()

        companion object {
            fun readFrom(input: DataInputStream): PacketHeader {
                val raw = ByteArray(HEADER_SIZE)
                input.readFully(raw)
                return decode(raw)
            }

            fun decode(bytes: ByteArray): PacketHeader {
                require(bytes.size == HEADER_SIZE) { "Expected $HEADER_SIZE-byte header" }
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val version = buf.get()
                val type = buf.get()
                val payloadSize = buf.int
                if (version < MIN_VERSION || version > MAX_VERSION) {
                    throw AdbPairingException.ProtocolError("Unsupported pairing header version $version")
                }
                if (type != TYPE_SPAKE2_MSG && type != TYPE_PEER_INFO) {
                    throw AdbPairingException.ProtocolError("Unknown pairing packet type $type")
                }
                if (payloadSize <= 0 || payloadSize > MAX_PAYLOAD_SIZE) {
                    throw AdbPairingException.ProtocolError("Invalid pairing payload size $payloadSize")
                }
                return PacketHeader(version, type, payloadSize)
            }
        }
    }

    /**
     * AOSP `adb/pairing_auth/aes_128_gcm.cpp`:
     * - Derives 16-byte AES-128 key via HKDF-SHA256 with empty salt and 32-byte ASCII info
     *   `"adb pairing_auth aes-128-gcm key"` (no trailing NUL).
     * - Uses separate 64-bit little-endian sequence counters (bytes 0..7, bytes 8..11 zero) for
     *   encrypt and decrypt nonces, each starting at 0.
     */
    internal class PairingCipher(spake2KeyMaterial: ByteArray) {
        private val aesKey = SecretKeySpec(deriveAes128Key(spake2KeyMaterial), "AES")
        private var encSequence: Long = 0L
        private var decSequence: Long = 0L

        fun encrypt(plaintext: ByteArray): ByteArray {
            val nonce = sequenceNonce(encSequence++)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
            return cipher.doFinal(plaintext)
        }

        fun decrypt(ciphertext: ByteArray): ByteArray {
            if (ciphertext.size < GCM_TAG_BYTES) {
                throw AdbPairingException.InvalidCode("Ciphertext shorter than GCM tag")
            }
            val nonce = sequenceNonce(decSequence++)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
            return try {
                cipher.doFinal(ciphertext)
            } catch (e: AEADBadTagException) {
                throw AdbPairingException.InvalidCode("Pairing code did not match", e)
            }
        }

        companion object {
            private const val AES_128_KEY_BYTES = 16
            private const val GCM_NONCE_BYTES = 12
            private const val GCM_TAG_BYTES = 16
            private const val GCM_TAG_BITS = 128

            /** AOSP `aes_128_gcm.cpp`: `uint8_t info[] = "adb pairing_auth aes-128-gcm key";` (`sizeof - 1` = 32 bytes). */
            internal val HKDF_INFO: ByteArray =
                "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII)

            internal fun deriveAes128Key(ikm: ByteArray): ByteArray {
                // RFC 5869 §2.2: absent/empty salt defaults to HashLen (32) zero bytes.
                val prk = hmacSha256(ByteArray(32), ikm)
                val expandInput = ByteArray(HKDF_INFO.size + 1)
                HKDF_INFO.copyInto(expandInput, 0)
                expandInput[HKDF_INFO.size] = 0x01
                return hmacSha256(prk, expandInput).copyOf(AES_128_KEY_BYTES)
            }

            internal fun sequenceNonce(sequence: Long): ByteArray =
                ByteBuffer.allocate(GCM_NONCE_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(sequence)
                    .putInt(0)
                    .array()

            private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(key, "HmacSHA256"))
                return mac.doFinal(data)
            }
        }
    }

    companion object {
        internal const val CURRENT_VERSION: Byte = 1
        internal const val MIN_VERSION: Byte = 1
        internal const val MAX_VERSION: Byte = 1
        internal const val TYPE_SPAKE2_MSG: Byte = 0
        internal const val TYPE_PEER_INFO: Byte = 1
        internal const val HEADER_SIZE = 6

        internal const val PEER_INFO_SIZE = 8192
        internal const val MAX_PAYLOAD_SIZE = PEER_INFO_SIZE * 2
        internal const val PEER_INFO_TYPE_RSA_PUB_KEY: Byte = 0
        internal const val PEER_INFO_TYPE_DEVICE_GUID: Byte = 1

        /** AOSP `tls_connection.cpp`: `sizeof("adb-label")` = 10 bytes including NUL terminator. */
        internal const val EXPORTED_KEY_LABEL = "adb-label\u0000"
        internal const val EXPORTED_KEY_SIZE = 64

        /** Convenience one-shot helper that connects, pairs, and closes the socket cleanly. */
        fun pair(
            host: String,
            port: Int,
            pairingCode: String,
            key: AdbKey,
            connectTimeoutMs: Int = 10_000,
            ioTimeoutMs: Int = 15_000,
        ): PairingResult = AdbPairingClient(
            host = host,
            port = port,
            pairingCode = pairingCode,
            key = key,
            connectTimeoutMs = connectTimeoutMs,
            ioTimeoutMs = ioTimeoutMs,
        ).use { it.pair() }

        internal fun normalizeCode(raw: String): String =
            raw.filterNot { it.isWhitespace() || it == '-' }

        internal fun encodePeerInfo(type: Byte, data: ByteArray): ByteArray {
            val maxData = PEER_INFO_SIZE - 1
            require(data.size <= maxData) { "PeerInfo payload ${data.size} exceeds $maxData bytes" }
            val out = ByteArray(PEER_INFO_SIZE)
            out[0] = type
            data.copyInto(out, destinationOffset = 1)
            return out
        }

        internal fun parsePeerGuid(peerInfo: ByteArray): String {
            if (peerInfo.size != PEER_INFO_SIZE) {
                throw AdbPairingException.ProtocolError(
                    "Expected $PEER_INFO_SIZE-byte PeerInfo, got ${peerInfo.size}",
                )
            }
            if (peerInfo[0] != PEER_INFO_TYPE_DEVICE_GUID) return ""
            var end = 1
            while (end < peerInfo.size && peerInfo[end] != 0.toByte()) {
                end++
            }
            return String(peerInfo, 1, end - 1, Charsets.UTF_8)
        }

        /**
         * Executes the SPAKE2 + encrypted `PeerInfo` wire exchange over an established TLS stream
         * (split out so JVM tests can run full client-vs-server loopback verification).
         */
        internal fun exchangeProtocol(
            input: DataInputStream,
            output: DataOutputStream,
            exportedKeyingMaterial: ByteArray,
            pairingCode: String,
            adbPublicKey: ByteArray,
        ): PairingResult {
            require(exportedKeyingMaterial.size == EXPORTED_KEY_SIZE) {
                "Expected $EXPORTED_KEY_SIZE-byte exported keying material, got ${exportedKeyingMaterial.size}"
            }

            // AOSP pairing_connection.cpp: pswd = pairingCodeBytes + exportedKeyingMaterial
            val codeBytes = pairingCode.toByteArray(Charsets.UTF_8)
            val password = ByteArray(codeBytes.size + exportedKeyingMaterial.size)
            codeBytes.copyInto(password, 0)
            exportedKeyingMaterial.copyInto(password, codeBytes.size)

            // Phase 1: Exchange SPAKE2 messages (client sends first, then reads server's message).
            val spake2 = Spake25519(Spake25519.Role.Client)
            val ourSpakeMsg = spake2.generateMessage(password)
            writePacket(output, TYPE_SPAKE2_MSG, ourSpakeMsg)

            val theirSpakeHeader = PacketHeader.readFrom(input)
            if (theirSpakeHeader.type != TYPE_SPAKE2_MSG) {
                throw AdbPairingException.ProtocolError(
                    "Expected SPAKE2_MSG packet, got type ${theirSpakeHeader.type}",
                )
            }
            val theirSpakeMsg = ByteArray(theirSpakeHeader.payloadSize)
            input.readFully(theirSpakeMsg)

            val keyMaterial = try {
                spake2.processMessage(theirSpakeMsg)
            } catch (e: IllegalArgumentException) {
                throw AdbPairingException.ProtocolError("Invalid peer SPAKE2 message", e)
            }
            val cipher = PairingCipher(keyMaterial)

            // Phase 2: Exchange AES-128-GCM encrypted 8192-byte PeerInfo structs.
            val ourPeerInfo = encodePeerInfo(PEER_INFO_TYPE_RSA_PUB_KEY, adbPublicKey)
            val encryptedPeerInfo = cipher.encrypt(ourPeerInfo)
            writePacket(output, TYPE_PEER_INFO, encryptedPeerInfo)

            // If our code didn't match, adbd fails to decrypt our PeerInfo and closes the socket.
            val theirPeerHeader = try {
                PacketHeader.readFrom(input)
            } catch (e: EOFException) {
                throw AdbPairingException.InvalidCode("Device closed connection during PeerInfo exchange", e)
            }
            if (theirPeerHeader.type != TYPE_PEER_INFO) {
                throw AdbPairingException.ProtocolError(
                    "Expected PEER_INFO packet, got type ${theirPeerHeader.type}",
                )
            }
            val theirEncryptedPeerInfo = ByteArray(theirPeerHeader.payloadSize)
            try {
                input.readFully(theirEncryptedPeerInfo)
            } catch (e: EOFException) {
                throw AdbPairingException.InvalidCode("Device closed connection before PeerInfo completed", e)
            }

            val decryptedPeerInfo = cipher.decrypt(theirEncryptedPeerInfo)
            val peerGuid = parsePeerGuid(decryptedPeerInfo)
            return PairingResult(peerGuid = peerGuid)
        }

        internal fun writePacket(output: DataOutputStream, type: Byte, payload: ByteArray) {
            val header = PacketHeader(CURRENT_VERSION, type, payload.size)
            output.write(header.encode())
            output.write(payload)
            output.flush()
        }

        private fun exportKeyingMaterial(sslSocket: SSLSocket): ByteArray {
            val exported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SSLSockets.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
                exportKeyingMaterialApi30(sslSocket)
            } else {
                throw AdbPairingException.UnsupportedAndroidVersion(
                    "Wireless Debugging requires Android 11 (API 30) or newer",
                )
            }
            if (exported == null || exported.size != EXPORTED_KEY_SIZE) {
                throw AdbPairingException.ProtocolError(
                    "TLS keying material export returned ${exported?.size ?: "null"} bytes",
                )
            }
            return exported
        }

        /** Best-effort Android 11 (API 30) fallback via platform Conscrypt when `SSLSockets` lacks the API 31 method. */
        private fun exportKeyingMaterialApi30(sslSocket: SSLSocket): ByteArray {
            return try {
                val cls = Class.forName("com.android.org.conscrypt.Conscrypt")
                val method = cls.getMethod(
                    "exportKeyingMaterial",
                    SSLSocket::class.java,
                    String::class.java,
                    ByteArray::class.java,
                    Int::class.javaPrimitiveType,
                )
                method.invoke(null, sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE) as? ByteArray
                    ?: throw AdbPairingException.ProtocolError("Conscrypt exportKeyingMaterial returned null")
            } catch (e: AdbPairingException) {
                throw e
            } catch (e: Exception) {
                throw AdbPairingException.UnsupportedAndroidVersion(
                    "TLS keying material export unavailable on API ${Build.VERSION.SDK_INT}",
                    e,
                )
            }
        }
    }
}
