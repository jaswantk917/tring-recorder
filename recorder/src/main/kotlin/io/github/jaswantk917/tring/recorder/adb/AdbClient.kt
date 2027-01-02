package io.github.jaswantk917.tring.recorder.adb

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * Pure-Kotlin ADB-over-TLS client (`_adb-tls-connect._tcp`) matching AOSP
 * `packages/modules/adb/adb.h` and `daemon/transport`.
 *
 * Performs `CNXN -> STLS (TLSv1.3 mutual cert upgrade) -> CNXN`, with fallback support for
 * `A_AUTH` RSA challenge-response when connecting to non-TLS ADB ports, and runs shell commands
 * over `OPEN("shell:<command>\u0000") / OKAY / WRTE / CLSE`.
 */
class AdbClient(
    private val host: String,
    private val port: Int,
    private val key: AdbKey,
    private val connectTimeoutMs: Int = 10_000,
    private val ioTimeoutMs: Int = 10_000,
) : Closeable {

    @Volatile
    private var plainSocket: Socket? = null

    @Volatile
    private var tlsSocket: SSLSocket? = null

    @Volatile
    private var input: DataInputStream? = null

    @Volatile
    private var output: DataOutputStream? = null

    private val nextLocalId = AtomicInteger(0)
    private var connected = false

    private val activeSocket: Socket
        get() = tlsSocket ?: plainSocket ?: throw IOException("ADB client is not connected")

    /**
     * Connects to `host:port`, negotiates TLSv1.3 (`A_STLS`) or RSA `A_AUTH`, and waits for the
     * device's `A_CNXN` banner. Always closes sockets on failure.
     */
    @Synchronized
    fun connect(): String {
        check(!connected) { "ADB client already connected" }
        try {
            val socket = Socket()
            plainSocket = socket
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = ioTimeoutMs

            input = DataInputStream(socket.getInputStream())
            output = DataOutputStream(socket.getOutputStream())

            writePacket(A_CNXN, A_VERSION, A_MAXDATA, "host::\u0000".toByteArray(Charsets.UTF_8))

            var reply = readPacket()
            if (reply.command == A_STLS) {
                writePacket(A_STLS, A_STLS_VERSION, 0, EMPTY_BYTES)

                val ssl = key.sslContext().socketFactory
                    .createSocket(socket, host, port, true) as SSLSocket
                tlsSocket = ssl
                ssl.enabledProtocols = arrayOf("TLSv1.3")
                ssl.soTimeout = ioTimeoutMs
                ssl.startHandshake()

                input = DataInputStream(ssl.inputStream)
                output = DataOutputStream(ssl.outputStream)
                reply = readPacket()
            } else if (reply.command == A_AUTH) {
                if (reply.arg0 != ADB_AUTH_TOKEN) {
                    throw IOException("Unexpected A_AUTH arg0=${reply.arg0}, expected ADB_AUTH_TOKEN")
                }
                writePacket(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(reply.data))
                reply = readPacket()
                if (reply.command == A_AUTH) {
                    if (reply.arg0 != ADB_AUTH_TOKEN) {
                        throw IOException("Unexpected second A_AUTH arg0=${reply.arg0}")
                    }
                    writePacket(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                    reply = readPacket()
                }
            }

            if (reply.command != A_CNXN) {
                throw IOException("Expected A_CNXN from adbd, got 0x${reply.command.toUInt().toString(16)}")
            }
            connected = true
            return decodeCString(reply.data)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /**
     * Executes [command] via `OPEN("shell:<command>\u0000")`, reads `WRTE` chunks (replying `OKAY`)
     * until `CLSE`, and returns combined UTF-8 output. Safe to call multiple times sequentially on
     * a single connected [AdbClient].
     */
    @Synchronized
    fun shell(command: String, timeoutMs: Long = 10_000L): String {
        check(connected) { "ADB client is not connected" }
        require(timeoutMs > 0L) { "timeoutMs must be positive" }

        val localId = nextLocalId.incrementAndGet()
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        val sock = activeSocket
        val previousTimeout = sock.soTimeout
        val outBuf = ByteArrayOutputStream()

        try {
            armTimeout(sock, deadlineNs)
            writePacket(A_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.UTF_8))

            // Wait for A_OKAY (or immediate A_CLSE) matching our localId.
            val remoteId: Int
            while (true) {
                armTimeout(sock, deadlineNs)
                val msg = readPacket()
                if (msg.arg1 != localId) continue
                when (msg.command) {
                    A_OKAY -> {
                        remoteId = msg.arg0
                        break
                    }
                    A_CLSE -> {
                        if (msg.arg0 == 0) {
                            throw IOException("adbd refused shell OPEN for stream $localId")
                        }
                        writePacket(A_CLSE, localId, msg.arg0, EMPTY_BYTES)
                        return ""
                    }
                    else -> throw IOException(
                        "Unexpected packet 0x${msg.command.toUInt().toString(16)} waiting for OPEN reply",
                    )
                }
            }

            // Pump WRTE chunks until CLSE.
            while (true) {
                armTimeout(sock, deadlineNs)
                val msg = readPacket()
                if (msg.arg1 != localId) continue
                when (msg.command) {
                    A_WRTE -> {
                        if (msg.data.isNotEmpty()) {
                            val remainingCap = MAX_SHELL_OUTPUT_BYTES - outBuf.size()
                            if (remainingCap > 0) {
                                outBuf.write(msg.data, 0, minOf(msg.data.size, remainingCap))
                            }
                        }
                        writePacket(A_OKAY, localId, remoteId, EMPTY_BYTES)
                    }
                    A_CLSE -> {
                        writePacket(A_CLSE, localId, remoteId, EMPTY_BYTES)
                        break
                    }
                    A_OKAY -> {
                        // Stream ready / delayed ack — continue reading.
                    }
                    else -> throw IOException(
                        "Unexpected packet 0x${msg.command.toUInt().toString(16)} during shell stream",
                    )
                }
            }

            return outBuf.toString(Charsets.UTF_8.name())
        } finally {
            runCatching { sock.soTimeout = previousTimeout }
        }
    }

    override fun close() {
        connected = false
        runCatching { tlsSocket?.close() }
        runCatching { plainSocket?.close() }
        tlsSocket = null
        plainSocket = null
        input = null
        output = null
    }

    private fun armTimeout(sock: Socket, deadlineNs: Long) {
        val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
        if (remainingMs <= 0L) {
            throw SocketTimeoutException("ADB shell command timed out")
        }
        sock.soTimeout = remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun writePacket(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val out = output ?: throw IOException("ADB output stream closed")
        out.write(AdbPacket.encode(command, arg0, arg1, data))
        out.flush()
    }

    private fun readPacket(): AdbPacket {
        val inp = input ?: throw IOException("ADB input stream closed")
        return AdbPacket.readFrom(inp)
    }

    internal data class AdbPacket(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray,
    ) {
        companion object {
            const val HEADER_LENGTH = 24

            fun encode(command: Int, arg0: Int, arg1: Int, data: ByteArray): ByteArray {
                val buf = ByteBuffer.allocate(HEADER_LENGTH + data.size)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(command)
                    .putInt(arg0)
                    .putInt(arg1)
                    .putInt(data.size)
                    .putInt(checksum(data))
                    .putInt(command.inv())
                if (data.isNotEmpty()) {
                    buf.put(data)
                }
                return buf.array()
            }

            fun readFrom(input: DataInputStream): AdbPacket {
                val header = ByteArray(HEADER_LENGTH)
                input.readFully(header)
                val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val command = buf.int
                val arg0 = buf.int
                val arg1 = buf.int
                val dataLength = buf.int
                val dataCheck = buf.int
                val magic = buf.int

                if (magic != command.inv()) {
                    throw IOException(
                        "Invalid ADB packet magic 0x${magic.toUInt().toString(16)} for command 0x${command.toUInt().toString(16)}",
                    )
                }
                if (dataLength < 0 || dataLength > A_MAXDATA) {
                    throw IOException("Invalid ADB packet payload size $dataLength")
                }
                val data = if (dataLength == 0) {
                    EMPTY_BYTES
                } else {
                    ByteArray(dataLength).also { input.readFully(it) }
                }
                // Protocol >= 0x01000001 (A_VERSION_SKIP_CHECKSUM) sends dataCheck == 0.
                if (dataLength > 0 && dataCheck != 0 && dataCheck != checksum(data)) {
                    throw IOException("ADB packet checksum mismatch (expected $dataCheck, got ${checksum(data)})")
                }
                return AdbPacket(command, arg0, arg1, data)
            }

            internal fun checksum(data: ByteArray): Int {
                var sum = 0
                for (b in data) {
                    sum += b.toInt() and 0xff
                }
                return sum
            }
        }
    }

    companion object {
        internal const val A_SYNC = 0x434e5953
        internal const val A_CNXN = 0x4e584e43
        internal const val A_OPEN = 0x4e45504f
        internal const val A_OKAY = 0x59414b4f
        internal const val A_CLSE = 0x45534c43
        internal const val A_WRTE = 0x45545257
        internal const val A_AUTH = 0x48545541
        internal const val A_STLS = 0x534c5453

        internal const val A_VERSION = 0x01000001
        internal const val A_STLS_VERSION = 0x01000000
        internal const val A_MAXDATA = 1024 * 1024

        internal const val ADB_AUTH_TOKEN = 1
        internal const val ADB_AUTH_SIGNATURE = 2
        internal const val ADB_AUTH_RSAPUBLICKEY = 3

        private const val MAX_SHELL_OUTPUT_BYTES = 4 * 1024 * 1024
        private val EMPTY_BYTES = ByteArray(0)

        private fun decodeCString(bytes: ByteArray): String {
            var end = bytes.size
            while (end > 0 && bytes[end - 1] == 0.toByte()) {
                end--
            }
            return String(bytes, 0, end, Charsets.UTF_8)
        }
    }
}
