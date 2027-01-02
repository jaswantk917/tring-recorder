package io.github.jaswantk917.tring.recorder.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure-Kotlin port of BoringSSL's `crypto/curve25519/spake25519.cc` matching AOSP
 * `packages/modules/adb/pairing_auth/pairing_auth.cpp`.
 *
 * BoringSSL's SPAKE2-Ed25519 construction differs from draft-irtf-cfrg-spake2 in five wire-critical
 * ways that this implementation reproduces bit-for-bit:
 * 1. Bare 32-byte compressed Ed25519 points on the wire (no side-prefix byte).
 * 2. BoringSSL's iterated-SHA256 `M` and `N` points (which have non-trivial cofactor components).
 * 3. Ephemeral scalar `x = (rand64 mod L) * 8`, kept as an unreduced 256-bit integer.
 * 4. Password scalar `w = SHA-512(password) mod L` with its bottom 3 bits cleared sequentially via
 *    `+L`, `+2L`, `+4L` (keeping `w < 8L` unreduced for full 256-bit multiplication on `M`/`N`).
 * 5. 64-byte SHA-512 transcript over six 8-byte little-endian length-prefixed fields:
 *    `(aliceName, bobName, aliceMsg, bobMsg, dhSharedPoint, SHA-512(password))`, where ADB passes
 *    NUL-terminated `"adb pair client\u0000"` and `"adb pair server\u0000"` (16 bytes each).
 */
class Spake25519(
    val role: Role,
    myName: ByteArray = if (role == Role.Client) ADB_CLIENT_NAME else ADB_SERVER_NAME,
    theirName: ByteArray = if (role == Role.Client) ADB_SERVER_NAME else ADB_CLIENT_NAME,
) {
    enum class Role { Client, Server }

    private enum class State { Init, MsgGenerated, Finished }

    private val myName: ByteArray = myName.copyOf()
    private val theirName: ByteArray = theirName.copyOf()
    private var state: State = State.Init

    private var privateKey: BigInteger = BigInteger.ZERO
    private var passwordScalar: BigInteger = BigInteger.ZERO
    private var passwordHash: ByteArray = ByteArray(0)
    private var myMsg: ByteArray = ByteArray(0)

    /** Generates the 32-byte SPAKE2 public message for [password]. May only be called once. */
    fun generateMessage(password: ByteArray): ByteArray {
        val seed = ByteArray(64)
        SecureRandom().nextBytes(seed)
        return generateMessageWithSeed(password, seed)
    }

    /** Deterministic variant for unit testing against BoringSSL Known Answer Tests. */
    internal fun generateMessageWithSeed(password: ByteArray, ephemeralSeed64: ByteArray): ByteArray {
        check(state == State.Init) { "SPAKE2 message already generated" }
        require(ephemeralSeed64.size == 64) { "ephemeralSeed64 must be 64 bytes" }

        // BoringSSL: x25519_sc_reduce(private_tmp); left_shift_3(private_tmp);
        val privReduced = littleEndianToBigInt(ephemeralSeed64).mod(L)
        privateKey = privReduced.shiftLeft(3)

        val pPoint = scalarMult(privateKey, BASE_POINT)

        // BoringSSL: SHA512(password) -> saved as 64-byte password_hash, then reduced mod L
        // and low 3 bits cleared sequentially by adding L, 2*L, 4*L.
        passwordHash = sha512(password)
        passwordScalar = computePasswordScalar(passwordHash)

        val maskBase = if (role == Role.Client) POINT_M else POINT_N
        val mask = scalarMult(passwordScalar, maskBase)
        val pStar = pPoint.add(mask)

        myMsg = pStar.toBytes()
        state = State.MsgGenerated
        return myMsg.copyOf()
    }

    /**
     * Processes the peer's 32-byte SPAKE2 message and returns the 64-byte shared key material.
     * Single-use: transitions to [State.Finished] regardless of success or failure.
     */
    fun processMessage(theirMessage: ByteArray): ByteArray {
        check(state == State.MsgGenerated) { "SPAKE2 must generateMessage() before processMessage()" }
        state = State.Finished
        require(theirMessage.size == MESSAGE_SIZE) {
            "Expected $MESSAGE_SIZE-byte SPAKE2 message, got ${theirMessage.size}"
        }

        val qStar = ExtendedPoint.fromBytes(theirMessage)
            ?: throw IllegalArgumentException("Peer SPAKE2 message is not a valid Ed25519 point")

        val peerMaskBase = if (role == Role.Client) POINT_N else POINT_M
        val peersMask = scalarMult(passwordScalar, peerMaskBase)
        val qExt = qStar.add(peersMask.negate())

        val dhSharedEncoded = scalarMult(privateKey, qExt).toBytes()

        val md = MessageDigest.getInstance("SHA-512")
        if (role == Role.Client) {
            updateWithLengthPrefix(md, myName)
            updateWithLengthPrefix(md, theirName)
            updateWithLengthPrefix(md, myMsg)
            updateWithLengthPrefix(md, theirMessage)
        } else {
            updateWithLengthPrefix(md, theirName)
            updateWithLengthPrefix(md, myName)
            updateWithLengthPrefix(md, theirMessage)
            updateWithLengthPrefix(md, myMsg)
        }
        updateWithLengthPrefix(md, dhSharedEncoded)
        updateWithLengthPrefix(md, passwordHash)
        return md.digest()
    }

    internal data class ExtendedPoint(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger,
    ) {
        fun negate(): ExtendedPoint = ExtendedPoint(modNeg(x), y, z, modNeg(t))

        /**
         * Complete unified addition on twisted Edwards curve `-x^2 + y^2 = 1 + d*x^2*y^2`
         * (Hisil-Wong-Carter-Dawson 2008 / RFC 8032 §5.1.4). Valid for all point pairs.
         */
        fun add(other: ExtendedPoint): ExtendedPoint {
            val a = modSub(y, x).multiply(modSub(other.y, other.x)).mod(P)
            val b = modAdd(y, x).multiply(modAdd(other.y, other.x)).mod(P)
            val c = t.multiply(D2).mod(P).multiply(other.t).mod(P)
            val d = z.multiply(other.z).shiftLeft(1).mod(P)
            val e = modSub(b, a)
            val f = modSub(d, c)
            val g = modAdd(d, c)
            val h = modAdd(b, a)
            return ExtendedPoint(
                x = e.multiply(f).mod(P),
                y = g.multiply(h).mod(P),
                z = f.multiply(g).mod(P),
                t = e.multiply(h).mod(P),
            )
        }

        /** Dedicated doubling for `a = -1` twisted Edwards extended coordinates (RFC 8032 §5.1.4). */
        fun double(): ExtendedPoint {
            val a = x.multiply(x).mod(P)
            val b = y.multiply(y).mod(P)
            val c = z.multiply(z).shiftLeft(1).mod(P)
            val h = modAdd(a, b)
            val xPlusY = modAdd(x, y)
            val e = modSub(h, xPlusY.multiply(xPlusY).mod(P))
            val g = modSub(a, b)
            val f = modAdd(c, g)
            return ExtendedPoint(
                x = e.multiply(f).mod(P),
                y = g.multiply(h).mod(P),
                z = f.multiply(g).mod(P),
                t = e.multiply(h).mod(P),
            )
        }

        fun toAffine(): Pair<BigInteger, BigInteger> {
            val zInv = z.modInverse(P)
            return x.multiply(zInv).mod(P) to y.multiply(zInv).mod(P)
        }

        /** Encodes into the 32-byte compressed Ed25519 representation (`y` LE with `x & 1` in bit 255). */
        fun toBytes(): ByteArray {
            val (ax, ay) = toAffine()
            val out = bigIntToLittleEndian32(ay)
            if (ax.testBit(0)) {
                out[31] = (out[31].toInt() or 0x80).toByte()
            }
            return out
        }

        companion object {
            val IDENTITY = ExtendedPoint(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

            fun fromAffine(x: BigInteger, y: BigInteger): ExtendedPoint =
                ExtendedPoint(x, y, BigInteger.ONE, x.multiply(y).mod(P))

            /**
             * Decodes a 32-byte compressed Ed25519 point matching BoringSSL's
             * `x25519_ge_frombytes_vartime`. Returns `null` if the bytes do not encode a curve point.
             */
            fun fromBytes(encoded: ByteArray): ExtendedPoint? {
                if (encoded.size != MESSAGE_SIZE) return null
                val sign = (encoded[31].toInt() ushr 7) and 1
                val yBytes = encoded.copyOf()
                yBytes[31] = (yBytes[31].toInt() and 0x7f).toByte()
                val y = littleEndianToBigInt(yBytes)
                if (y >= P) return null

                val y2 = y.multiply(y).mod(P)
                val u = modSub(y2, BigInteger.ONE)
                val v = modAdd(D.multiply(y2).mod(P), BigInteger.ONE)
                val w = u.multiply(v).mod(P)
                var x = u.multiply(w.modPow(P_MINUS_5_OVER_8, P)).mod(P)

                val vxx = v.multiply(x).mod(P).multiply(x).mod(P)
                if (vxx != u) {
                    if (modAdd(vxx, u) != BigInteger.ZERO) return null
                    x = x.multiply(SQRT_M1).mod(P)
                }

                val xOdd = if (x.testBit(0)) 1 else 0
                if (xOdd != sign) {
                    x = modNeg(x)
                }
                return fromAffine(x, y)
            }
        }
    }

    companion object {
        /** AOSP `pairing_auth.cpp`: `static const uint8_t kClientName[] = "adb pair client";` (`sizeof` = 16). */
        val ADB_CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)

        /** AOSP `pairing_auth.cpp`: `static const uint8_t kServerName[] = "adb pair server";` (`sizeof` = 16). */
        val ADB_SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)

        const val MESSAGE_SIZE = 32
        const val KEY_SIZE = 64

        /** Field prime `p = 2^255 - 19`. */
        internal val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))

        /** Prime-order subgroup order `L = 2^252 + 27742317777372353535851937790883648493`. */
        internal val L: BigInteger = BigInteger.ONE.shiftLeft(252)
            .add(BigInteger("27742317777372353535851937790883648493"))

        /** Curve parameter `d = -121665 / 121666 mod p`. */
        internal val D: BigInteger = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P))
            .mod(P)

        private val D2: BigInteger = D.shiftLeft(1).mod(P)
        private val P_MINUS_5_OVER_8: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)
        private val SQRT_M1: BigInteger = BigInteger.TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

        /** Ed25519 base point `B = (x, 4/5)` with `x` even. */
        internal val BASE_POINT: ExtendedPoint = ExtendedPoint.fromAffine(
            BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
        )

        /** BoringSSL `spake25519.cc` point `M` (`5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e`). */
        internal val POINT_M: ExtendedPoint = ExtendedPoint.fromAffine(
            BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"),
            BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"),
        )

        /** BoringSSL `spake25519.cc` point `N` (`10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778`). */
        internal val POINT_N: ExtendedPoint = ExtendedPoint.fromAffine(
            BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"),
            BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"),
        )

        private fun modAdd(a: BigInteger, b: BigInteger): BigInteger {
            val s = a.add(b)
            return if (s >= P) s.subtract(P) else s
        }

        private fun modSub(a: BigInteger, b: BigInteger): BigInteger {
            val d = a.subtract(b)
            return if (d.signum() < 0) d.add(P) else d
        }

        private fun modNeg(a: BigInteger): BigInteger =
            if (a.signum() == 0) BigInteger.ZERO else P.subtract(a)

        /**
         * Computes BoringSSL's unreduced password scalar:
         * `s = littleEndian(passwordHash) mod L`, then sequentially adds `L`, `2L`, `4L` whenever
         * bits 0, 1, 2 of the running value are set so `s` is a multiple of 8 in `[0, 8L - 1]`.
         */
        internal fun computePasswordScalar(passwordHash: ByteArray): BigInteger {
            var s = littleEndianToBigInt(passwordHash).mod(L)
            if (s.testBit(0)) s = s.add(L)
            if (s.testBit(1)) s = s.add(L.shiftLeft(1))
            if (s.testBit(2)) s = s.add(L.shiftLeft(2))
            return s
        }

        /**
         * Full 256-bit unreduced 4-bit-window scalar multiplication `scalar * point`.
         * Does NOT reduce [scalar] mod [L], preserving cofactor behavior on `M` and `N`.
         */
        internal fun scalarMult(scalar: BigInteger, point: ExtendedPoint): ExtendedPoint {
            require(scalar.signum() >= 0 && scalar.bitLength() <= 256) {
                "Scalar must be an unsigned 256-bit integer"
            }
            val table = Array(16) { ExtendedPoint.IDENTITY }
            table[1] = point
            for (i in 2 until 16) {
                table[i] = table[i - 1].add(point)
            }
            var acc = ExtendedPoint.IDENTITY
            val scalarBytes = bigIntToLittleEndian32(scalar)
            for (byteIdx in 31 downTo 0) {
                val b = scalarBytes[byteIdx].toInt() and 0xff
                acc = acc.double().double().double().double()
                acc = acc.add(table[b ushr 4])
                acc = acc.double().double().double().double()
                acc = acc.add(table[b and 0x0f])
            }
            return acc
        }

        internal fun littleEndianToBigInt(bytes: ByteArray): BigInteger {
            val be = ByteArray(bytes.size)
            for (i in bytes.indices) {
                be[bytes.size - 1 - i] = bytes[i]
            }
            return BigInteger(1, be)
        }

        internal fun bigIntToLittleEndian32(value: BigInteger): ByteArray {
            val out = ByteArray(32)
            val be = value.toByteArray()
            var srcStart = 0
            while (srcStart < be.size && be[srcStart] == 0.toByte()) {
                srcStart++
            }
            val len = be.size - srcStart
            require(len <= 32) { "Value exceeds 256 bits ($len bytes)" }
            for (i in 0 until len) {
                out[i] = be[be.size - 1 - i]
            }
            return out
        }

        private fun sha512(data: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-512").digest(data)

        private fun updateWithLengthPrefix(md: MessageDigest, data: ByteArray) {
            val lenBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(data.size.toLong())
                .array()
            md.update(lenBuf)
            md.update(data)
        }
    }
}
