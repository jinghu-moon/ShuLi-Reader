package com.shuli.reader.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPrefetchTest {

    @Test
    fun `prefetch starts at second-last page not earlier`() {
        // 中间页：后面至少还有 2 页，不预读
        assertFalse(shouldPrefetchNextChapter(hasNextPageInChapter = true, hasPageAfterNext = true))
        // 倒数第 2 页：还有本章最后一页，但再无下一页 → 预读下一章
        assertTrue(shouldPrefetchNextChapter(hasNextPageInChapter = true, hasPageAfterNext = false))
        // 本章最后一页 → 也要准备下一章
        assertTrue(shouldPrefetchNextChapter(hasNextPageInChapter = false, hasPageAfterNext = false))
    }
}
