package seeyuer.miuix.component

import org.junit.Assert.assertEquals
import org.junit.Test

class BookCoverLinesTest {

    @Test
    fun `short titles stay on one line`() {
        assertEquals(listOf("活着"), formatBookCoverLines("活着"))
        assertEquals(listOf("夜航手记"), formatBookCoverLines("夜航手记"))
        assertEquals(listOf("三体"), formatBookCoverLines("  三体  "))
    }

    @Test
    fun `five to twelve characters split into two balanced lines`() {
        // 5 字：3 + 2
        assertEquals(listOf("长章节", "测试"), formatBookCoverLines("长章节测试"))
        // 8 字：4 + 4
        assertEquals(listOf("开局签到", "荒古圣体"), formatBookCoverLines("开局签到荒古圣体"))
        // 12 字：6 + 6
        assertEquals(listOf("《带着美艳医", "母闯末世》"), formatBookCoverLines("《带着美艳医母闯末世》"))
    }

    @Test
    fun `long titles are clipped to three lines`() {
        val lines = formatBookCoverLines("一二三四五六七八九十一二三四五六")
        assertEquals(3, lines.size)
        assertEquals("一二三四五", lines[0])
        assertEquals("六七八九十", lines[1])
        // 超出 14 字的部分被截断并以省略号结尾
        assertEquals("一二三四…", lines[2])
    }

    @Test
    fun `manual newlines are respected and capped at three lines`() {
        val lines = formatBookCoverLines("第一行\n第二行\n第三行\n第四行")
        assertEquals(listOf("第一行", "第二行", "第三行"), lines)
    }

    @Test
    fun `blank title yields no lines`() {
        assertEquals(emptyList<String>(), formatBookCoverLines("   "))
    }
}
