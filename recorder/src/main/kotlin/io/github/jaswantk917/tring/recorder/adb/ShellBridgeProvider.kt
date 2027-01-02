package io.github.jaswantk917.tring.recorder.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import io.github.jaswantk917.tring.recorder.BuildConfig
import io.github.jaswantk917.tring.recorder.IScreenShell
import io.github.jaswantk917.tring.recorder.Shell
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Shared IPC contract constants between [ShellDaemonMain] (UID 2000) and [ShellBridgeProvider]
 * (Tring++ app process).
 */
internal object ShellBridgeContract {
    const val METHOD_ATTACH = "attach"
    const val EXTRA_BINDER = "binder"
    const val EXTRA_VERSION = "version"
    const val EXTRA_PID = "pid"
    const val EXTRA_APP_TOKEN = "app_token"
    const val EXTRA_REJECTED = "rejected"
    const val AUTHORITY_SUFFIX = ".shellbridge"

    fun authorityFor(packageName: String): String = "$packageName$AUTHORITY_SUFFIX"
}

/**
 * Pure security and version-gate helpers for [ShellBridgeProvider], extracted so every gate
 * can be exhaustively verified with JVM unit tests.
 */
internal object ShellBridgeSecurity {
    const val TOKEN_BYTE_LENGTH = 32 // 256-bit launch token
    const val TOKEN_HEX_LENGTH = TOKEN_BYTE_LENGTH * 2
    private val TRUSTED_UIDS = setOf(0, 2000) // root or com.android.shell

    fun isTrustedUid(uid: Int): Boolean = uid in TRUSTED_UIDS

    /**
     * Constant-time verification of the 256-bit hex launch token passed by [ShellDaemonMain].
     */
    fun tokensMatch(expected: String?, actual: String?): Boolean {
        if (expected.isNullOrBlank() || actual.isNullOrBlank()) return false
        if (expected.length != TOKEN_HEX_LENGTH || actual.length != TOKEN_HEX_LENGTH) return false
        val expectedBytes = expected.toByteArray(StandardCharsets.UTF_8)
        val actualBytes = actual.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, actualBytes)
    }

    /**
     * Returns true when a connecting daemon was launched from an older/different APK build and
     * must be terminated so a fresh daemon from the current APK replaces it.
     */
    fun shouldReplaceDaemon(daemonVersion: Int, appVersion: Int): Boolean =
        daemonVersion <= 0 || daemonVersion != appVersion

    fun generateLaunchToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(TOKEN_BYTE_LENGTH)
        random.nextBytes(bytes)
        val hex = StringBuilder(TOKEN_HEX_LENGTH)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

/**
 * Protected [ContentProvider] receiving the live [IScreenShell] [android.os.IBinder] pushed by
 * our UID-2000 [ShellDaemonMain] daemon.
 *
 * Manifest protection (`permission="android.permission.INTERACT_ACROSS_USERS_FULL"`) plus
 * runtime UID (`0` or `2000`) and constant-time 256-bit launch-token checks ensure only the
 * daemon spawned by this exact Tring++ installation can attach.
 */
class ShellBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != ShellBridgeContract.METHOD_ATTACH) return null

        val callingUid = Binder.getCallingUid()
        if (!ShellBridgeSecurity.isTrustedUid(callingUid)) {
            Log.w(TAG, "rejected attach from untrusted uid=$callingUid")
            return null
        }

        val ctx = context?.applicationContext ?: return null
        val expectedToken = readLaunchToken(ctx)
        if (!ShellBridgeSecurity.tokensMatch(expectedToken, arg)) {
            Log.w(TAG, "rejected attach with invalid launch token (uid=$callingUid)")
            return null
        }

        val binder = extras?.getBinder(ShellBridgeContract.EXTRA_BINDER)
        if (binder == null || !runCatching { binder.pingBinder() }.getOrDefault(false)) {
            Log.w(TAG, "rejected attach with missing or dead binder")
            return null
        }

        val daemonVersion = extras.getInt(ShellBridgeContract.EXTRA_VERSION, 0)
        val daemonPid = extras.getInt(ShellBridgeContract.EXTRA_PID, -1)
        if (ShellBridgeSecurity.shouldReplaceDaemon(daemonVersion, BuildConfig.VERSION_CODE)) {
            Log.i(
                TAG,
                "replacing stale daemon version=$daemonVersion (app=${BuildConfig.VERSION_CODE}, pid=$daemonPid)",
            )
            runCatching { IScreenShell.Stub.asInterface(binder)?.destroy() }
            ShellAutoStarter.triggerQuickReconnect(ctx)
            return Bundle().apply {
                putBoolean(ShellBridgeContract.EXTRA_REJECTED, true)
            }
        }

        Log.i(TAG, "accepted built-in shell daemon (pid=$daemonPid, version=$daemonVersion)")
        Shell.start(ctx)
        Shell.onLocalBinder(binder, daemonVersion)
        markAttached()

        return Bundle().apply {
            putBinder(ShellBridgeContract.EXTRA_APP_TOKEN, appToken)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val TAG = "ShellBridgeProvider"
        private const val TOKEN_FILE_NAME = "adb_shell_bridge_token"

        // Strong singleton token representing this app process lifetime for the daemon's DeathRecipient.
        private val appToken = Binder()
        private val tokenLock = Any()
        private val attachLock = ReentrantLock()
        private val attachChanged = attachLock.newCondition()
        private var attachEpoch = 0L

        internal fun getOrCreateLaunchToken(context: Context): String = synchronized(tokenLock) {
            val file = tokenFile(context)
            val existing = runCatching {
                if (file.isFile) file.readText(StandardCharsets.UTF_8).trim() else null
            }.getOrNull()
            if (existing != null && existing.length == ShellBridgeSecurity.TOKEN_HEX_LENGTH) {
                return existing
            }
            val generated = ShellBridgeSecurity.generateLaunchToken()
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(generated, StandardCharsets.UTF_8)
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            }.onFailure { Log.w(TAG, "couldn't persist bridge launch token", it) }
            generated
        }

        internal fun readLaunchToken(context: Context): String? = synchronized(tokenLock) {
            val file = tokenFile(context)
            runCatching {
                if (file.isFile) file.readText(StandardCharsets.UTF_8).trim() else null
            }.getOrNull()?.takeIf { it.length == ShellBridgeSecurity.TOKEN_HEX_LENGTH }
        }

        internal fun attachmentEpoch(): Long = attachLock.withLock { attachEpoch }

        internal fun awaitAttachment(afterEpoch: Long, timeoutMs: Long): Boolean {
            if (timeoutMs <= 0L) return attachLock.withLock { attachEpoch > afterEpoch }
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            return attachLock.withLock {
                while (attachEpoch <= afterEpoch) {
                    val remainingNs = deadlineNs - System.nanoTime()
                    if (remainingNs <= 0L) return false
                    try {
                        attachChanged.awaitNanos(remainingNs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                true
            }
        }

        private fun markAttached() {
            attachLock.withLock {
                attachEpoch += 1L
                attachChanged.signalAll()
            }
        }

        private fun tokenFile(context: Context): File =
            File(context.applicationContext.noBackupFilesDir, TOKEN_FILE_NAME)
    }
}
