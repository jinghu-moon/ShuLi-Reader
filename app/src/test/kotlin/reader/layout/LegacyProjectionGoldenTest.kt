package reader.layout

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader

/**
 * A03 negative controls: changing one line end while keeping the same page count
 * must surface the first affected line, not be hidden by equal totals.
 */
class LegacyProjectionGoldenTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("annotated/$name")) {
            "Missing test resource annotated/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun goldenFile(): File = sequenceOf(
        File("src/test/resources/annotated/legacy_layout_golden.tsv"),
        File("app/src/test/resources/annotated/legacy_layout_golden.tsv"),
        File("../app/src/test/resources/annotated/legacy_layout_golden.tsv"),
    ).first { it.parentFile?.isDirectory == true }

    private fun sampleSnapshot(): ReferenceSnapshot = ReferenceSnapshot(
        paragraphs = listOf(
            ReferenceParagraph(0, true, "第一章 旧渡口"),
            ReferenceParagraph(1, false, "潮水漫过石阶，船还没有来。"),
        ),
        pages = listOf(ReferencePage(340, 0, 0, 31, 2)),
        lines = listOf(
            ReferenceLine(340, 0, 0, 0, true, 0, 8, "第一章 旧渡口"),
            ReferenceLine(340, 0, 1, 1, false, 9, 31, "潮水漫过石阶，船还没有来。"),
        ),
    )

    @Test
    fun changedLineEndWithSamePageCountReportsTheFirstDifferingLine() {
        val expected = sampleSnapshot()
        val actual = sampleSnapshot().copy(
            lines = expected.lines.map {
                if (it.line == 1) it.copy(endOffset = 30) else it
            },
        )
        val diff = firstReferenceDifference(expected, actual)
        assertNotNull("A moved line end must not pass because total pages are equal", diff)
        assertTrue(diff!!.detail, diff.detail.contains("line[width=340,page=0,line=1].endOffset"))
    }

    @Test
    fun firstDifferenceIsReturnedEvenWhenALaterLineAlsoChanged() {
        val expected = sampleSnapshot()
        val actual = sampleSnapshot().copy(
            lines = expected.lines.map {
                when (it.line) {
                    0 -> it.copy(endOffset = 7)
                    1 -> it.copy(endOffset = 30)
                    else -> it
                }
            },
        )
        val diff = firstReferenceDifference(expected, actual)
        assertNotNull(diff)
        assertTrue(diff!!.detail, diff.detail.contains("line[width=340,page=0,line=0].endOffset"))
    }

    @Test
    fun identicalSnapshotHasNoDifference() {
        assertNull(firstReferenceDifference(sampleSnapshot(), sampleSnapshot()))
    }

    @Test
    fun frozenProjectionMatchesV2PreprocessorAtBaseline() {
        val raw = resource("legacy_projection_input.txt")
        val sink = BookBuilder()
        val pre = TextPreprocessor(TextPreprocessor.Options(mergeHardWraps = false))
        pre.process(StringReader(raw), pre.analyzeText(raw, Charsets.UTF_8), sink)
        val book = sink.build()
        assertEquals(1, book.chapterHasHeading.count { it })
        assertEquals(LegacyProjection.chapterText(raw), book.text)
        assertEquals(listOf("第一章 潮声里的旧渡口"), book.chapterTitles)
    }

    @Test
    fun legacyProjectionGolden() {
        val raw = resource("legacy_projection_input.txt")
        val actual = LegacyReference.capture(raw)
        if (System.getenv("SHULI_WRITE_GOLDEN") == "true") {
            val target = goldenFile()
            target.writeText(LegacyReference.encode(actual), Charsets.UTF_8)
            println("[GOLDEN] wrote ${target.absolutePath}")
            return
        }
        val expected = LegacyReference.decode(resource("legacy_layout_golden.tsv"))
        val diff = firstReferenceDifference(expected, actual)
        assertNull(
            diff?.let { "${it.detail}: expected=${it.expected} actual=${it.actual}" },
            diff,
        )
        assertEquals(listOf(300, 340, 350, 420), actual.pages.map { it.width }.distinct())
        assertEquals(14, actual.paragraphs.size)
        assertTrue(actual.pages.size >= 4)
        assertTrue(actual.lines.size > actual.pages.size)
    }
}
