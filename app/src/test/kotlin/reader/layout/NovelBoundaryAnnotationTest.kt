package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A02: independently hand-labelled short novel and local line-number list for the
 * real book. The sample is deliberately small enough to audit by hand.
 */
class NovelBoundaryAnnotationTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream("annotated/$name")) {
            "Missing test resource annotated/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun labels(): List<SourceLineLabel> = parseShortNovelLabels(resource("short_novel.tsv"))

    private fun expectedBlocks(): List<DraftBlock> = listOf(
        DraftBlock(1, 8, "前言", "preface", emptyList()),
        DraftBlock(8, 12, "第一章 潮声", "heading", listOf(8)),
        DraftBlock(12, 15, "第二章 归途", "heading", listOf(12, 13)),
        DraftBlock(15, 17, "第三章 旧城", "heading", listOf(15)),
        DraftBlock(17, 19, "第3章 新雨", "heading", listOf(17), review = true),
        DraftBlock(19, 20, "第一卷 南下", "volume", listOf(19)),
        DraftBlock(20, 22, "第一章 重逢", "heading", listOf(20)),
        DraftBlock(22, 24, "第一章 重逢", "heading", listOf(22), review = true),
        DraftBlock(24, 26, "第6950 章 归途", "heading", listOf(24)),
        DraftBlock(26, 28, "第6951　章 暮色", "heading", listOf(26)),
        DraftBlock(28, 32, "后记", "heading", listOf(28)),
    )

    @Test
    fun annotatedNovelBoundaries() {
        val lines = resource("short_novel.txt").trimEnd('\n', '\r').lines()
        val labels = labels()
        assertEquals(31, lines.size)
        assertEquals(31, labels.size)
        assertEquals((1..31).toList(), labels.map { it.line })
        for (label in labels) {
            if (label.decision == "heading") {
                assertEquals("raw title on line ${label.line}", label.rawTitle, lines[label.line - 1])
                assertEquals(lines[label.line - 1], label.rawTitle)
            }
        }
        val defects = auditAnnotatedDraft(labels, expectedBlocks())
        assertTrue("Expected no defects, got $defects", defects.isEmpty())

        val groups = labels.filter { it.decision == "heading" }.groupBy { it.group }
        assertEquals(10, groups.size)
        assertEquals(listOf(12, 13), groups.getValue("g2").map { it.line })
        assertEquals(listOf("第一章 潮声", "第二章 归途", "第三章 旧城"), listOf("g1", "g2", "g3").map {
            groups.getValue(it).first().displayTitle
        })
        assertEquals(listOf(17, 22), labels.filter { it.review }.map { it.line })

        // TOC-like front matter and the preface must remain source text, not chapter groups.
        assertTrue(labels.filter { it.line in 1..7 }.all { it.group == null })
        assertTrue(labels.filter { it.line in 2..4 }.all { it.kind == "toc-entry" })
        assertEquals("preface", labels.single { it.line == 6 }.kind)
    }

    @Test
    fun swallowingThePrefacePointsAtTheDroppedSourceLine() {
        val wrong = expectedBlocks().map {
            if (it.kind == "preface") it.copy(endLineExclusive = 6) else it
        }
        val defects = auditAnnotatedDraft(labels(), wrong)
        assertTrue("Dropping the preface must be detected: $defects", defects.any { it.line == 6 })
    }

    @Test
    fun treatingAnInlineReferenceAsHeadingPointsAtItsSourceLine() {
        val wrong = expectedBlocks().map {
            if (it.title == "后记") it.copy(headingLines = listOf(28, 30)) else it
        }
        val defects = auditAnnotatedDraft(labels(), wrong)
        assertTrue("Inline chapter reference must not be a heading: $defects", defects.any { it.line == 30 })
    }

    @Test
    fun mergingSameNumberButDifferentSubtitleIsReportedAtTheSecondHeading() {
        val wrong = expectedBlocks().flatMap {
            when (it.startLine) {
                15, 17 -> emptyList()
                else -> listOf(it)
            }
        }.toMutableList().apply {
            add(DraftBlock(15, 19, "第三章 旧城", "heading", listOf(15, 17)))
            sortBy { it.startLine }
        }
        val defects = auditAnnotatedDraft(labels(), wrong)
        assertTrue("Merging distinct same-number headings must be detected: $defects", defects.any { it.line == 17 })
    }

    @Test
    fun realNovelBoundaryAnnotationsMatchLocalSourceWhenPresent() {
        val labels = parseRealNovelLabels(resource("real_novel.tsv"))
        assertEquals(33, labels.size)
        assertEquals(27, labels.count { it.spacer == "space" })
        assertEquals((6950..6976).toList(), labels.filter { it.spacer == "space" }.map { it.number })
        assertEquals(listOf(10, 11), labels.filter { it.group == "r-g10" }.map { it.line })
        assertEquals(listOf(93), labels.filter { it.group == "r-g93" }.map { it.line })
        assertEquals(listOf(94), labels.filter { it.group == "r-g94" }.map { it.line })
        assertEquals(6977, labels.single { it.line == 344263 }.number)

        val local = sequenceOf(
            File("benchmark-fixtures/校花的贴身高手_鱼人二代.txt"),
            File("../benchmark-fixtures/校花的贴身高手_鱼人二代.txt"),
        ).firstOrNull { it.isFile }
        if (local == null) {
            println("[ANNOTATION] local real book absent; synthetic labelled sample was still verified")
            return
        }
        val lines = local.readLines(Charsets.UTF_8)
        assertEquals(534520, lines.size)
        val chapterPattern = Regex("^第\\s*([0-9０-９]+)\\s*章")
        for (label in labels) {
            val raw = lines[label.line - 1]
            assertFalse("annotated line ${label.line} must not be blank", raw.isBlank())
            val trimmed = raw.trimStart('　', ' ', '\uFEFF')
            val match = chapterPattern.find(trimmed)
            assertTrue("line ${label.line} must match the independent chapter shape: $raw", match != null)
            val digits = match!!.groupValues[1].map { ch ->
                if (ch in '０'..'９') ('0' + (ch - '０')) else ch
            }.joinToString("")
            assertEquals("chapter number on line ${label.line}", label.number, digits.toInt())
            val between = trimmed.substring(1 + match.groupValues[1].length, 1 + match.groupValues[1].length + 1)
            assertEquals(
                "number-unit spacer on line ${label.line}",
                label.spacer == "space",
                between.any { it.isWhitespace() },
            )
        }
        // Adjacent lines 10 and 11 are equivalent headings, while 93 and 94 are not.
        fun afterUnit(line: String): String {
            val t = line.trimStart('　', ' ', '\uFEFF')
            val unit = t.indexOf('章')
            return t.substring(unit + 1).trimStart('　', ' ', '．', '.', '·')
        }
        assertEquals(afterUnit(lines[9]), afterUnit(lines[10]))
        assertTrue(afterUnit(lines[92]) != afterUnit(lines[93]))
    }
}
