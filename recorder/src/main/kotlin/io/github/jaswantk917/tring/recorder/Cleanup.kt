package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How long Tring++ keeps recordings before auto-deleting them (or the age picked for a one-time sweep). */
enum class Retention(val days: Int, val label: String, val shortLabel: String) {
    Off(0, "Off", "Off"),
    Week(7, "7 days", "7d"),
    Month(30, "30 days", "30d"),
    Quarter(90, "90 days", "90d"),
    Year(365, "1 year", "1y"),
    ;

    companion object {
        val cleanupChoices: List<Retention> = listOf(Week, Month, Quarter, Year)
    }
}

/**
 * Automatic and on-demand cleanup of recordings older than a chosen retention window.
 *
 * Recordings owned by this install delete silently; ones created before a reinstall trigger
 * Android's MediaStore confirmation sheet when run interactively, and are skipped safely in the
 * background without losing their notes.
 */
object Cleanup {
    const val DAY_MS = 24 * 60 * 60_000L
    private const val PREFS = "cleanup"
    private const val KEY_RETENTION = "retention"
    private const val WORK_NAME = "recording-cleanup"
    private const val TAG = "Cleanup"

    data class SweepResult(
        val deletedIds: List<Long>,
        val needsConfirmation: List<Recording>,
    ) {
        val deletedCount get() = deletedIds.size
    }

    fun retention(context: Context): Retention {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RETENTION, null)
        return Retention.entries.firstOrNull { it.name == saved } ?: Retention.Off
    }

    fun setRetention(context: Context, next: Retention) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RETENTION, next.name)
            .apply()
        schedule(context)
    }

    /** Whether a recording timestamped at [recordedAt] is strictly older than [retention] at [now]. */
    fun isExpired(recordedAt: Long, retention: Retention, now: Long): Boolean {
        if (retention == Retention.Off) return false
        return recordedAt < now - retention.days * DAY_MS
    }

    /** Recordings strictly older than [retention] at [now]. */
    fun expired(recordings: List<Recording>, retention: Retention, now: Long): List<Recording> =
        if (retention == Retention.Off) emptyList() else recordings.filter { isExpired(it.at, retention, now) }

    fun totalBytes(sizes: Iterable<Long>): Long = sizes.sumOf { it.coerceAtLeast(0L) }

    fun totalBytes(recordings: List<Recording>): Long = totalBytes(recordings.map { it.sizeBytes })

    fun deleteRecordings(context: Context, targets: List<Recording>): SweepResult {
        if (targets.isEmpty()) return SweepResult(emptyList(), emptyList())
        val app = context.applicationContext
        val notes = Notes(app)
        val deleted = ArrayList<Long>(targets.size)
        val pending = ArrayList<Recording>()
        for (rec in targets) {
            try {
                app.contentResolver.delete(rec.uri, null, null)
                notes.forget(rec.id)
                Callers.forget(app, rec.id)
                UiPrefs.markPlayed(app, rec.id)
                deleted += rec.id
            } catch (_: SecurityException) {
                // Created by an earlier install: needs OS confirmation on Android 11+.
                pending += rec
            } catch (e: Exception) {
                Log.w(TAG, "couldn't delete recording ${rec.id}", e)
            }
        }
        if (deleted.isNotEmpty()) RecordingsProvider.changed(app)
        return SweepResult(deleted, pending)
    }

    /** Called after the user confirms Android's MediaStore delete dialog for pre-reinstall files. */
    fun finishConfirmedDelete(context: Context, confirmed: List<Recording>) {
        if (confirmed.isEmpty()) return
        val app = context.applicationContext
        val notes = Notes(app)
        confirmed.forEach { rec ->
            notes.forget(rec.id)
            Callers.forget(app, rec.id)
            UiPrefs.markPlayed(app, rec.id)
        }
        RecordingsProvider.changed(app)
    }

    fun runAuto(context: Context, now: Long = System.currentTimeMillis()): SweepResult {
        val keep = retention(context)
        if (keep == Retention.Off) return SweepResult(emptyList(), emptyList())
        val old = expired(Recordings.list(context), keep, now)
        return deleteRecordings(context, old)
    }

    fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context.applicationContext)
        if (retention(context) == Retention.Off) {
            manager.cancelUniqueWork(WORK_NAME)
        } else {
            val request = PeriodicWorkRequestBuilder<CleanupWorker>(1, TimeUnit.DAYS).build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

class CleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            withContext(Dispatchers.IO) { Cleanup.runAuto(applicationContext) }
        } catch (e: Exception) {
            Log.w("Cleanup", "scheduled recording cleanup failed", e)
        }
        return Result.success()
    }
}
