package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.RealNovelLabel
import reader.layout.parseRealNovelLabels
import java.io.File

/**
 * C08 JVM + human-check contract: the auditor evaluates candidates by number, title context,
 * volume, front-matter density and whole-book distribution against the independent hand
 * labelled boundary set. It must not use the raw candidate count or the last chapter number
 * as the answer, and must report front-matter TOC entries / spaced numbers / same-number
 * conflicts with their source lines.
 */
class RealNovelTocAuditTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream("annotated/$name")) {
            "Missing test resource annotated/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun labels(): List<RealNovelLabel> = parseRealNovelLabels(resource("real_novel.tsv"))

    private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

    private fun syntheticHeading(label: RealNovelLabel): String = when (label.line) {
        10 -> "第0001章 神奇的任务"
        11 -> "　　第0001章．神奇的任务"
        93 -> "第${label.number}章 你很有钱？"
        94 -> "第${label.number}章王心妍"
        else -> if (label.spacer == "space") "第 ${label.number} 章 标题${label.number}"
        else "第${pad(label.number, 4)}章 标题${label.number}"
    }

    private fun syntheticFromLabels(labels: List<RealNovelLabel>): List<String> {
        val maxLine = labels.maxOf { it.line }
        val lines = MutableList(maxLine) { "正文行${it + 1}。" }
        for (label in labels) lines[label.line - 1] = syntheticHeading(label)
        return lines
    }

    private fun verifyAgainstLabels(
        lines: List<String>,
        labels: List<RealNovelLabel>,
        label: String,
        expectedLast: Int?,
    ) {
        val report = RealNovelTocAuditor.audit(lines)
        val byLine = report.boundaries.associateBy { it.line }
        for (expected in labels) {
            val actual = byLine[expected.line]
            assertTrue("$label: missing annotated boundary at line ${expected.line}", actual != null)
            assertEquals("$label: chapter number at line ${expected.line}", expected.number, actual!!.number)
            assertEquals(
                "$label: number-unit spacer at line ${expected.line}",
                expected.spacer == "space",
                actual.spacedNumber,
            )
        }
        assertEquals(
            "$label: every annotated heading must be an accepted boundary",
            emptyList<RealNovelLabel>(),
            RealNovelTocAuditor.diffAgainstLabels(report, labels).missing,
        )
        assertTrue(
            "$label: mismatch against annotations: ${RealNovelTocAuditor.diffAgainstLabels(report, labels).mismatched}",
            RealNovelTocAuditor.diffAgainstLabels(report, labels).mismatched.isEmpty(),
        )

        // Adjacent equivalent headings (10/11) form one display group keeping both source lines.
        val group10 = report.groups.single { 10 in it.lines }
        assertEquals(listOf(10, 11), group10.lines)
        assertEquals(1, group10.number)
        // Same number with a different subtitle (93/94) stays two groups and is flagged for review.
        val group93 = report.groups.single { 93 in it.lines }
        val group94 = report.groups.single { 94 in it.lines }
        assertNotEquals("$label: 93 and 94 must not be merged", group93.groupId, group94.groupId)
        assertEquals(listOf(93), group93.lines)
        assertEquals(listOf(94), group94.lines)
        assertTrue("$label: same-number conflict must be flagged at 93", group93.reviewConflict)
        assertTrue("$label: same-number conflict must be flagged at 94", group94.reviewConflict)
        assertTrue(
            "$label: diagnostics must mention same-number conflict",
            report.diagnostics.any { it.code == "same-number-conflict" },
        )

        // 6950..6976: all 27 spaced source boundaries, and their adjacent body lines are not boundaries.
        val spaced = labels.filter { it.spacer == "space" }
        assertEquals(27, spaced.size)
        assertEquals((6950..6976).toList(), spaced.map { it.number })
        val line6949 = labels.first { it.number == 6949 }.line
        val line6977 = labels.first { it.number == 6977 }.line
        val boundariesInRange = report.boundaries.filter { it.line in line6949..line6977 }
        assertEquals(
            "$label: boundaries in 6949..6977 range must be exactly the annotated lines",
            (spaced.map { it.line } + line6949 + line6977).toSet(),
            boundariesInRange.map { it.line }.toSet(),
        )
        for (expected in spaced) {
            val b = byLine[expected.line]!!
            assertTrue("$label: ${expected.number} must be spaced", b.spacedNumber)
            val after = lines[expected.line] // 1-based next line
            assertTrue("$label: body line after ${expected.line} must exist", after.isNotBlank())
            assertFalse(
                "$label: body line after ${expected.line} must not be a boundary",
                byLine.containsKey(expected.line + 1),
            )
            assertEquals(
                "$label: previous line before ${expected.line} must not be a boundary",
                null,
                byLine[expected.line - 1]?.takeIf { it.number in 6950..6976 },
            )
        }
        if (expectedLast != null) {
            assertEquals("$label: last chapter number comes from the last accepted chapter", expectedLast, report.lastChapterNumber)
        }
    }

    @Test
    fun realNovelBoundariesMatchAnnotations() {
        val labels = labels()
        assertEquals(33, labels.size)
        assertEquals(27, labels.count { it.spacer == "space" })
        assertEquals(listOf(10, 11), labels.filter { it.group == "r-g10" }.map { it.line })
        assertEquals(listOf(93), labels.filter { it.group == "r-g93" }.map { it.line })
        assertEquals(listOf(94), labels.filter { it.group == "r-g94" }.map { it.line })

        // Independent synthetic sample built from the annotations (always runs, no novel text).
        val synthetic = syntheticFromLabels(labels)
        verifyAgainstLabels(synthetic, labels, "synthetic", expectedLast = 6977)
        val syntheticReport = RealNovelTocAuditor.audit(synthetic)
        assertTrue(
            "synthetic: raw candidates must equal accepted boundaries when there are no rejections",
            syntheticReport.candidates.size == syntheticReport.boundaries.size,
        )

        // Count / last-number alone cannot be the answer: drop the 6950 boundary and add the
        // adjacent body line instead (same boundary count, same last chapter number 6977).
        val line6950 = labels.first { it.number == 6950 }.line
        val wrongBoundaries = syntheticReport.boundaries.filter { it.line != line6950 } + TocAuditBoundary(
            line = line6950 + 1,
            title = "正文",
            number = null,
            unit = "",
            subtitle = "",
            spacedNumber = false,
            kind = "body",
            volumeKey = "",
            groupId = "wrong",
        )
        val wrongReport = syntheticReport.copy(boundaries = wrongBoundaries)
        val diff = RealNovelTocAuditor.diffAgainstLabels(wrongReport, labels)
        assertEquals("wrong report must list the missing annotated boundary", listOf(line6950), diff.missing.map { it.line })
        assertTrue("wrong report must list the extra body line", diff.extra.contains(line6950 + 1))
        assertFalse(diff.isClean)
        assertEquals("wrong report keeps the same boundary count", syntheticReport.boundaries.size, wrongBoundaries.size)
        assertEquals("wrong report keeps the same last chapter number", syntheticReport.lastChapterNumber, wrongReport.lastChapterNumber)

        // Dense front TOC list is identified as TOC, not accepted as chapter structure.
        val denseFront = listOf("目录") + (1..8).map { "第${it}章 标题${it}" } + listOf(
            "",
            "第1章 真正的开始",
            "开头正文。",
            "第2章 继续",
            "继续正文。",
            "正文中引用：第三章已经结束。",
            "第3章已经结束。",
        )
        val denseReport = RealNovelTocAuditor.audit(denseFront)
        assertEquals((2..9).toList(), denseReport.rejectedFrontTocLines)
        assertEquals("dense front TOC entries must not become chapters", listOf(11, 13), denseReport.boundaries.map { it.line })
        assertEquals(2, denseReport.lastChapterNumber)
        assertEquals(2, denseReport.boundaries.size)
        assertTrue("raw candidates include rejected front TOC/body reference", denseReport.candidates.size > denseReport.boundaries.size)
        val frontCandidates = denseReport.candidates.filter { it.line in 2..9 }
        assertTrue(frontCandidates.all { !it.accepted && it.reason == "front-matter-toc" })
        val bodyRef = denseReport.candidates.single { it.line == 16 }
        assertFalse(bodyRef.accepted)
        assertEquals("body-reference", bodyRef.reason)
        assertFalse(denseReport.boundaries.any { it.line == 16 })
        // Spaced chapter number in the real structure is still accepted.
        val spacedReport = RealNovelTocAuditor.audit(listOf("第 6950 章 归途", "正文。"))
        assertEquals(1, spacedReport.boundaries.size)
        assertTrue(spacedReport.boundaries.single().spacedNumber)
        assertEquals(6950, spacedReport.lastChapterNumber)

        // Mixed front TOC + a volume heading: volume tracking keeps same numbers apart.
        val volumeReport = RealNovelTocAuditor.audit(
            listOf(
                "第一卷 风起", "正文一。", "第1章 初见", "正文二。",
                "第二卷 云涌", "正文三。", "第1章 再会", "正文四。",
            ),
        )
        val volumes = volumeReport.boundaries.filter { it.kind == "chapter" }
        assertEquals(listOf(3, 7), volumes.map { it.line })
        assertTrue(volumes[0].volumeKey != volumes[1].volumeKey)
        assertTrue(volumeReport.groups.none { it.reviewConflict })

        // Real book: run the full audit only when the local fixture is present (not committed).
        val local = sequenceOf(
            File("benchmark-fixtures/校花的贴身高手_鱼人二代.txt"),
            File("../benchmark-fixtures/校花的贴身高手_鱼人二代.txt"),
        ).firstOrNull { it.isFile }
        if (local == null) {
            println("[C08] local real book absent; synthetic labelled sample and dense/spaced/volume cases verified")
            return
        }
        val lines = local.readLines(Charsets.UTF_8)
        assertEquals(534520, lines.size)
        val t0 = System.nanoTime()
        val report = RealNovelTocAuditor.audit(lines)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        println(
            "[C08] realNovel boundaries=${report.boundaries.size} candidates=${report.candidates.size} " +
                "groups=${report.groups.size} rejectedFront=${report.rejectedFrontTocLines.size} " +
                "lastNumber=${report.lastChapterNumber} elapsedMs=$elapsedMs",
        )
        verifyAgainstLabels(lines, labels, "real-book", expectedLast = null)
        assertTrue(
            "real book: last chapter number is the real book's own last number, not the annotation endpoint 6977",
            (report.lastChapterNumber ?: 0) > 6977,
        )
        val annotatedLines = labels.map { it.line }.toSet()
        val extraInAnnotatedRange = report.boundaries.filter {
            it.line in 342757..344263 && it.line !in annotatedLines
        }.map { it.line }
        assertTrue(
            "real book: unexpected boundaries inside annotated range: $extraInAnnotatedRange",
            extraInAnnotatedRange.isEmpty(),
        )
        assertTrue("full-book audit must stay linear ($elapsedMs ms)", elapsedMs < 30_000)
    }
}
