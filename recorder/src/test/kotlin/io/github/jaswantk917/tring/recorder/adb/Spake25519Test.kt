package io.github.jaswantk917.tring.recorder.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class Spake25519Test {

    @Test
    fun `M and N match BoringSSL seed derivation and precomputation tables`() {
        val derivedM = deriveBoringSslPoint("edwards25519 point generation seed (M)")
        val derivedN = deriveBoringSslPoint("edwards25519 point generation seed (N)")

        assertEquals(Spake25519.POINT_M.toAffine(), derivedM.toAffine())
        assertEquals(Spake25519.POINT_N.toAffine(), derivedN.toAffine())

        assertEquals(
            "5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e",
            Spake25519.POINT_M.toBytes().toHex(),
        )
        assertEquals(
            "10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778",
            Spake25519.POINT_N.toBytes().toHex(),
        )

        // Verify against BoringSSL spake25519.cc kSpakeMSmallPrecomp & kSpakeNSmallPrecomp entries:
        // Entry i=2 corresponds to scalar 2^64; entry i=15 corresponds to 2^192 + 2^128 + 2^64 + 1.
        val two64 = BigInteger.ONE.shiftLeft(64)
        val m2 = Spake25519.scalarMult(two64, Spake25519.POINT_M).toAffine()
        val n2 = Spake25519.scalarMult(two64, Spake25519.POINT_N).toAffine()
        assertEquals(
            "0389afc0612d9e35eb0e03e0",
            Spake25519.bigIntToLittleEndian32(m2.first).copyOf(12).toHex(),
        )
        assertEquals(
            "93f157976ef06e45374af40b",
            Spake25519.bigIntToLittleEndian32(n2.first).copyOf(12).toHex(),
        )

        val k15 = BigInteger.ONE.shiftLeft(192)
            .add(BigInteger.ONE.shiftLeft(128))
            .add(BigInteger.ONE.shiftLeft(64))
            .add(BigInteger.ONE)
        val m15 = Spake25519.scalarMult(k15, Spake25519.POINT_M).toAffine()
        val n15 = Spake25519.scalarMult(k15, Spake25519.POINT_N).toAffine()
        assertEquals(
            "a6768128b265e84714c63906",
            Spake25519.bigIntToLittleEndian32(m15.second).copyOfRange(20, 32).toHex(),
        )
        assertEquals(
            "72460407f25bf407d1f45971",
            Spake25519.bigIntToLittleEndian32(n15.second).copyOfRange(20, 32).toHex(),
        )

        // Base point B has prime order L; M and N have full order 8*L (cofactor != 1).
        val idBytes = Spake25519.ExtendedPoint.IDENTITY.toBytes()
        assertArrayEquals(idBytes, Spake25519.scalarMult(Spake25519.L, Spake25519.BASE_POINT).toBytes())
        assertFalse(idBytes.contentEquals(Spake25519.scalarMult(Spake25519.L, Spake25519.POINT_M).toBytes()))
        assertFalse(idBytes.contentEquals(Spake25519.scalarMult(Spake25519.L, Spake25519.POINT_N).toBytes()))
        assertArrayEquals(
            idBytes,
            Spake25519.scalarMult(Spake25519.L.shiftLeft(3), Spake25519.POINT_M).toBytes(),
        )
        assertArrayEquals(
            idBytes,
            Spake25519.scalarMult(Spake25519.L.shiftLeft(3), Spake25519.POINT_N).toBytes(),
        )
    }

    @Test
    fun `password scalar clearing always produces multiple of 8 under 8L and preserves cofactor`() {
        val eightL = Spake25519.L.shiftLeft(3)
        val seenResidues = mutableSetOf<Int>()
        for (i in 0 until 128) {
            val hash = MessageDigest.getInstance("SHA-512").digest("test-pw-$i".toByteArray())
            val reduced = Spake25519.littleEndianToBigInt(hash).mod(Spake25519.L)
            seenResidues += reduced.and(BigInteger.valueOf(7)).toInt()

            val adjusted = Spake25519.computePasswordScalar(hash)
            assertEquals(BigInteger.ZERO, adjusted.and(BigInteger.valueOf(7)))
            assertTrue(adjusted < eightL)
            assertEquals(reduced, adjusted.mod(Spake25519.L))
        }
        assertEquals((0..7).toSet(), seenResidues)
    }

    @Test
    fun `BoringSSL Known Answer Test vectors match byte-for-byte`() {
        val seedA = ByteArray(64) { (it + 1).toByte() }
        val seedB = ByteArray(64) { (it + 65).toByte() }

        // KAT 1: 6-digit code + 64-byte TLS exporter material with ADB identities.
        val pw1 = "123456".toByteArray(Charsets.UTF_8) + ByteArray(64) { it.toByte() }
        val alice1 = Spake25519(Spake25519.Role.Client)
        val bob1 = Spake25519(Spake25519.Role.Server)
        val msgA1 = alice1.generateMessageWithSeed(pw1, seedA)
        val msgB1 = bob1.generateMessageWithSeed(pw1, seedB)
        val keyA1 = alice1.processMessage(msgB1)
        val keyB1 = bob1.processMessage(msgA1)

        assertEquals(
            "18021ab6f94baaad3f460edc2d2af18255f1f3f783346fe32c5d7c59ba508794",
            msgA1.toHex(),
        )
        assertEquals(
            "8fde901cb926026cc019593e933bfc3b530263f7c633ec6ae813463ff2c2f3a6",
            msgB1.toHex(),
        )
        assertArrayEquals(keyA1, keyB1)
        assertEquals(
            "b4d612c372ffe68abdadc42cb3e8ec1982ebe2f54b45d3172077fa47a4efb67a" +
                "3d7cb8b48ea8b2047a42b5feee00463cc7821540fda3a51b9fff0721478bcf85",
            keyA1.toHex(),
        )
        assertEquals(
            "1c7aa83330c2766863800b560532c456",
            AdbPairingClient.PairingCipher.deriveAes128Key(keyA1).toHex(),
        )

        // KAT 2: password where reduced s0 mod 8 == 5, triggering ALL THREE (+L, +2L, +4L) additions.
        val pw2 = "pw-12".toByteArray(Charsets.UTF_8)
        val alice2 = Spake25519(Spake25519.Role.Client)
        val bob2 = Spake25519(Spake25519.Role.Server)
        val msgA2 = alice2.generateMessageWithSeed(pw2, seedA)
        val msgB2 = bob2.generateMessageWithSeed(pw2, seedB)
        val keyA2 = alice2.processMessage(msgB2)
        val keyB2 = bob2.processMessage(msgA2)

        assertEquals(
            "30b145f126d281bee54e2d3974ecb536dc0ba8140e1385c69e7b03ce7bf07f96",
            msgA2.toHex(),
        )
        assertEquals(
            "283bd32e2ef7a982944b91dfa8a507cefa8322bd3034e7797b7fd0ef7e9ba695",
            msgB2.toHex(),
        )
        assertArrayEquals(keyA2, keyB2)
        assertEquals(
            "a03e88ccd927664eeb7a855cacdc29f0a7501944dd1ec81a0f872b3666801bc6" +
                "48f3d6343d3842ca937c81172cc8b3e025fd2b49259f34147b24511a6d42e5c5",
            keyA2.toHex(),
        )
    }

    @Test
    fun `Spake25519 randomized agreement, wrong password, wrong identities, and invalid points`() {
        // 8 randomized Alice-Bob agreements (matching BoringSSL spake25519_test.cc)
        var previousKey: ByteArray? = null
        repeat(8) { idx ->
            val pw = "code-$idx-".toByteArray() + ByteArray(64) { (it * 7 + idx).toByte() }
            val alice = Spake25519(Spake25519.Role.Client)
            val bob = Spake25519(Spake25519.Role.Server)
            val msgA = alice.generateMessage(pw)
            val msgB = bob.generateMessage(pw)
            assertEquals(32, msgA.size)
            assertEquals(32, msgB.size)

            val keyA = alice.processMessage(msgB)
            val keyB = bob.processMessage(msgA)
            assertEquals(64, keyA.size)
            assertArrayEquals(keyA, keyB)
            if (previousKey != null) {
                assertFalse(previousKey.contentEquals(keyA))
            }
            previousKey = keyA
        }

        // Wrong password -> keys must diverge
        val aliceWrong = Spake25519(Spake25519.Role.Client)
        val bobWrong = Spake25519(Spake25519.Role.Server)
        val msgAW = aliceWrong.generateMessage("123456".toByteArray())
        val msgBW = bobWrong.generateMessage("123457".toByteArray())
        assertFalse(aliceWrong.processMessage(msgBW).contentEquals(bobWrong.processMessage(msgAW)))

        // Wrong identities (e.g. missing NUL terminator) -> keys must diverge
        val aliceBadId = Spake25519(
            Spake25519.Role.Client,
            myName = "adb pair client".toByteArray(),
            theirName = "adb pair server".toByteArray(),
        )
        val bobAdbId = Spake25519(Spake25519.Role.Server)
        val m1 = aliceBadId.generateMessage("999999".toByteArray())
        val m2 = bobAdbId.generateMessage("999999".toByteArray())
        assertFalse(aliceBadId.processMessage(m2).contentEquals(bobAdbId.processMessage(m1)))

        // Non-canonical y >= p and off-curve points must be rejected
        val nonCanonical = ByteArray(32) { 0xff.toByte() }
        nonCanonical[31] = 0x7f
        assertNull(Spake25519.ExtendedPoint.fromBytes(nonCanonical))

        val aliceBadMsg = Spake25519(Spake25519.Role.Client)
        aliceBadMsg.generateMessage("111111".toByteArray())
        try {
            aliceBadMsg.processMessage(ByteArray(31))
            fail("Expected IllegalArgumentException for short message")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        // Single-use: second call after failure must also throw IllegalStateException
        try {
            aliceBadMsg.processMessage(ByteArray(32))
            fail("Expected IllegalStateException on second processMessage")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun `PairingCipher HKDF, sequence nonces, packet header, and PeerInfo framing`() {
        assertEquals(32, AdbPairingClient.PairingCipher.HKDF_INFO.size)
        assertEquals("000000000000000000000000", AdbPairingClient.PairingCipher.sequenceNonce(0L).toHex())
        assertEquals("010000000000000000000000", AdbPairingClient.PairingCipher.sequenceNonce(1L).toHex())
        assertEquals("000100000000000000000000", AdbPairingClient.PairingCipher.sequenceNonce(256L).toHex())

        val sharedKey = ByteArray(64) { (it + 3).toByte() }
        val sender = AdbPairingClient.PairingCipher(sharedKey)
        val receiver = AdbPairingClient.PairingCipher(sharedKey)

        val plain0 = "hello-0".toByteArray()
        val ct0 = sender.encrypt(plain0)
        assertEquals(plain0.size + 16, ct0.size)
        assertArrayEquals(plain0, receiver.decrypt(ct0))

        // Replaying ct0 at sequence=1 must fail with InvalidCode
        try {
            receiver.decrypt(ct0)
            fail("Expected replay rejection")
        } catch (_: AdbPairingException.InvalidCode) {
            // expected
        }

        // PacketHeader round-trip & validation
        val hdr = AdbPairingClient.PacketHeader(1, AdbPairingClient.TYPE_PEER_INFO, 8208)
        val encodedHdr = hdr.encode()
        assertEquals("010100002010", encodedHdr.toHex())
        assertEquals(hdr, AdbPairingClient.PacketHeader.decode(encodedHdr))

        // Invalid version, type, size=0, size > 16384 rejected
        for (bad in listOf(
            "020000000020",
            "010200000020",
            "010000000000",
            "010100004001",
        )) {
            try {
                AdbPairingClient.PacketHeader.decode(bad.fromHex())
                fail("Expected ProtocolError for header $bad")
            } catch (_: AdbPairingException.ProtocolError) {
                // expected
            }
        }

        // PeerInfo is always 8192 bytes and extracts NUL-terminated GUID
        val guidInfo = AdbPairingClient.encodePeerInfo(
            AdbPairingClient.PEER_INFO_TYPE_DEVICE_GUID,
            "adb-abc12345\u0000".toByteArray(),
        )
        assertEquals(8192, guidInfo.size)
        assertEquals("adb-abc12345", AdbPairingClient.parsePeerGuid(guidInfo))
    }

    @Test
    fun `AdbPairingClient full loopback round-trip succeeds on matching code and fails on wrong code`() {
        val key = AdbKey.generateEphemeral("tring++")
        val exported = ByteArray(64) { (it * 13 + 7).toByte() }
        val pool = Executors.newSingleThreadExecutor()

        try {
            // 1. Matching pairing code
            run {
                val c2sOut = PipedOutputStream()
                val c2sIn = PipedInputStream(c2sOut, 16384)
                val s2cOut = PipedOutputStream()
                val s2cIn = PipedInputStream(s2cOut, 16384)

                val serverFuture = pool.submit<ByteArray> {
                    runMockPairingServer(
                        input = DataInputStream(c2sIn),
                        output = DataOutputStream(s2cOut),
                        exported = exported,
                        serverCode = "482910",
                        deviceGuid = "adb-pixel-9-test",
                    )
                }

                val result = AdbPairingClient.exchangeProtocol(
                    input = DataInputStream(s2cIn),
                    output = DataOutputStream(c2sOut),
                    exportedKeyingMaterial = exported,
                    pairingCode = "482910",
                    adbPublicKey = key.adbPublicKey,
                )
                assertEquals("adb-pixel-9-test", result.peerGuid)

                val receivedPeerInfo = serverFuture.get(5, TimeUnit.SECONDS)
                assertEquals(8192, receivedPeerInfo.size)
                assertEquals(AdbPairingClient.PEER_INFO_TYPE_RSA_PUB_KEY, receivedPeerInfo[0])
                assertArrayEquals(
                    key.adbPublicKey,
                    receivedPeerInfo.copyOfRange(1, 1 + key.adbPublicKey.size),
                )
            }

            // 2. Wrong pairing code: server fails to decrypt PeerInfo and closes socket -> InvalidCode
            run {
                val c2sOut = PipedOutputStream()
                val c2sIn = PipedInputStream(c2sOut, 16384)
                val s2cOut = PipedOutputStream()
                val s2cIn = PipedInputStream(s2cOut, 16384)

                val serverFuture = pool.submit {
                    try {
                        runMockPairingServer(
                            input = DataInputStream(c2sIn),
                            output = DataOutputStream(s2cOut),
                            exported = exported,
                            serverCode = "482910",
                            deviceGuid = "adb-pixel-9-test",
                        )
                    } catch (_: AdbPairingException.InvalidCode) {
                        // Simulate adbd closing socket on failed PeerInfo decrypt
                        s2cOut.close()
                    }
                }

                try {
                    AdbPairingClient.exchangeProtocol(
                        input = DataInputStream(s2cIn),
                        output = DataOutputStream(c2sOut),
                        exportedKeyingMaterial = exported,
                        pairingCode = "000000",
                        adbPublicKey = key.adbPublicKey,
                    )
                    fail("Expected InvalidCode on wrong pairing code")
                } catch (_: AdbPairingException.InvalidCode) {
                    // expected
                }
                serverFuture.get(5, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `AdbKey generates valid X509v3 cert, exact 524-byte ADB RSAPublicKey struct, and valid SHA1 A_AUTH signature`() {
        val key = AdbKey.generateEphemeral("tring++")

        // 1. Self-signed X.509v3 cert checks
        val cert = key.certificate
        assertEquals(3, cert.version)
        assertEquals("SHA256withRSA", cert.sigAlgName)
        cert.checkValidity()
        cert.verify(cert.publicKey)
        val validityYears = (cert.notAfter.time - cert.notBefore.time) / (365L * 24 * 60 * 60 * 1000)
        assertTrue("Expected >= 10 years validity, got $validityYears", validityYears >= 10)
        val reparsed = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(cert.encoded)) as X509Certificate
        assertEquals(cert.publicKey, reparsed.publicKey)

        // 2. ADB RSAPublicKey 524-byte struct checks
        val pubText = String(key.adbPublicKey, Charsets.UTF_8)
        assertTrue(pubText.endsWith(" tring++\u0000"))
        val b64 = pubText.substringBefore(' ')
        val rawStruct = Base64.getDecoder().decode(b64)
        assertEquals(524, rawStruct.size)

        val buf = ByteBuffer.wrap(rawStruct).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.int) // modulus_size_words
        val n0inv = buf.int.toUInt().toLong()
        val modulusLe = ByteArray(256).also { buf.get(it) }
        val rrLe = ByteArray(256).also { buf.get(it) }
        val exponent = buf.int.toUInt().toLong()

        val rsaPub = cert.publicKey as RSAPublicKey
        assertEquals(rsaPub.publicExponent.toLong(), exponent)
        val decodedN = BigInteger(1, modulusLe.reversedArray())
        assertEquals(rsaPub.modulus, decodedN)

        // Verify n0inv * N[0] == -1 mod 2^32 (unsigned product mod 2^32)
        val n0 = rsaPub.modulus.and(BigInteger.valueOf(0xffffffffL)).toLong()
        assertEquals(0xffffffffL, (n0inv * n0) and 0xffffffffL)

        // Verify rr == (2^2048)^2 mod N
        val expectedRr = BigInteger.ONE.shiftLeft(2048).modPow(BigInteger.TWO, rsaPub.modulus)
        assertEquals(expectedRr, BigInteger(1, rrLe.reversedArray()))

        // 3. A_AUTH SHA-1 DigestInfo signature verification
        val msg = "adb-auth-token-check".toByteArray()
        val sha1Digest = MessageDigest.getInstance("SHA-1").digest(msg)
        val sigBytes = key.sign(sha1Digest)
        val verifier = Signature.getInstance("SHA1withRSA").apply {
            initVerify(rsaPub)
            update(msg)
        }
        assertTrue(verifier.verify(sigBytes))

        // 4. SSLContext initializes cleanly
        assertEquals("TLSv1.3", key.sslContext().protocol)
    }

    @Test
    fun `AdbClient connects over STLS TLSv1_3 with client cert and runs sequential shell commands`() {
        val clientKey = AdbKey.generateEphemeral("tring++")
        val serverKey = AdbKey.generateEphemeral("mock-adbd")
        val serverSslContext = buildServerSslContext(serverKey)

        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val serverTask = pool.submit<X509Certificate?> {
                serverSocket.accept().use { raw ->
                    val rawIn = DataInputStream(raw.getInputStream())
                    val rawOut = DataOutputStream(raw.getOutputStream())

                    val cnxn = AdbClient.AdbPacket.readFrom(rawIn)
                    assertEquals(AdbClient.A_CNXN, cnxn.command)

                    // Respond A_STLS and wait for client's A_STLS confirmation
                    rawOut.write(AdbClient.AdbPacket.encode(AdbClient.A_STLS, AdbClient.A_STLS_VERSION, 0, ByteArray(0)))
                    rawOut.flush()
                    val stlsReply = AdbClient.AdbPacket.readFrom(rawIn)
                    assertEquals(AdbClient.A_STLS, stlsReply.command)

                    // Upgrade to TLSv1.3 requiring a client certificate (like adbd)
                    val tls = serverSslContext.socketFactory
                        .createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
                    tls.useClientMode = false
                    tls.needClientAuth = true
                    tls.enabledProtocols = arrayOf("TLSv1.3")
                    tls.startHandshake()
                    val peerCert = tls.session.peerCertificates.firstOrNull() as? X509Certificate

                    val tlsIn = DataInputStream(tls.inputStream)
                    val tlsOut = DataOutputStream(tls.outputStream)

                    // Send A_CNXN with dataCheck == 0 (A_VERSION_SKIP_CHECKSUM behavior on Android 11+)
                    tlsOut.write(
                        encodePacketWithZeroChecksum(
                            AdbClient.A_CNXN,
                            AdbClient.A_VERSION,
                            AdbClient.A_MAXDATA,
                            "device::ro.product.name=test\u0000".toByteArray(),
                        ),
                    )
                    tlsOut.flush()

                    // Handle two sequential shell commands
                    for (expectedIndex in 1..2) {
                        val open = AdbClient.AdbPacket.readFrom(tlsIn)
                        assertEquals(AdbClient.A_OPEN, open.command)
                        val clientStreamId = open.arg0
                        val serverStreamId = 100 + expectedIndex
                        val service = String(open.data, Charsets.UTF_8).trimEnd('\u0000')
                        assertTrue(service.startsWith("shell:"))
                        val cmd = service.removePrefix("shell:")

                        tlsOut.write(AdbClient.AdbPacket.encode(AdbClient.A_OKAY, serverStreamId, clientStreamId, ByteArray(0)))
                        tlsOut.flush()

                        // Send two WRTE chunks with zero checksum (verifying A_VERSION_SKIP_CHECKSUM)
                        for (chunk in listOf("out:$cmd:", "ok\n")) {
                            tlsOut.write(
                                encodePacketWithZeroChecksum(
                                    AdbClient.A_WRTE,
                                    serverStreamId,
                                    clientStreamId,
                                    chunk.toByteArray(),
                                ),
                            )
                            tlsOut.flush()
                            val okay = AdbClient.AdbPacket.readFrom(tlsIn)
                            assertEquals(AdbClient.A_OKAY, okay.command)
                            assertEquals(clientStreamId, okay.arg0)
                            assertEquals(serverStreamId, okay.arg1)
                        }

                        tlsOut.write(AdbClient.AdbPacket.encode(AdbClient.A_CLSE, serverStreamId, clientStreamId, ByteArray(0)))
                        tlsOut.flush()
                        val clse = AdbClient.AdbPacket.readFrom(tlsIn)
                        assertEquals(AdbClient.A_CLSE, clse.command)
                    }
                    peerCert
                }
            }

            AdbClient("127.0.0.1", serverSocket.localPort, clientKey).use { client ->
                val banner = client.connect()
                assertEquals("device::ro.product.name=test", banner)
                assertEquals("out:echo one:ok\n", client.shell("echo one"))
                assertEquals("out:id:ok\n", client.shell("id"))
            }

            val presentedCert = serverTask.get(10, TimeUnit.SECONDS)
            assertEquals(clientKey.certificate.publicKey, presentedCert?.publicKey)
        } finally {
            serverSocket.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `AdbClient supports legacy A_AUTH signature-then-pubkey fallback and rejects malformed packets`() {
        val clientKey = AdbKey.generateEphemeral("tring++")
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val serverTask = pool.submit {
                serverSocket.accept().use { raw ->
                    val rawIn = DataInputStream(raw.getInputStream())
                    val rawOut = DataOutputStream(raw.getOutputStream())

                    assertEquals(AdbClient.A_CNXN, AdbClient.AdbPacket.readFrom(rawIn).command)

                    // Challenge 1: client signs token
                    val token1 = ByteArray(20) { (it + 11).toByte() }
                    rawOut.write(AdbClient.AdbPacket.encode(AdbClient.A_AUTH, AdbClient.ADB_AUTH_TOKEN, 0, token1))
                    rawOut.flush()
                    val sigResp = AdbClient.AdbPacket.readFrom(rawIn)
                    assertEquals(AdbClient.A_AUTH, sigResp.command)
                    assertEquals(AdbClient.ADB_AUTH_SIGNATURE, sigResp.arg0)
                    assertEquals(256, sigResp.data.size)

                    // Challenge 2 (unrecognized signature): client sends ADB public key
                    val token2 = ByteArray(20) { (it + 31).toByte() }
                    rawOut.write(AdbClient.AdbPacket.encode(AdbClient.A_AUTH, AdbClient.ADB_AUTH_TOKEN, 0, token2))
                    rawOut.flush()
                    val pubResp = AdbClient.AdbPacket.readFrom(rawIn)
                    assertEquals(AdbClient.A_AUTH, pubResp.command)
                    assertEquals(AdbClient.ADB_AUTH_RSAPUBLICKEY, pubResp.arg0)
                    assertArrayEquals(clientKey.adbPublicKey, pubResp.data)

                    rawOut.write(
                        AdbClient.AdbPacket.encode(
                            AdbClient.A_CNXN,
                            AdbClient.A_VERSION,
                            AdbClient.A_MAXDATA,
                            "device::legacy\u0000".toByteArray(),
                        ),
                    )
                    rawOut.flush()
                }
            }

            AdbClient("127.0.0.1", serverSocket.localPort, clientKey).use { client ->
                assertEquals("device::legacy", client.connect())
            }
            serverTask.get(5, TimeUnit.SECONDS)
        } finally {
            serverSocket.close()
            pool.shutdownNow()
        }

        // Malformed packet validation: bad magic, bad checksum, oversized length
        val badMagic = AdbClient.AdbPacket.encode(AdbClient.A_CNXN, 0, 0, ByteArray(0)).apply {
            this[20] = (this[20].toInt() xor 0xff).toByte()
        }
        try {
            AdbClient.AdbPacket.readFrom(DataInputStream(ByteArrayInputStream(badMagic)))
            fail("Expected IOException for bad magic")
        } catch (_: java.io.IOException) {
            // expected
        }

        val badChecksum = AdbClient.AdbPacket.encode(AdbClient.A_WRTE, 1, 1, "abc".toByteArray()).apply {
            this[16] = (this[16].toInt() xor 0x01).toByte()
        }
        try {
            AdbClient.AdbPacket.readFrom(DataInputStream(ByteArrayInputStream(badChecksum)))
            fail("Expected IOException for bad checksum")
        } catch (_: java.io.IOException) {
            // expected
        }

        val oversized = ByteBuffer.allocate(AdbClient.AdbPacket.HEADER_LENGTH)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(AdbClient.A_WRTE)
            .putInt(1)
            .putInt(1)
            .putInt(AdbClient.A_MAXDATA + 1)
            .putInt(0)
            .putInt(AdbClient.A_WRTE.inv())
            .array()
        try {
            AdbClient.AdbPacket.readFrom(DataInputStream(ByteArrayInputStream(oversized)))
            fail("Expected IOException for oversized payload")
        } catch (_: java.io.IOException) {
            // expected
        }
    }

    @Test
    fun `AdbPairingClient normalizes codes and maps AEAD tag failure to InvalidCode`() {
        assertEquals("482910", AdbPairingClient.normalizeCode(" 482-910 \n"))
        assertEquals("", AdbPairingClient.normalizeCode("   --- "))

        // Wrong code where peer sends PeerInfo encrypted with different SPAKE2 key -> AEAD tag failure
        val key = AdbKey.generateEphemeral("tring++")
        val exported = ByteArray(64) { (it * 5 + 1).toByte() }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val c2sOut = PipedOutputStream()
            val c2sIn = PipedInputStream(c2sOut, 16384)
            val s2cOut = PipedOutputStream()
            val s2cIn = PipedInputStream(s2cOut, 16384)

            val serverFuture = pool.submit {
                val serverSpake = Spake25519(Spake25519.Role.Server)
                val serverMsg = serverSpake.generateMessage("111111".toByteArray() + exported)
                val cIn = DataInputStream(c2sIn)
                val sOut = DataOutputStream(s2cOut)
                val hdr = AdbPairingClient.PacketHeader.readFrom(cIn)
                val cMsg = ByteArray(hdr.payloadSize).also { cIn.readFully(it) }
                AdbPairingClient.writePacket(sOut, AdbPairingClient.TYPE_SPAKE2_MSG, serverMsg)
                val cipher = AdbPairingClient.PairingCipher(serverSpake.processMessage(cMsg))
                // Consume client's encrypted PeerInfo without rejecting, then send our own encrypted PeerInfo
                val pHdr = AdbPairingClient.PacketHeader.readFrom(cIn)
                cIn.readFully(ByteArray(pHdr.payloadSize))
                val serverPeer = AdbPairingClient.encodePeerInfo(
                    AdbPairingClient.PEER_INFO_TYPE_DEVICE_GUID,
                    "adb-wrong-key\u0000".toByteArray(),
                )
                AdbPairingClient.writePacket(sOut, AdbPairingClient.TYPE_PEER_INFO, cipher.encrypt(serverPeer))
            }

            try {
                AdbPairingClient.exchangeProtocol(
                    input = DataInputStream(s2cIn),
                    output = DataOutputStream(c2sOut),
                    exportedKeyingMaterial = exported,
                    pairingCode = "222222",
                    adbPublicKey = key.adbPublicKey,
                )
                fail("Expected InvalidCode on AEADBadTagException")
            } catch (_: AdbPairingException.InvalidCode) {
                // expected
            }
            serverFuture.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun runMockPairingServer(
        input: DataInputStream,
        output: DataOutputStream,
        exported: ByteArray,
        serverCode: String,
        deviceGuid: String,
    ): ByteArray {
        val password = serverCode.toByteArray(Charsets.UTF_8) + exported
        val serverSpake = Spake25519(Spake25519.Role.Server)
        val serverMsg = serverSpake.generateMessage(password)

        val clientSpakeHdr = AdbPairingClient.PacketHeader.readFrom(input)
        assertEquals(AdbPairingClient.TYPE_SPAKE2_MSG, clientSpakeHdr.type)
        val clientSpakeMsg = ByteArray(clientSpakeHdr.payloadSize).also { input.readFully(it) }

        AdbPairingClient.writePacket(output, AdbPairingClient.TYPE_SPAKE2_MSG, serverMsg)
        val keyMaterial = serverSpake.processMessage(clientSpakeMsg)
        val cipher = AdbPairingClient.PairingCipher(keyMaterial)

        val clientPeerHdr = AdbPairingClient.PacketHeader.readFrom(input)
        assertEquals(AdbPairingClient.TYPE_PEER_INFO, clientPeerHdr.type)
        val clientEncryptedPeer = ByteArray(clientPeerHdr.payloadSize).also { input.readFully(it) }
        val decryptedClientPeer = cipher.decrypt(clientEncryptedPeer)

        val serverPeer = AdbPairingClient.encodePeerInfo(
            AdbPairingClient.PEER_INFO_TYPE_DEVICE_GUID,
            "$deviceGuid\u0000".toByteArray(),
        )
        AdbPairingClient.writePacket(output, AdbPairingClient.TYPE_PEER_INFO, cipher.encrypt(serverPeer))
        return decryptedClientPeer
    }

    private fun buildServerSslContext(serverKey: AdbKey): SSLContext {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val privField = AdbKey::class.java.getDeclaredField("privateKey").apply { isAccessible = true }
        val priv = privField.get(serverKey) as java.security.PrivateKey
        ks.setKeyEntry("server", priv, CharArray(0), arrayOf(serverKey.certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, CharArray(0))
        }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(serverKey.certificate)
        }
        return SSLContext.getInstance("TLSv1.3").apply {
            init(kmf.keyManagers, arrayOf(trustAll), SecureRandom())
        }
    }

    private fun encodePacketWithZeroChecksum(command: Int, arg0: Int, arg1: Int, data: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(AdbClient.AdbPacket.HEADER_LENGTH + data.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(data.size)
            .putInt(0) // A_VERSION_SKIP_CHECKSUM
            .putInt(command.inv())
        if (data.isNotEmpty()) buf.put(data)
        return buf.array()
    }

    private fun deriveBoringSslPoint(seed: String): Spake25519.ExtendedPoint {
        val sha256 = MessageDigest.getInstance("SHA-256")
        var v = sha256.digest(seed.toByteArray(Charsets.US_ASCII))
        while (true) {
            val pt = Spake25519.ExtendedPoint.fromBytes(v)
            if (pt != null) return pt
            v = sha256.digest(v)
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray {
        require(length % 2 == 0)
        return ByteArray(length / 2) { i ->
            substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
