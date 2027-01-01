package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.Charset
import kotlin.random.Random

class TextPreprocessorTest {

    private val gb = Charset.forName("GB18030")
    private val hanPool = "的一是不了人我在有他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工话儿者向情部正名定女问力机给等几很业最间新什少"

    private fun clean(s: String, keepCjkSpaces: Boolean = false): String {
        val src = s.toCharArray()
        val dst = CharArray(src.size)
        var m = TextCleaner.cleanSpaces(src, src.size, dst, keepCjkSpaces)
        m = TextCleaner.normalizePunct(dst, m)
        return String(dst, 0, m)
    }

    private fun sentence(rnd: Random): String {
        val n = 6 + rnd.nextInt(26)
        val sb = StringBuilder()
        var sinceComma = 0
        for (i in 0 until n) {
            sb.append(hanPool[rnd.nextInt(hanPool.length)])
            sinceComma++
            if (sinceComma >= 8 + rnd.nextInt(7) && i < n - 3) {
                sb.append('，')
                sinceComma = 0
            }
        }
        sb.append(when (rnd.nextInt(10)) { 0 -> '！'; 1 -> '？'; else -> '。' })
        return if (rnd.nextInt(10) < 3) "“$sb”" else sb.toString()
    }

    private fun makeParagraphs(seed: Int, count: Int): List<String> {
        val rnd = Random(seed)
        return List(count) { idx ->
            if (idx % 30 == 0) "第${idx / 30 + 1}章 测试标题"
            else (0 until 2 + rnd.nextInt(4)).joinToString("") { sentence(rnd) }
        }
    }

    private fun renderWrapped(paras: List<String>, w: Int, indent: String): String = buildString {
        for (p in paras) {
            if (p.startsWith("第") && p.contains("章")) {
                append(p).append('\n')
                continue
            }
            var i = 0
            var first = true
            while (i < p.length) {
                val cap = if (first) w - indent.length else w
                val end = minOf(p.length, i + cap)
                append(if (first) indent else "").append(p, i, end).append('\n')
                i = end
                first = false
            }
        }
    }

    private class Collect : PreprocessSink {
        val paras = ArrayList<String>()
        val titles = ArrayList<Pair<String, Boolean>>()
        override fun onChapter(title: String, hasHeading: Boolean) {
            titles += title to hasHeading
        }
        override fun onParagraph(buf: CharArray, len: Int) {
            paras += String(buf, 0, len)
        }
    }

    @Test
    fun `cleans spaces control chars fullwidth alnum and preserves emoji context`() {
        assertEquals("中文abc中文", clean("中文 abc 中文"))
        assertEquals("ABC123abc", clean("ＡＢＣ１２３ａｂｃ"))
        assertEquals("你好世界", clean("你\u00A0好\t世\u3000界"))
        assertEquals("中文", clean("\u200B中\uFEFF文"))
        assertEquals("第 3 章", clean("第 3 章", keepCjkSpaces = true))
        // Emoji 代理项不得被误判为汉字（不触发半角标点转全角，Emoji 与英文间保留空格）
        assertEquals("😀 hello!", clean("😀 hello!"))
        // 好 后紧邻的空格按全角规则去除，但 😀 后的 ! 不误转为 ！
        assertEquals("你好😀!", clean("你好 😀!"))
    }

    @Test
    fun `normalizes chinese punctuation idempotently`() {
        assertEquals("你好，世界！", TextNormalizer.fullWidthPunctuation("你好,世界!"))
        assertEquals("太好了，我买了iPhone！", TextNormalizer.fullWidthPunctuation("太好了,我买了iPhone!"))
        assertEquals("等等……", TextNormalizer.fullWidthPunctuation("等等......"))
        assertEquals("好——的", TextNormalizer.fullWidthPunctuation("好--的"))
        assertEquals("中文（注释）abc", TextNormalizer.fullWidthPunctuation("中文(注释)abc"))
        assertEquals("他说“你好”", TextNormalizer.fullWidthPunctuation("他说\"你好\""))
        assertEquals("共3,000人 12:30 example.com", TextNormalizer.fullWidthPunctuation("共3,000人 12:30 example.com"))
        assertEquals("中文(abc)", TextNormalizer.fullWidthPunctuation("中文(abc)"))
        // 中文冒号后紧跟 URL scheme 时不得误转 :// 为 ：//
        assertEquals("更多小说下载：http://www.zxcs.me/", TextNormalizer.fullWidthPunctuation("更多小说下载:http://www.zxcs.me/"))
        assertEquals("地址：https://example.com/a?x=1", TextNormalizer.fullWidthPunctuation("地址：https://example.com/a?x=1"))

        val rnd = Random(42)
        val alphabet = "你好世界中文的一是不了,.;:!?()\"-abc0123 \n"
        repeat(200) {
            val s = String(CharArray(80) { alphabet[rnd.nextInt(alphabet.length)] })
            val once = TextNormalizer.fullWidthPunctuation(s)
            val twice = TextNormalizer.fullWidthPunctuation(once)
            assertEquals(once, twice)
            assertTrue(once.length <= s.length)
        }
    }

    @Test
    fun `sniffs charset with bom utf8 gb18030 and truncated tail`() {
        val zh = "这是一段用来检测编码的中文文本，包含标点：“引号”、省略号……".repeat(20)
        val gbBytes = zh.toByteArray(gb)
        val utf8Bytes = zh.toByteArray(Charsets.UTF_8)
        assertEquals(gb, CharsetSniffer.sniff(gbBytes, gbBytes.size))
        assertEquals(Charsets.UTF_8, CharsetSniffer.sniff(utf8Bytes, utf8Bytes.size))

        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + utf8Bytes
        assertEquals(Charsets.UTF_8, CharsetSniffer.sniff(bom, bom.size))

        val truncated = utf8Bytes.copyOf(500)
        assertEquals(Charsets.UTF_8, CharsetSniffer.sniff(truncated, truncated.size))
    }

    @Test
    fun `recognizes chapter headings without regex`() {
        for (s in listOf(
            "第一章 开始", "第12章", "第１２章 全角数字", "第三百二十一回 风云",
            "第8章前凸后翘腿子长，肤白貌美腰身细？", "第39章战！", "第46章待到无人处……",
            "序章", "楔子", "番外 一", "Chapter 3",
        )) {
            val a = s.toCharArray()
            assertTrue("Expected heading: $s", ChapterTitles.matches(a, 0, a.size))
        }
        for (s in listOf("第一次见面的时候，他很紧张。", "第三章写得很好。", "他说：“第一章已经写完了。”", "第章")) {
            val a = s.toCharArray()
            assertFalse("Expected non-heading: $s", ChapterTitles.matches(a, 0, a.size))
        }
    }

    @Test
    fun `merges hard wrapped paragraphs and handles crlf across tiny chunks`() {
        val paras = makeParagraphs(seed = 1, count = 120)
        val wrapped = renderWrapped(paras, w = 40, indent = "\u3000\u3000").replace("\n", "\r\n")
        val bytes = wrapped.toByteArray(gb)

        val sinkRef = Collect()
        val pre = TextPreprocessor()
        val stats = pre.processBytes(bytes, sinkRef)
        assertTrue(stats.wrapWidth == 40 || stats.wrapWidth in 78..80)
        assertEquals(paras, sinkRef.paras)
        assertTrue(sinkRef.titles.all { it.second })

        // 模拟每次只读取 7 字节的输入流（检验 CRLF 跨缓冲边界）
        val sinkChunked = Collect()
        val profile = pre.analyze(ByteArrayInputStream(bytes))
        pre.process(
            object : InputStream() {
                var p = 0
                override fun read(): Int = if (p < bytes.size) bytes[p++].toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (p >= bytes.size) return -1
                    val n = minOf(7, len, bytes.size - p)
                    System.arraycopy(bytes, p, b, off, n)
                    p += n
                    return n
                }
            },
            profile,
            sinkChunked,
        )
        assertEquals(sinkRef.paras, sinkChunked.paras)
    }

    @Test
    fun `keeps preface and fallback split flagged as non-heading`() {
        val source = "书名：测试\n作者：某人\n第一章 起\n正文开始。".toByteArray(Charsets.UTF_8)
        val sink = Collect()
        TextPreprocessor().processBytes(source, sink)
        assertEquals(listOf("前言" to false, "第一章 起" to true), sink.titles)

        val fallbackSink = Collect()
        val pre = TextPreprocessor(
            TextPreprocessor.Options(
                tocRules = listOf(TocRule(id = -100, enable = true, name = "兜底", rule = "")),
                tocRuleId = -100,
                fallbackChapterChars = 100,
            ),
        )
        val body = ("这是一段没有任何章节标题的正文内容。".repeat(20)).toByteArray(Charsets.UTF_8)
        pre.processBytes(body, fallbackSink)
        assertTrue(fallbackSink.titles.isNotEmpty())
        assertTrue(fallbackSink.titles.all { !it.second })
    }

    @Test
    fun `parses legado toc rules with built-in json parser`() {
        val json = """
            [
              {"id": -1, "enable": true, "name": "默认", "rule": "^\\s*第[0-9一二三]+章.*$", "serialNumber": 1},
              {"id": -100, "enable": true, "name": "兜底分章", "rule": "", "serialNumber": 99}
            ]
        """.trimIndent()
        val rules = TocRules.parse(json)
        assertEquals(2, rules.size)
        assertEquals(-1, rules[0].id)
        assertEquals(-100, rules[1].id)
    }
}
