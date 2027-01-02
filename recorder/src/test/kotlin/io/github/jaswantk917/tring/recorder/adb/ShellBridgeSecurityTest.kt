package io.github.jaswantk917.tring.recorder.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ShellBridgeSecurityTest {

    @Test
    fun trustedUidAllowsOnlyRootAndShell() {
        assertTrue(ShellBridgeSecurity.isTrustedUid(0))
        assertTrue(ShellBridgeSecurity.isTrustedUid(2000))

        assertFalse(ShellBridgeSecurity.isTrustedUid(-1))
        assertFalse(ShellBridgeSecurity.isTrustedUid(1000))
        assertFalse(ShellBridgeSecurity.isTrustedUid(1999))
        assertFalse(ShellBridgeSecurity.isTrustedUid(2001))
        assertFalse(ShellBridgeSecurity.isTrustedUid(10_123))
    }

    @Test
    fun generatedLaunchTokenIs256BitLowercaseHexAndUnique() {
        val first = ShellBridgeSecurity.generateLaunchToken()
        val second = ShellBridgeSecurity.generateLaunchToken()

        assertEquals(64, first.length)
        assertEquals(64, second.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(second.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(first, second)
    }

    @Test
    fun tokenComparisonIsStrictAndRejectsTampering() {
        val expected = ShellBridgeSecurity.generateLaunchToken()
        assertTrue(ShellBridgeSecurity.tokensMatch(expected, expected))

        // Single-character flip at start, middle, and end
        val flippedStart = (if (expected[0] == 'a') 'b' else 'a') + expected.substring(1)
        val mid = expected.length / 2
        val flippedMid = expected.substring(0, mid) +
            (if (expected[mid] == '0') '1' else '0') +
            expected.substring(mid + 1)
        val flippedEnd = expected.dropLast(1) + (if (expected.last() == 'f') 'e' else 'f')

        assertFalse(ShellBridgeSecurity.tokensMatch(expected, flippedStart))
        assertFalse(ShellBridgeSecurity.tokensMatch(expected, flippedMid))
        assertFalse(ShellBridgeSecurity.tokensMatch(expected, flippedEnd))
        assertFalse(ShellBridgeSecurity.tokensMatch(expected, expected.uppercase()))

        // Null, blank, and undersized tokens must always fail even when identical
        assertFalse(ShellBridgeSecurity.tokensMatch(null, expected))
        assertFalse(ShellBridgeSecurity.tokensMatch(expected, null))
        assertFalse(ShellBridgeSecurity.tokensMatch("", ""))
        assertFalse(ShellBridgeSecurity.tokensMatch("deadbeef", "deadbeef"))
    }

    @Test
    fun staleDaemonVersionRequiresReplacement() {
        assertFalse(ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion = 34, appVersion = 34))
        assertTrue(ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion = 33, appVersion = 34))
        assertTrue(ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion = 35, appVersion = 34))
        assertTrue(ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion = 0, appVersion = 34))
        assertTrue(ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion = -1, appVersion = 34))
    }

    @Test
    fun autoDisableWifiAdbRequiresBothUsbDebuggingAndWriteSecureSettings() {
        // Safe to turn off adb_wifi_enabled only when adb_enabled == 1 keeps adbd's cgroup alive
        assertTrue(ShellAutoStarter.shouldAutoDisableWifiAdb(adbEnabled = 1, hasWriteSecureSettings = true))

        // CRITICAL cgroup invariant: never disable adb_wifi_enabled when USB debugging is off
        assertFalse(ShellAutoStarter.shouldAutoDisableWifiAdb(adbEnabled = 0, hasWriteSecureSettings = true))
        assertFalse(ShellAutoStarter.shouldAutoDisableWifiAdb(adbEnabled = 1, hasWriteSecureSettings = false))
        assertFalse(ShellAutoStarter.shouldAutoDisableWifiAdb(adbEnabled = 0, hasWriteSecureSettings = false))
        assertFalse(ShellAutoStarter.shouldAutoDisableWifiAdb(adbEnabled = -1, hasWriteSecureSettings = true))
    }

    @Test
    fun mdnsFilterAcceptsOnlyLoopbackAndThisDevicesLanAddresses() {
        val myWifiIp = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 42))
        val otherPhoneIp = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 99))
        val loopbackV4 = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val loopbackV6 = InetAddress.getByName("::1")
        val mappedMyWifi = InetAddress.getByAddress(
            byteArrayOf(
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0xFF.toByte(), 0xFF.toByte(),
                192.toByte(), 168.toByte(), 1, 42,
            ),
        )

        val localSet = setOf(AdbMdnsFilter.AddressBytes(myWifiIp.address))

        assertTrue(AdbMdnsFilter.isLocalDeviceAddress(loopbackV4, emptySet()))
        assertTrue(AdbMdnsFilter.isLocalDeviceAddress(loopbackV6, emptySet()))
        assertTrue(AdbMdnsFilter.isLocalDeviceAddress(myWifiIp, localSet))
        assertTrue(AdbMdnsFilter.isLocalDeviceAddress(mappedMyWifi, localSet))
        assertFalse(AdbMdnsFilter.isLocalDeviceAddress(otherPhoneIp, localSet))

        assertTrue(AdbMdnsFilter.isAnyLocalDeviceAddress(listOf(otherPhoneIp, myWifiIp), localSet))
        assertFalse(AdbMdnsFilter.isAnyLocalDeviceAddress(listOf(otherPhoneIp), localSet))
    }

    @Test
    fun mdnsPortAndServiceTypeValidation() {
        assertFalse(AdbMdnsFilter.isValidPort(-1))
        assertFalse(AdbMdnsFilter.isValidPort(0))
        assertFalse(AdbMdnsFilter.isValidPort(65_536))
        assertTrue(AdbMdnsFilter.isValidPort(1))
        assertTrue(AdbMdnsFilter.isValidPort(37_123))
        assertTrue(AdbMdnsFilter.isValidPort(65_535))

        assertTrue(AdbMdns.matchesServiceType("_adb-tls-pairing._tcp.", AdbMdns.SERVICE_TYPE_PAIRING))
        assertTrue(AdbMdns.matchesServiceType("_adb-tls-pairing._tcp", AdbMdns.SERVICE_TYPE_PAIRING))
        assertFalse(AdbMdns.matchesServiceType("_adb-tls-connect._tcp.", AdbMdns.SERVICE_TYPE_PAIRING))
    }

    @Test
    fun daemonArgsParseIsolatesDebugAndReleaseUidsAndBuildsQuotedLaunchCommand() {
        val token = ShellBridgeSecurity.generateLaunchToken()
        val parsed = ShellDaemonConfigParser.parse(
            arrayOf(
                "--pkg", "io.github.jaswantk917.tring.recorder.debug",
                "--authority", "io.github.jaswantk917.tring.recorder.debug.shellbridge",
                "--uid", "1010255",
                "--token", token,
                "--version", "34",
            ),
        )
        assertNotNull(parsed)
        parsed!!
        assertEquals("io.github.jaswantk917.tring.recorder.debug", parsed.packageName)
        assertEquals("io.github.jaswantk917.tring.recorder.debug.shellbridge", parsed.authority)
        assertEquals(1010255, parsed.ownerUid)
        assertEquals(10, parsed.userId)
        assertEquals("/data/local/tmp/tring_shell_1010255.pid", parsed.pidFilePath)
        assertNotEquals(
            ShellDaemonConfigParser.pidFilePathForUid(10_255),
            ShellDaemonConfigParser.pidFilePathForUid(10_256),
        )

        val cmd = ShellDaemonConfigParser.buildLaunchCommand(
            apkPath = "/data/app/~~abc==/io.github.jaswantk917.tring.recorder/base.apk",
            config = parsed,
        )
        assertTrue(cmd.contains("trap '' HUP"))
        assertTrue(cmd.contains("nohup setsid app_process /system/bin"))
        assertTrue(cmd.contains("--nice-name=tring_shell"))
        assertTrue(cmd.contains(ShellDaemonMain::class.java.name))
        assertTrue(cmd.contains("--uid 1010255"))
        assertTrue(cmd.contains("--version 34"))
        assertTrue(cmd.contains("'$token'"))
        assertTrue(cmd.endsWith(">/dev/null 2>&1 </dev/null &"))
    }

    @Test
    fun daemonArgsRejectInvalidInputsAndDefaultAuthority() {
        val token = ShellBridgeSecurity.generateLaunchToken()
        val withDefaultAuthority = ShellDaemonConfigParser.parse(
            arrayOf("--pkg", "io.github.jaswantk917.tring.recorder", "--uid", "10200", "--token", token, "--version", "34"),
        )
        assertNotNull(withDefaultAuthority)
        assertEquals(
            "io.github.jaswantk917.tring.recorder.shellbridge",
            withDefaultAuthority!!.authority,
        )

        assertNull(ShellDaemonConfigParser.parse(arrayOf("--pkg", "a.b", "--uid", "10200", "--token", "short", "--version", "34")))
        assertNull(ShellDaemonConfigParser.parse(arrayOf("--pkg", "a.b", "--uid", "-1", "--token", token, "--version", "34")))
        assertNull(ShellDaemonConfigParser.parse(arrayOf("--pkg", "a.b", "--uid", "10200", "--token", token, "--version", "0")))
        assertNull(ShellDaemonConfigParser.parse(arrayOf("--uid", "10200", "--token", token, "--version", "34")))

        assertEquals("'a'\\''b'", ShellDaemonConfigParser.shellQuote("a'b"))
    }

    @Test
    fun pairingCodeSanitizerStripsFormattingCharacters() {
        assertEquals("123456", AdbPairingService.sanitizePairingCode("123 456"))
        assertEquals("123456", AdbPairingService.sanitizePairingCode("123-456"))
        assertEquals("042819", AdbPairingService.sanitizePairingCode(" 042819\n"))
        assertEquals("", AdbPairingService.sanitizePairingCode("abc"))
    }
}
