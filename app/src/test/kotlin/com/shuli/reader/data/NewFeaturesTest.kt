package com.shuli.reader.data

import com.shuli.reader.ui.reader.ReaderTtsController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.BookSearchEngine
import reader.layout.ChineseConverter
import java.nio.CharBuffer

class NewFeaturesTest {

    @Test
    fun `cleanup rules support plain text and regex replacement`() {
        val plain = CleanupRule("r1", "去广告", "扫码加群", "", isRegex = false, enabled = true)
        assertEquals(2, CleanupRuleStore.countMatches("正文扫码加群，尾巴扫码加群。", plain))
        val (outPlain, plainHits) = CleanupRuleStore.applyRule("正文扫码加群，尾巴扫码加群。", plain)
        assertEquals("正文，尾巴。", outPlain)
        assertEquals(2, plainHits)

        val regex = CleanupRuleStore.defaultRules().first()
        val sample = "这一章精彩（求月票！）谢谢大家。"
        assertEquals(1, CleanupRuleStore.countMatches(sample, regex))
        val (outRegex, regexHits) = CleanupRuleStore.applyRule(sample, regex)
        assertEquals("这一章精彩谢谢大家。", outRegex)
        assertEquals(1, regexHits)
    }

    @Test
    fun `chinese converter preserves exact utf16 length`() {
        val simp = "这本书的排版算法和阅读体验非常优雅，欢迎使用。"
        val trad = ChineseConverter.convert(simp, toSimplified = false)
        assertEquals(simp.length, trad.length)
        assertTrue(trad.contains("這本書"))
        assertTrue(trad.contains("閱讀"))

        val back = ChineseConverter.convert(trad, toSimplified = true)
        assertEquals(simp.length, back.length)
        assertTrue(back.contains("这本书"))
        assertTrue(back.contains("阅读"))

        val chars = simp.toCharArray()
        assertEquals(chars.size, ChineseConverter.convertChars(chars, toSimplified = false).size)
    }

    @Test
    fun `book search indexOf matches case insensitively`() {
        val chars = "Hello Kotlin 排版引擎 kotlin!".toCharArray()
        assertEquals(6, BookSearchEngine.indexOf(chars, chars.size, "kotlin", 0, ignoreCase = true))
        assertEquals(18, BookSearchEngine.indexOf(chars, chars.size, "Kotlin", 10, ignoreCase = true))
        assertEquals(18, BookSearchEngine.indexOf(chars, chars.size, "kotlin", 0, ignoreCase = false))
    }

    @Test
    fun `tts sentence splitter preserves exact offsets`() {
        val sample = "第一句。第二句！\n第三句？".toCharArray()
        val sentences = ReaderTtsController.splitSentences(sample)
        assertEquals(3, sentences.size)
        assertEquals("第一句。", sentences[0].text)
        assertEquals(0, sentences[0].startOffset)
        assertEquals("第二句！", sentences[1].text)
        assertEquals("第三句？", sentences[2].text)
    }

    @Test
    fun `reading stats formats durations cleanly`() {
        assertEquals("45秒", ReadingStatsStore.formatDuration(45))
        assertEquals("12分钟", ReadingStatsStore.formatDuration(720))
        assertEquals("1小时25分", ReadingStatsStore.formatDuration(5100))
    }

    @Test
    fun `copyCharSequenceToArray matches boundaries for all CharSequence types`() {
        assertEquals(0, copyCharSequenceToArray("").size)
        assertEquals(0, copyCharSequenceToArray(StringBuilder()).size)
        assertEquals(0, copyCharSequenceToArray(StringBuffer()).size)

        val single = "A"
        assertEquals(single, String(copyCharSequenceToArray(StringBuilder(single))))
        assertEquals(single, String(copyCharSequenceToArray(StringBuffer(single))))

        val mixed = "排版测试😀ABC\n第二行《书里》"
        assertEquals(mixed, String(copyCharSequenceToArray(StringBuilder(mixed))))
        assertEquals(mixed, String(copyCharSequenceToArray(StringBuffer(mixed))))
        assertEquals(mixed, String(copyCharSequenceToArray(mixed)))
        assertEquals(mixed, String(copyCharSequenceToArray(CharBuffer.wrap(mixed))))
    }
}
