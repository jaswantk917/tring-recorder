package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupTest {
    private data class FakeRecording(val id: Long, val at: Long, val sizeBytes: Long = 1_000_000L)

    private val now = 1_750_000_000_000L
    private val day = Cleanup.DAY_MS

    private fun rec(id: Long, ageDays: Long, extraMs: Long = 0L, sizeBytes: Long = 1_000_000L) = FakeRecording(
        id = id,
        at = now - ageDays * day - extraMs,
        sizeBytes = sizeBytes,
    )

    private fun expiredIds(items: List<FakeRecording>, retention: Retention) =
        items.filter { Cleanup.isExpired(it.at, retention, now) }.map { it.id }

    @Test
    fun offNeverExpiresAnything() {
        val list = listOf(rec(1, 1), rec(2, 400), rec(3, 1_000))
        assertTrue(expiredIds(list, Retention.Off).isEmpty())
    }

    @Test
    fun expiresOnlyRecordingsStrictlyOlderThanRetention() {
        val exact7d = rec(1, 7, extraMs = 0L)
        val over7d = rec(2, 7, extraMs = 1L)
        val exact30d = rec(3, 30, extraMs = 0L)
        val over30d = rec(4, 31)
        val over90d = rec(5, 91)
        val overYear = rec(6, 366)
        val all = listOf(exact7d, over7d, exact30d, over30d, over90d, overYear)

        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), expiredIds(all, Retention.Week))
        assertEquals(listOf(4L, 5L, 6L), expiredIds(all, Retention.Month))
        assertEquals(listOf(5L, 6L), expiredIds(all, Retention.Quarter))
        assertEquals(listOf(6L), expiredIds(all, Retention.Year))
    }

    @Test
    fun totalBytesSumsSafelyAndCleanupChoicesExcludeOff() {
        val sizes = listOf(500_000L, -100L, 2_500_000L)
        assertEquals(3_000_000L, Cleanup.totalBytes(sizes))
        assertFalse(Retention.Off in Retention.cleanupChoices)
        assertEquals(listOf(Retention.Week, Retention.Month, Retention.Quarter, Retention.Year), Retention.cleanupChoices)
    }
}
