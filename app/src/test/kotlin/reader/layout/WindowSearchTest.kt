package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Q01 JVM/P contract (`matchesAcrossWindowsExactlyOnce`): targets at the last char of a window,
 * title/chapter boundaries and adjacent repeated strings are returned exactly once with absolute
 * UTF-16 offsets; patterns longer than the window use streaming state; chapter ranges never
 * cross-match; an independent naive oracle checks case sensitivity, last word, no match and
 * result limits; read counters prove bounded windows.
 */
class WindowSearchTest {
    private fun naive(text: CharSequence, query: CharSequence, start: Int, end: Int, ignoreCase: Boolean): List<SearchMatch> {
        val out = ArrayList<SearchMatch>()
        if (query.isEmpty()) return out
        fun eq(a: Char, b: Char): Boolean {
            val x = if (ignoreCase) Character.toLowerCase(a) else a
            val y = if (ignoreCase) Character.toLowerCase(b) else b
            return x == y
        }
        var i = start
        var nextAllowed = start
        while (i + query.length <= end) {
            var j = 0
            while (j < query.length && eq(text[i + j], query[j])) j++
            if (j == query.length) {
                if (i >= nextAllowed) {
                    out += SearchMatch(i, i + query.length)
                    nextAllowed = i + query.length
                }
                i += 1
            } else {
                i += 1
            }
        }
        return out
    }

    private fun run(text: String, query: String, window: Int, ignoreCase: Boolean = true, shortRead: Int? = null): WindowSearchResult =
        WindowSearch.search(StringWindowSearchSource(text, shortRead), query, windowChars = window, ignoreCase = ignoreCase)

    @Test
    fun matchesAcrossWindowsExactlyOnce() {
        // Target starts at the exact last char of window 1 (window=16) and continues in the next.
        val boundaryText = "0123456789abcdeXYZ" + "tail"
        val b = run(boundaryText, "XYZ", window = 16)
        assertEquals(listOf(SearchMatch(15, 18)), b.matches)
        assertEquals(listOf(SearchMatch(15, 18)), naive(boundaryText, "XYZ", 0, boundaryText.length, true))
        assertTrue("normal pattern must use bounded windows", b.stats.readCalls >= 2 && b.stats.maxRequest <= 16)
        assertFalse(b.stats.longPattern)
        assertTrue("cross-boundary search must read only windows", b.stats.charsRead <= boundaryText.length)

        // Target starts at window boundary and is repeated adjacently / in overlap: dedupe.
        val repeatText = "ab".repeat(1000) // no separators
        for (window in listOf(8, 17, 64, 257)) {
            val r = run(repeatText, "ab", window)
            assertEquals("window=$window non-overlap", (0 until 2000 step 2).map { SearchMatch(it, it + 2) }, r.matches)
            assertEquals("window=$window oracle", naive(repeatText, "ab", 0, repeatText.length, true), r.matches)
            assertTrue("window=$window bounded request ${r.stats.maxRequest}", r.stats.maxRequest <= window)
        }
        // Overlapping search pattern ("aaa" in "aaaaa") must continue only at non-overlapping ends.
        val a = run("aaaaa", "aaa", window = 8)
        assertEquals(listOf(SearchMatch(0, 3)), a.matches)
        assertEquals(naive("aaaaa", "aaa", 0, 5, true), a.matches)
        val aa = run("aaaaaa", "aa", window = 4)
        assertEquals(listOf(SearchMatch(0, 2), SearchMatch(2, 4), SearchMatch(4, 6)), aa.matches)

        // Case sensitivity and last word / no match.
        val caseText = "Hello WORLD hello world"
        val insensitive = run(caseText, "hello", 19)
        assertEquals(listOf(SearchMatch(0, 5), SearchMatch(12, 17)), insensitive.matches)
        assertEquals(naive(caseText, "hello", 0, caseText.length, true), insensitive.matches)
        val sensitive = run(caseText, "hello", 19, ignoreCase = false)
        assertEquals(listOf(SearchMatch(12, 17)), sensitive.matches)
        assertEquals(naive(caseText, "hello", 0, caseText.length, false), sensitive.matches)
        val lastWord = run("first sentence\nlastword", "lastword", window = 7)
        assertEquals(listOf(SearchMatch(15, 23)), lastWord.matches)
        assertEquals(SearchMatch(15, 23), naive("first sentence\nlastword", "lastword", 0, 23, true).single())
        assertTrue(run(caseText, "absent", window = 8).matches.isEmpty())
        assertTrue(run("abc", "abcd", window = 8).matches.isEmpty())

        // Result limit: stop at maxResults and report truncation; no duplicate after restart.
        val many = "ab".repeat(20)
        val limited = WindowSearch.search(StringWindowSearchSource(many), "ab", windowChars = 8, maxResults = 3)
        assertEquals(listOf(SearchMatch(0, 2), SearchMatch(2, 4), SearchMatch(4, 6)), limited.matches)
        assertTrue(limited.stats.truncatedByLimit)
        assertEquals(3, limited.stats.matchCount)

        // Short-read source (returns 17 chars per read even when 256 requested): still exact.
        val shortText = "x".repeat(100) + "目标" + "y".repeat(300) + "目标"
        val shortR = run(shortText, "目标", window = 256, shortRead = 17)
        val expectedShort = naive(shortText, "目标", 0, shortText.length, true)
        assertEquals(expectedShort, shortR.matches)
        assertTrue(shortR.stats.readCalls > 2 && shortR.stats.maxRequest <= 256)

        // Long pattern (>half window) uses streaming KMP state across multiple windows.
        val longPattern = "长" + "abcdefghij".repeat(20)
        assertTrue(longPattern.length > 64)
        val longText = "前缀".repeat(20) + longPattern + "中间".repeat(20) + longPattern + "尾巴"
        val longResult = run(longText, longPattern, window = 64)
        assertTrue("long pattern must use KMP stream", longResult.stats.longPattern)
        val expectedLong = naive(longText, longPattern, 0, longText.length, true)
        assertEquals(expectedLong, longResult.matches)
        assertEquals(2, expectedLong.size)
        assertTrue(longResult.stats.maxRequest <= 64)
        assertTrue(longResult.stats.readCalls > 2)
        // Case-insensitive long path too.
        val upperLong = longPattern.uppercase()
        assertEquals(expectedLong, run(longText, upperLong, window = 64, ignoreCase = true).matches)

        // Chapter range isolation: a match spanning chapter A end + chapter B start is only found
        // when searching the whole book, never in either per-chapter range.
        val chapterAText = "chapterA-content-目"
        val chapterBText = "标-chapterB-content"
        val whole = chapterAText + chapterBText
        val wholeMatch = naive(whole, "目标", 0, whole.length, true)
        assertEquals(1, wholeMatch.size)
        assertEquals("match starts on chapter A's final char", chapterAText.length - 1, wholeMatch.single().start)
        assertEquals(wholeMatch, run(whole, "目标", window = 8).matches)
        val aRange = WindowSearch.search(StringWindowSearchSource(whole), "目标", 0, chapterAText.length, windowChars = 8)
        val bRange = WindowSearch.search(StringWindowSearchSource(whole), "目标", chapterAText.length, whole.length, windowChars = 8)
        assertTrue("chapter A must not read B or match across chapter boundary", aRange.matches.isEmpty())
        assertTrue("chapter B must not match prefix in A", bRange.matches.isEmpty())
        assertTrue(aRange.stats.charsRead <= chapterAText.length)
        // Title/paragraph boundary within a chapter is still searchable.
        val titleText = "第一章 序章\n正文继续"
        assertEquals(listOf(SearchMatch(4, 6)), run(titleText, "序章", window = 5).matches)

        // Eight original synthetic chapters each with markers at different offsets: every marker
        // is found exactly once in its own chapter range and never duplicated across windows.
        val chapters = (0 until 8).map { c ->
            val pad = "原创章节${c}正文。".repeat(80 + c * 7)
            val marker = "【合成定位标记${c * 25}】"
            pad.substring(0, pad.length / 2) + marker + pad.substring(pad.length / 2)
        }
        val full = chapters.joinToString("")
        val starts = IntArray(chapters.size)
        var cur = 0
        chapters.forEachIndexed { i, s -> starts[i] = cur; cur += s.length }
        for ((ci, expectMarker) in chapters.withIndex()) {
            val marker = "【合成定位标记${ci * 25}】"
            val local = expectMarker.indexOf(marker)
            val global = starts[ci] + local
            val r = WindowSearch.search(StringWindowSearchSource(full), marker, starts[ci], starts[ci] + expectMarker.length, windowChars = 64)
            assertEquals("chapter $ci marker exactly once", listOf(SearchMatch(global, global + marker.length)), r.matches)
            assertEquals("chapter $ci oracle", naive(full, marker, starts[ci], starts[ci] + expectMarker.length, true), r.matches)
        }

        // Empty/zero ranges need no reads.
        assertEquals(WindowSearchResult(emptyList(), WindowSearchStats(0, 0, 0, 0L, 0, false, false, false)),
            WindowSearch.search(StringWindowSearchSource("abcdef"), "", windowChars = 8))
        val emptyRange = WindowSearch.search(StringWindowSearchSource("abcdef"), "x", 3, 3)
        assertEquals(0, emptyRange.matches.size)
        assertEquals(0, emptyRange.stats.readCalls)

        println(
            "[Q01] boundary=${b.matches} repeatMatches=${run(repeatText, "ab", 64).matches.size} " +
                "longMatches=${longResult.matches.size} longReads=${longResult.stats.readCalls} " +
                "longWindow=${longResult.stats.maxRequest} syntheticChapterMarkers=8",
        )
    }
}
