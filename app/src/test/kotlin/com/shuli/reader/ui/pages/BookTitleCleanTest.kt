package com.shuli.reader.ui.pages

import org.junit.Assert.assertEquals
import org.junit.Test

class BookTitleCleanTest {

    @Test
    fun smartClean_removesBracketAndSuffixFromRealTitle() {
        val raw = "《我家娘子不是妖》【究极完美版】作者：极品豆芽全番外插入+精校排版+无缺章"
        assertEquals(
            "我家娘子不是妖作者：极品豆芽全番外插入+精校排版+无缺章",
            smartCleanTitle(raw),
        )
        assertEquals("带着美艳医母闯末世", smartCleanTitle("《带着美艳医母闯末世》"))
    }

    @Test
    fun smartClean_removesNumericUnderscorePrefix() {
        assertEquals("测试 书名", smartCleanTitle("123_测试 书名"))
        assertEquals("测试书名", smartCleanTitle("001-测试书名"))
    }

    @Test
    fun smartClean_keepsLegacySpecialCase() {
        assertEquals("武炼巅峰（精校版）", smartCleanTitle("000_wulian_test"))
    }

    @Test
    fun smartClean_keepsOriginalWhenAllCharactersAreNoise() {
        assertEquals("___", smartCleanTitle("___"))
    }
}
