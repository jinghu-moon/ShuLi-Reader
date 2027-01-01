package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReadingStatsTest {

    private fun fixedNowMillis(): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 30, 12, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun dayKeyOffset(nowMillis: Long, offsetDays: Int): String =
        Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, offsetDays)
        }.let { ReadingStatsStore.formatDayKey(it.timeInMillis) }

    @Test
    fun intensityLevel_matchesAbsoluteThresholds() {
        assertEquals(0, ReadingStatsStore.intensityLevel(0L))
        assertEquals(1, ReadingStatsStore.intensityLevel(60L))
        assertEquals(1, ReadingStatsStore.intensityLevel(15L * 60L))
        assertEquals(2, ReadingStatsStore.intensityLevel(15L * 60L + 1L))
        assertEquals(2, ReadingStatsStore.intensityLevel(45L * 60L))
        assertEquals(3, ReadingStatsStore.intensityLevel(45L * 60L + 1L))
        assertEquals(3, ReadingStatsStore.intensityLevel(90L * 60L))
        assertEquals(4, ReadingStatsStore.intensityLevel(90L * 60L + 1L))
    }

    @Test
    fun buildSnapshot_computesStreaksAndAggregatesCorrectly() {
        val now = fixedNowMillis()
        val days = mapOf(
            dayKeyOffset(now, -20) to (1800L to 6000L),
            dayKeyOffset(now, -19) to (2400L to 8000L),
            dayKeyOffset(now, -18) to (3600L to 12000L),
            dayKeyOffset(now, -17) to (6000L to 20000L),
            // 最近连续 2 天（含今天）
            dayKeyOffset(now, -1) to (1200L to 4000L),
            dayKeyOffset(now, 0) to (1800L to 6000L),
        )
        val snap = ReadingStatsStore.buildReadingStatsSnapshot(
            days = days,
            totalSec = 16800L,
            totalCh = 56000L,
            nowMillis = now,
        )
        assertEquals(90, snap.days90.size)
        assertEquals(7, snap.last7Days.size)
        assertEquals(2, snap.currentStreakDays)
        assertEquals(4, snap.longestStreakDays)
        assertEquals(6, snap.activeDays90)
        assertEquals(3000L, snap.last7DaysSeconds)
        assertEquals(10000L, snap.last7DaysChars)
        assertEquals(1800L, snap.todaySeconds)
        assertEquals(6000L, snap.todayChars)
        assertNotNull(snap.bestDay)
        assertEquals(6000L, snap.bestDay!!.seconds)
        assertEquals(200, snap.avgCharsPerMinute)
        assertEquals(dayKeyOffset(now, 0), snap.days90.last().dateKey)
    }

    @Test
    fun buildSnapshot_keepsYesterdayStreakWhenTodayNotReadYet() {
        val now = fixedNowMillis()
        val days = mapOf(
            dayKeyOffset(now, -3) to (900L to 3000L),
            dayKeyOffset(now, -2) to (900L to 3000L),
            dayKeyOffset(now, -1) to (900L to 3000L),
        )
        val snap = ReadingStatsStore.buildReadingStatsSnapshot(
            days = days,
            totalSec = 2700L,
            totalCh = 9000L,
            nowMillis = now,
        )
        assertEquals(0L, snap.todaySeconds)
        assertEquals(3, snap.currentStreakDays)
        assertEquals(3, snap.longestStreakDays)
    }

    @Test
    fun demoSnapshot_isDeterministicAndCoversAllIntensityLevels() {
        val now = fixedNowMillis()
        val a = ReadingStatsDemo.buildSnapshot(now)
        val b = ReadingStatsDemo.buildSnapshot(now)
        assertEquals(a, b)
        assertTrue(a.isDemo)
        assertEquals(90, a.days90.size)
        assertEquals(setOf(0, 1, 2, 3, 4), a.days90.map { it.level }.toSet())
        assertTrue(a.currentStreakDays >= 10)
        assertTrue(a.longestStreakDays >= a.currentStreakDays)
        assertTrue(a.totalSeconds > 0L)
        assertTrue(a.totalChars > 0L)
    }

    @Test
    fun buildLibraryOverview_countsStatusesAndSortsTopBooks() {
        fun sampleBook(
            id: String,
            title: String,
            progress: Float,
            lastReadAt: Long?,
            edits: Int,
            chars: Long,
            finished: Boolean = false,
        ) = LocalBook(
            id = id,
            title = title,
            sourceName = "$title.txt",
            charset = "UTF-8",
            byteSize = 1024L,
            chapterCount = 100,
            totalChars = chars,
            importedAt = 1L,
            lastChapter = (progress * 100).toInt().coerceIn(0, 99),
            lastCharOffset = 0,
            progress = progress,
            isFinished = finished,
            rulesVersion = 1,
            lastReadAt = lastReadAt,
            editCount = edits,
        )
        val overview = ReadingStatsStore.buildLibraryOverview(
            listOf(
                sampleBook("1", "未开始", 0f, null, 0, 100_000L),
                sampleBook("2", "在读A", 0.35f, 2000L, 3, 200_000L),
                sampleBook("3", "在读B", 0.60f, 5000L, 0, 300_000L),
                sampleBook("4", "已读完", 1.0f, 1000L, 1, 400_000L, finished = true),
            ),
        )
        assertEquals(4, overview.totalBooks)
        assertEquals(2, overview.readingCount)
        assertEquals(1, overview.finishedCount)
        assertEquals(1, overview.unreadCount)
        assertEquals(2, overview.revisedBooksCount)
        assertEquals(4, overview.totalEdits)
        assertEquals(1_000_000L, overview.totalLibraryChars)
        assertEquals(listOf("在读B", "在读A", "已读完"), overview.topBooks.map { it.title })
    }
}
