package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange
import reader.layout.TocRule

/**
 * C05 JVM contract: import, sampling preview, full preview, apply and reopen all use the same
 * SegmentationSpec. The default title is the whole trimmed line; an explicit capture group
 * maps back to raw source; manual rules override inline patterns; invalid regex/capture and
 * stale rule/spec previews never apply; a sample scan cannot be committed as a full scan.
 */
class SegmentationSpecTest {
    private val numberedPattern = "^第(\\d+)章\\s*(.*)$"
    private val text = "第1章 风起\n正文一。\n第2章 雨落\n正文二。\n"

    @Test
    fun previewUsesAppliedSpec() {
        val engine = SegmentationEngine()

        // Default title = the whole trimmed line.
        val wholeSpec = SegmentationSpec(pattern = numberedPattern)
        val whole = engine.preview(text, wholeSpec)
        assertTrue(whole.completeScan)
        assertFalse(whole.invalidRegex || whole.invalidCapture || whole.unresolvedManualRule)
        assertEquals(listOf("第1章 风起", "第2章 雨落"), whole.headings.map { it.title })
        assertEquals(listOf(false, false), whole.headings.map { it.captured })
        assertEquals(listOf(SourceRange(0L, 6L), SourceRange(12L, 18L)), whole.headings.map { it.lineRange })
        assertEquals(whole.headings.map { it.lineRange }, whole.headings.map { it.titleRange })
        assertEquals(whole.headings, engine.apply(whole, wholeSpec))

        // An explicit capture group extracts the same title and maps its raw source range.
        val capturedSpec = SegmentationSpec(pattern = numberedPattern, captureGroup = 2)
        val captured = engine.preview(text, capturedSpec)
        assertEquals(listOf("风起", "雨落"), captured.headings.map { it.title })
        assertEquals(listOf(true, true), captured.headings.map { it.captured })
        assertEquals(listOf(SourceRange(4L, 6L), SourceRange(16L, 18L)), captured.headings.map { it.titleRange })
        assertEquals(listOf(SourceRange(0L, 6L), SourceRange(12L, 18L)), captured.headings.map { it.lineRange })
        assertEquals(captured.headings, engine.apply(captured, capturedSpec))

        // Empty pattern uses the default heuristic, also with whole-line titles.
        val heuristic = engine.preview(text, SegmentationSpec())
        assertEquals(listOf("第1章 风起", "第2章 雨落"), heuristic.headings.map { it.title })

        // Sampling only reports the scanned range and cannot be applied as the full scan.
        val sampled = engine.preview(text, capturedSpec, scanLimitChars = 8)
        assertFalse(sampled.completeScan)
        assertEquals(SourceRange(0L, 8L), sampled.scannedRange)
        assertEquals(listOf("风起"), sampled.headings.map { it.title })
        val sampleError = assertThrows(SegmentationSpecException::class.java) {
            engine.apply(sampled, capturedSpec)
        }
        assertTrue(sampleError.message!!.contains("sample"))
        val full = engine.preview(text, capturedSpec)
        assertTrue(full.completeScan)
        assertEquals(SourceRange(0L, text.length.toLong()), full.scannedRange)
        assertEquals(captured.headings, engine.apply(full, capturedSpec))

        // Reopen: serialized spec decodes to the same value/digest and yields the same result.
        for (spec in listOf(wholeSpec, capturedSpec, SegmentationSpec(pattern = numberedPattern, manualRuleId = 7, captureGroup = 1))) {
            val encoded = SegmentationSpecCodec.encode(spec)
            val decoded = SegmentationSpecCodec.decode(encoded)
            assertEquals(spec, decoded)
            assertEquals(engine.digest(spec), engine.digest(decoded))
        }
        val reopened = SegmentationSpecCodec.decode(SegmentationSpecCodec.encode(capturedSpec))
        assertEquals(captured.headings, engine.preview(text, reopened).headings)
        assertEquals(captured.digest, engine.digest(reopened))

        // Options are part of the spec identity; changing any of them invalidates a preview.
        assertNotEquals(engine.digest(capturedSpec), engine.digest(capturedSpec.copy(captureGroup = 1)))
        assertNotEquals(engine.digest(capturedSpec), engine.digest(capturedSpec.copy(maxTitleLength = 41)))
        assertNotEquals(engine.digest(capturedSpec), engine.digest(capturedSpec.copy(requireSingleLine = false)))
        assertThrows(SegmentationSpecException::class.java) {
            engine.apply(captured, capturedSpec.copy(captureGroup = 1))
        }

        // Length boundary uses the trimmed raw length, inclusive at the boundary.
        val boundarySpec = SegmentationSpec(pattern = numberedPattern, captureGroup = 2, maxTitleLength = 6)
        val boundary = engine.preview("第1章 风起\n第12章 长风起\n", boundarySpec)
        assertEquals(listOf("风起"), boundary.headings.map { it.title })
        assertEquals(SourceRange(0L, 6L), boundary.headings.single().lineRange)

        // An optional non-participating group falls back to the whole line and is counted.
        val optionalPattern = "^第(\\d+)章(?:\\s+(.+))?$"
        val fallback = engine.preview(
            "第1章\n第2章 雨落\n",
            SegmentationSpec(pattern = optionalPattern, captureGroup = 2),
        )
        assertEquals(listOf("第1章", "雨落"), fallback.headings.map { it.title })
        assertEquals(listOf(false, true), fallback.headings.map { it.captured })
        assertEquals(1, fallback.captureFallbacks)
        assertEquals(fallback.headings, engine.apply(fallback, SegmentationSpec(pattern = optionalPattern, captureGroup = 2)))
    }

    @Test
    fun manualRuleInvalidRegexAndCaptureAreHandled() {
        val manual = TocRule(
            id = 100,
            enable = true,
            name = "bracket",
            rule = "^【(.+?)】",
            example = "【风起】上",
            serialNumber = 1,
        )
        val engine = SegmentationEngine(listOf(manual))
        val spec = SegmentationSpec(pattern = "^第.*$", manualRuleId = 100, captureGroup = 1)
        val preview = engine.preview("【风起】上\n第1章 风起\n正文\n", spec)
        assertEquals("manual rule must override the inline pattern", listOf("风起"), preview.headings.map { it.title })
        assertTrue(preview.headings.single().captured)
        assertEquals(SourceRange(1L, 3L), preview.headings.single().titleRange)
        assertEquals(listOf("风起"), engine.apply(preview, spec).map { it.title })

        // A changed rule makes the earlier preview stale: the rule digest is not the same.
        val changed = SegmentationEngine(
            listOf(manual.copy(rule = "^\\[(.+?)\\]", example = "[风起]上")),
        )
        assertNotEquals(engine.digest(spec), changed.digest(spec))
        val stale = assertThrows(SegmentationSpecException::class.java) { changed.apply(preview, spec) }
        assertTrue(stale.message!!.contains("stale"))

        val invalidRegexSpec = SegmentationSpec(pattern = "[unclosed")
        val invalidRegex = engine.preview(text, invalidRegexSpec)
        assertTrue(invalidRegex.invalidRegex)
        assertTrue(invalidRegex.headings.isEmpty())
        assertThrows(SegmentationSpecException::class.java) { engine.apply(invalidRegex, invalidRegexSpec) }

        val badCaptureSpec = SegmentationSpec(pattern = numberedPattern, captureGroup = 9)
        val badCapture = engine.preview(text, badCaptureSpec)
        assertTrue(badCapture.invalidCapture)
        assertTrue(badCapture.headings.isEmpty())
        assertThrows(SegmentationSpecException::class.java) { engine.apply(badCapture, badCaptureSpec) }

        val missingRuleSpec = SegmentationSpec(manualRuleId = 999)
        val missing = engine.preview(text, missingRuleSpec)
        assertTrue(missing.unresolvedManualRule)
        assertThrows(SegmentationSpecException::class.java) { engine.apply(missing, missingRuleSpec) }
    }
}
