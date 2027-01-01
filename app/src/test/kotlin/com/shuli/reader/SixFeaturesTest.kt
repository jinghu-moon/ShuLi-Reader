package com.shuli.reader

import com.shuli.reader.data.PaperTexture
import com.shuli.reader.data.PrivacyLockStore
import com.shuli.reader.data.ReaderBackground
import com.shuli.reader.data.ReaderPreset
import com.shuli.reader.data.ReaderPresetStore
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.ReadingSessionTracker
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import com.shuli.reader.data.TocRuleStore
import com.shuli.reader.data.WifiTransferEvent
import com.shuli.reader.data.WifiTransferKind
import com.shuli.reader.data.WifiTransferNotification
import com.shuli.reader.data.WifiTransferServer
import com.shuli.reader.data.WifiTransferStatus
import com.shuli.reader.data.WifiTransferWebPage
import com.shuli.reader.data.CustomFontInfo
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.locateGlobalOffset
import com.shuli.reader.data.normalized
import com.shuli.reader.ui.reader.formatChapterChars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.BookSearchEngine
import reader.layout.ChapterFile
import reader.layout.SourceFingerprint
import reader.layout.hitTestGlyphRange
import reader.layout.selectionRects
import java.io.File

class SixFeaturesTest {

    private fun buildTempChapterFile(chapters: List<Pair<String, String>>): ChapterFile {
        val f = File.createTempFile("six_feat_", ".slb")
        f.deleteOnExit()
        val (cf, writer) = ChapterFile.startBuilding(f, SourceFingerprint(100L, 0L), rulesVersion = 1, flushPerChapter = false)
        for ((title, body) in chapters) {
            writer.onChapter(title, hasHeading = true)
            writer.onRawChapter(body.toCharArray())
        }
        writer.complete()
        cf.close()
        return checkNotNull(ChapterFile.openComplete(f, 1))
    }

    @Test
    fun tocBuiltinRulesCompileAndPreviewMatches() {
        for (r in TocRuleStore.BUILTIN_RULES) {
            if (r.rule.isNotEmpty()) {
                assertTrue("rule should compile: ${r.name}", TocRuleStore.isValidRegex(r.rule))
            }
        }
        val cf = buildTempChapterFile(
            listOf(
                "前言" to "第一章 初遇\n雨落长安。\n第二章 别离\n春风不再。\n第三章 重逢\n月满西楼。\n",
            ),
        )
        try {
            val preview = TocRuleStore.previewOnChapterFile(cf, TocRuleStore.BUILTIN_RULES.first().rule)
            assertFalse(preview.invalidRegex)
            assertEquals(3, preview.matchCount)
            assertEquals(listOf("第一章 初遇", "第二章 别离", "第三章 重逢"), preview.sampleTitles)

            val bad = TocRuleStore.previewOnChapterFile(cf, "[unclosed")
            assertTrue(bad.invalidRegex)

            val fallback = TocRuleStore.previewOnChapterFile(cf, "")
            assertEquals(1, fallback.matchCount)
        } finally {
            cf.close()
            cf.file.delete()
        }
    }

    @Test
    fun crossBookSearchRespectsLimitAndCancel() {
        val cf = buildTempChapterFile(
            listOf(
                "第一章" to "杨开走入山谷，杨开回头望去。",
                "第二章" to "山谷中还有杨开的故人。",
            ),
        )
        try {
            val hits = BookSearchEngine.searchBookForLibrary("b1", "武炼", cf, "杨开", maxHitsPerBook = 2)
            assertEquals(2, hits.size)
            assertEquals("b1", hits[0].bookId)
            assertEquals("武炼", hits[0].bookTitle)

            val cancelled = BookSearchEngine.searchBookForLibrary("b1", "武炼", cf, "杨开", isCancelled = { true })
            assertTrue(cancelled.isEmpty())
        } finally {
            cf.close()
            cf.file.delete()
        }
    }

    @Test
    fun sessionTrackerCapsIdleTimeAndHonorsPauseResume() {
        val tracker = ReadingSessionTracker(idleTimeoutMs = 90_000L, startTimeMs = 0L)
        // Active reading: 30s
        tracker.onActivity(30_000L)
        // User leaves phone on table for 30 minutes (1800s) -> only caps 90s after last activity
        tracker.onActivity(1_830_000L)
        assertEquals(120L, tracker.drainActiveSeconds(1_830_000L))

        // Background pause/resume should exclude background duration
        tracker.onPause(1_830_000L)
        tracker.onResume(2_500_000L)
        tracker.onActivity(2_545_500L)
        assertEquals(45L, tracker.drainActiveSeconds(2_545_500L))
        // Sub-second 500ms carries over
        tracker.onActivity(2_546_100L)
        assertEquals(1L, tracker.drainActiveSeconds(2_546_100L))
    }

    @Test
    fun privacyPinFormatAndHashing() {
        assertFalse(PrivacyLockStore.isValidPinFormat("123"))
        assertTrue(PrivacyLockStore.isValidPinFormat("1234567"))
        assertFalse(PrivacyLockStore.isValidPinFormat("12a4"))
        assertTrue(PrivacyLockStore.isValidPinFormat("1234"))
        assertTrue(PrivacyLockStore.isValidPinFormat("009988"))

        val h1 = PrivacyLockStore.hashSecret("2468", "saltA")
        val h2 = PrivacyLockStore.hashSecret("2468", "saltA")
        val h3 = PrivacyLockStore.hashSecret("2468", "saltB")
        val h4 = PrivacyLockStore.hashSecret("1357", "saltA")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
        assertNotEquals(h1, h4)
    }

    @Test
    fun autoDayNightPresetResolutionAndTextureClamp() {
        val dayPreset = ReaderPreset("day", "日间", ReaderSettings(background = ReaderBackground.Parchment, fontSizeSp = 19f))
        val nightPreset = ReaderPreset("night", "夜间", ReaderSettings(background = ReaderBackground.Black, fontSizeSp = 17f))
        val base = ReaderSettings(
            autoSwitchDayNight = true,
            dayPresetId = "day",
            nightPresetId = "night",
            warmthTintAlpha = 0.12f,
            paperTexture = PaperTexture.Xuan,
            shelfViewMode = ShelfViewMode.List,
            shelfSort = ShelfSort.Title,
        )
        val dayResolved = ReaderPresetStore.resolveForSystemDark(base, isSystemDark = false, listOf(dayPreset, nightPreset))
        assertEquals(ReaderBackground.Parchment, dayResolved.background)
        assertEquals(19f, dayResolved.fontSizeSp, 0.001f)
        assertEquals(0.12f, dayResolved.warmthTintAlpha, 0.001f)
        assertEquals(PaperTexture.Xuan, dayResolved.paperTexture)
        assertEquals(ShelfViewMode.List, dayResolved.shelfViewMode)
        assertEquals(ShelfSort.Title, dayResolved.shelfSort)

        val nightResolved = ReaderPresetStore.resolveForSystemDark(base, isSystemDark = true, listOf(dayPreset, nightPreset))
        assertEquals(ReaderBackground.Black, nightResolved.background)
        assertEquals(17f, nightResolved.fontSizeSp, 0.001f)

        val off = base.copy(autoSwitchDayNight = false)
        assertEquals(off, ReaderPresetStore.resolveForSystemDark(off, isSystemDark = true, listOf(dayPreset, nightPreset)))

        val clamped = ReaderSettings(paperImageDimAlpha = 2f, warmthTintAlpha = -1f).normalized()
        assertEquals(0.75f, clamped.paperImageDimAlpha, 0.001f)
        assertEquals(0f, clamped.warmthTintAlpha, 0.001f)
    }

    @Test
    fun readerBackgroundContainsAllTwelveHtmlPalettes() {
        assertEquals(8, ReaderBackground.lightPresets.size)
        assertEquals(4, ReaderBackground.darkPresets.size)
        assertTrue(ReaderBackground.lightPresets.none { it.isDark })
        assertTrue(ReaderBackground.darkPresets.all { it.isDark })
        assertEquals(13, ReaderBackground.entries.size)
        assertEquals(0xFFF6F2EA.toInt(), ReaderBackground.Cream.paperArgb)
        assertEquals(0xFFDDE8D4.toInt(), ReaderBackground.Green.paperArgb)
        assertEquals(0xFFE3ECF4.toInt(), ReaderBackground.MistBlue.paperArgb)
        assertEquals(0xFF0F1722.toInt(), ReaderBackground.DeepBlue.paperArgb)
        assertEquals(0xFF1E1A16.toInt(), ReaderBackground.WarmDark.paperArgb)
    }

    @Test
    fun chapterTitleHelperDetectsBareHeadingsAndExtractsSuggestions() {
        assertTrue(reader.layout.ChapterTitleHelper.isMissingSubtitle("第 2 回"))
        assertTrue(reader.layout.ChapterTitleHelper.isMissingSubtitle("第十二章"))
        assertTrue(reader.layout.ChapterTitleHelper.isMissingSubtitle("Chapter 5"))
        assertFalse(reader.layout.ChapterTitleHelper.isMissingSubtitle("第二回 贾夫人仙逝扬州城"))

        val suggested = reader.layout.ChapterTitleHelper.suggestSubtitleFromBody(
            chapterText = "第 2 回\n\n  “贾夫人仙逝扬州城，冷子兴演说荣国府。”\n下一段",
            hasHeading = true,
        )
        assertEquals("贾夫人仙逝扬州城，冷子兴演说荣国府", suggested)
        assertEquals(
            "第 2 回 贾夫人仙逝扬州城",
            reader.layout.ChapterTitleHelper.buildCompletedTitle("第 2 回", "贾夫人仙逝扬州城"),
        )
    }

    @Test
    fun pageSelectionRectsAndGlyphRangeAreAccurate() {
        val l1 = reader.layout.TextLine(
            offsets = intArrayOf(0, 1, 2),
            codePoints = intArrayOf('天'.code, '地'.code, '玄'.code),
            boxLeft = floatArrayOf(0f, 20f, 40f),
            widths = floatArrayOf(20f, 20f, 20f),
            drawLeft = floatArrayOf(0f, 20f, 40f),
            endOffset = 3,
            isParagraphEnd = false,
            hangIndex = -1,
        )
        val l2 = reader.layout.TextLine(
            offsets = intArrayOf(3, 4, 5),
            codePoints = intArrayOf('黄'.code, '宇'.code, '宙'.code),
            boxLeft = floatArrayOf(0f, 20f, 40f),
            widths = floatArrayOf(20f, 20f, 20f),
            drawLeft = floatArrayOf(0f, 20f, 40f),
            endOffset = 6,
            isParagraphEnd = true,
            hangIndex = -1,
        )
        val page = reader.layout.Page(
            index = 0,
            lines = listOf(
                reader.layout.PageLine(paragraph = 0, line = l1, y = 0f, isTitle = false),
                reader.layout.PageLine(paragraph = 0, line = l2, y = 30f, isTitle = false),
            ),
        )
        val hit = page.hitTestGlyphRange(x = 25f, y = 12f, bodyLineHeightPx = 30f, titleLineHeightPx = 36f)
        assertEquals(1 to 2, hit)

        val rects = page.selectionRects(
            selStart = 1,
            selEnd = 5,
            bodyLineHeightPx = 30f,
            titleLineHeightPx = 36f,
            bodyGlyphHeightPx = 20f,
        )
        assertEquals(2, rects.size)
        assertEquals(20f, rects[0].left, 0.01f)
        assertEquals(60f, rects[0].right, 0.01f)
        assertEquals(0f, rects[1].left, 0.01f)
        assertEquals(40f, rects[1].right, 0.01f)
        assertEquals(5f, rects[0].top, 0.01f)
        assertEquals(25f, rects[0].bottom, 0.01f)
    }

    @Test
    fun locateGlobalOffsetProjectsAcrossChapters() {
        val cf = buildTempChapterFile(
            listOf(
                "第一章" to "0123456789", // [0, 10)
                "第二章" to "abcdefghij", // [10, 20)
                "第三章" to "甲乙丙丁戊",   // [20, 25)
            ),
        )
        try {
            assertEquals(0 to 0, locateGlobalOffset(cf, 0))
            assertEquals(0 to 5, locateGlobalOffset(cf, 5))
            assertEquals(1 to 0, locateGlobalOffset(cf, 10))
            assertEquals(1 to 7, locateGlobalOffset(cf, 17))
            assertEquals(2 to 4, locateGlobalOffset(cf, 999))
        } finally {
            cf.close()
            cf.file.delete()
        }
    }

    @Test
    fun formatChapterCharsCoversRanges() {
        assertEquals("0字", formatChapterChars(-5))
        assertEquals("0字", formatChapterChars(0))
        assertEquals("2345字", formatChapterChars(2345))
        assertEquals("9999字", formatChapterChars(9999))
        assertEquals("1万字", formatChapterChars(10_000))
        assertEquals("1.2万字", formatChapterChars(12_340))
    }

    @Test
    fun wifiTransferStatusJsonAndWebPageSeparateBooksAndFonts() {
        val books = listOf(
            LocalBook(
                id = "b1", title = "武炼巅峰", sourceName = "w.txt", charset = "GB18030",
                byteSize = 39_000_000L, chapterCount = 6019, totalChars = 18_000_000L,
                importedAt = 100L, lastChapter = 0, lastCharOffset = 0, progress = 0f, rulesVersion = 41,
            ),
        )
        val fonts = listOf(CustomFontInfo("f1", "FZYouSJK_508R", "f1.ttf"))
        val events = listOf(
            WifiTransferEvent("e1", WifiTransferKind.Book, "武炼巅峰", "6019 章 · GB18030", WifiTransferStatus.Success, 39_000_000L),
            WifiTransferEvent("e2", WifiTransferKind.Font, "FZYouSJK_508R", "字重 400", WifiTransferStatus.Success, 8_000_000L),
            WifiTransferEvent("e3", WifiTransferKind.Font, "bad.ttf", "文件损坏", WifiTransferStatus.Failed, 100L),
        )
        val json = WifiTransferServer.buildStatusJson(books, fonts, events)
        assertTrue(json.contains("\"booksTotal\":1"))
        assertTrue(json.contains("\"fontsTotal\":1"))
        assertTrue(json.contains("\"sessionBooks\":1"))
        assertTrue(json.contains("\"sessionFonts\":1"))
        assertTrue(json.contains("FZYouSJK_508R"))
        assertTrue(json.contains("\"kind\":\"book\""))
        assertTrue(json.contains("\"kind\":\"font\""))

        val html = WifiTransferWebPage.HTML
        assertTrue(html.contains("id=\"bookZone\""))
        assertTrue(html.contains("id=\"fontZone\""))
        assertTrue(html.contains("/api/status"))
        assertTrue(html.contains("XMLHttpRequest"))
        // Ensure Kotlin didn't accidentally interpolate JS template expressions into literal "null" or errors
        assertTrue(html.contains("`/upload?kind=\${kind}&name=\${encodeURIComponent(file.name)}`"))
        assertTrue(html.contains("src=\"/shuli-logo.svg\""))
        assertTrue(File("src/main/assets/web/shuli-logo.svg").isFile || File("app/src/main/assets/web/shuli-logo.svg").isFile)

        assertEquals(
            "http://192.168.1.5:8899",
            WifiTransferNotification.formatNotificationSummary("http://192.168.1.5:8899", 0, 0),
        )
        assertEquals(
            "http://192.168.1.5:8899 · 本次收到 2 小说 / 1 字体",
            WifiTransferNotification.formatNotificationSummary("http://192.168.1.5:8899", 2, 1),
        )
    }
}
