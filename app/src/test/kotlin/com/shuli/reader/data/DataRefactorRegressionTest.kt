package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.ChapterFile
import reader.layout.SourceFingerprint
import java.io.File
import java.nio.file.Files
import java.util.regex.Pattern

class DataRefactorRegressionTest {

    @Test
    fun cleanupRule_stringBuilderRegexMatchesJavaReplaceAllSemantics() {
        // 1. 零命中返回原对象引用（零分配）
        val noHit = CleanupRule("r1", "no-hit", "XYZ", "ABC", isRegex = true, enabled = true)
        val src = "Hello world 123"
        val (outNoHit, hits0) = CleanupRuleStore.compileRule(noHit)!!.apply(src)
        assertEquals(0, hits0)
        assertSame(src, outNoHit)

        // 2. 带特殊字符 $ / \ 的字面量替换（quoteReplacement 语义一致）
        val literalSym = CleanupRule("r2", "sym", """\d+""", """$1\ok""", isRegex = true, enabled = true)
        val (outSym, hitsSym) = CleanupRuleStore.compileRule(literalSym)!!.apply("price=42, qty=7")
        assertEquals(2, hitsSym)
        assertEquals("""price=$1\ok, qty=$1\ok""", outSym.toString())

        // 3. 捕获组 $1 / $2 直接通过 CompiledCleanupRule（未 quote）校验
        val capRule = CleanupRule("r3", "cap", """(\w+)=(\d+)""", """[$1:$2]""", isRegex = true, enabled = true)
        val compiledCap = CompiledCleanupRule(capRule, Pattern.compile(capRule.pattern), capRule.replacement)
        val (outCap, hitsCap) = compiledCap.apply("a=1 b=22")
        assertEquals(2, hitsCap)
        assertEquals("[a:1] [b:22]", outCap.toString())

        // 4. 空替换删除
        val delRule = CleanupRule("r4", "del", """（求月票）""", "", isRegex = true, enabled = true)
        val (outDel, hitsDel) = CleanupRuleStore.applyRule("正文（求月票）结尾（求月票）", delRule)
        assertEquals(2, hitsDel)
        assertEquals("正文结尾", outDel)
    }

    @Test
    fun tocRulePreview_sentinelSupportsLeadingNewlineLookbehind() {
        val dir = Files.createTempDirectory("shuli-toc-preview").toFile()
        try {
            val slb = File(dir, "book.slb")
            val (cf, writer) = ChapterFile.startBuilding(slb, SourceFingerprint(100L, 1L), rulesVersion = 1)
            writer.onChapter("第1章 开始", hasHeading = true)
            writer.onParagraph("第1章 开始".toCharArray(), 6)
            writer.onParagraph("正文第一行".toCharArray(), 5)
            writer.onParagraph("第2章 继续".toCharArray(), 6)
            writer.onParagraph("正文第二行".toCharArray(), 5)
            writer.complete()
            cf.close()

            val reopened = ChapterFile.openComplete(slb, rulesVersion = 1)!!
            try {
                // 使用依赖前导 '\n' 哨兵的后行断言规则（Legado 常见写法）
                val result = TocRuleStore.previewOnChapterFile(
                    chapterFile = reopened,
                    regex = """(?<=\n)第[0-9]+章.*$""",
                )
                assertFalse(result.invalidRegex)
                assertEquals(2, result.matchCount)
                assertEquals(listOf("第1章 开始", "第2章 继续"), result.sampleTitles)
            } finally {
                reopened.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shelfCategoryMatcher_manualSetAndZeroAllocRulesWorkCorrectly() {
        val book = LocalBook(
            id = "b5",
            title = "测试书",
            sourceName = "test.txt",
            charset = "UTF-8",
            byteSize = 12L * 1024 * 1024,
            chapterCount = 100,
            totalChars = 500_000L,
            importedAt = 1L,
            lastChapter = 30,
            lastCharOffset = 0,
            progress = 0.3f,
            rulesVersion = 1,
            editCount = 2,
            tags = listOf("玄幻", "长篇"),
        )
        // > 4 本以触发 HashSet bookIdSet 快路径
        val manualCat = ShelfCustomCategory(
            id = "c1",
            name = "手动",
            useRule = false,
            bookIds = listOf("b1", "b2", "b3", "b4", "b5", "b6"),
        )
        assertTrue(ShelfCategoryMatcher.matches(manualCat, book))
        assertFalse(ShelfCategoryMatcher.matches(manualCat, book.copy(id = "b9")))

        val allRule = ShelfCategoryRule(
            matchMode = "all",
            status = "reading",
            tags = listOf("玄幻"),
            size = "large",
            revised = true,
            notes = true,
        )
        assertFalse(ShelfCategoryMatcher.matchesRule(allRule, book, noteCount = 0))
        assertTrue(ShelfCategoryMatcher.matchesRule(allRule, book, noteCount = 3))

        val anyRule = allRule.copy(matchMode = "any", status = "finished", notes = false)
        assertTrue(ShelfCategoryMatcher.matchesRule(anyRule, book, noteCount = 0))
        assertFalse(ShelfCategoryMatcher.matchesRule(ShelfCategoryRule(), book))
    }
}
