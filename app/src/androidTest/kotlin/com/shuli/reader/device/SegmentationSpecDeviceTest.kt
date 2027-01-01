package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.SegmentationEngine
import com.shuli.reader.data.SegmentationSpec
import com.shuli.reader.data.SegmentationSpecCodec
import com.shuli.reader.data.SegmentationSpecException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.SourceRange
import java.io.File

/**
 * C05 device evidence: preview and apply use one SegmentationSpec; default whole-line and
 * explicit capture-group titles map back to raw source ranges; the spec survives a real file
 * encode/decode/reopen; sampling cannot be applied; invalid regex/capture are rejected.
 */
@RunWith(AndroidJUnit4::class)
class SegmentationSpecDeviceTest {
    private lateinit var dir: File
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "c05-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun previewUsesAppliedSpec() {
        val text = "第1章 风起\n正文一。\n第2章 雨落\n正文二。\n"
        val pattern = "^第(\\d+)章\\s*(.*)$"
        val wholeSpec = SegmentationSpec(pattern = pattern)
        val captureSpec = SegmentationSpec(pattern = pattern, captureGroup = 2)
        val engine = SegmentationEngine()

        val whole = engine.preview(text, wholeSpec)
        val captured = engine.preview(text, captureSpec)
        assertEquals(listOf("第1章 风起", "第2章 雨落"), whole.headings.map { it.title })
        assertEquals(listOf("风起", "雨落"), captured.headings.map { it.title })
        assertEquals(listOf(SourceRange(0L, 6L), SourceRange(12L, 18L)), captured.headings.map { it.lineRange })
        assertEquals(listOf(SourceRange(4L, 6L), SourceRange(16L, 18L)), captured.headings.map { it.titleRange })
        assertEquals(captured.headings, engine.apply(captured, captureSpec))

        // Persist the applied spec to a real file and reopen it: digest and results stay identical.
        val specFile = File(dir, "segmentation.spec")
        specFile.writeText(SegmentationSpecCodec.encode(captureSpec))
        val reopened = SegmentationSpecCodec.decode(specFile.readText())
        assertEquals(captureSpec, reopened)
        val reopenedPreview = engine.preview(text, reopened)
        assertEquals(captured.digest, reopenedPreview.digest)
        assertEquals(captured.headings, engine.apply(reopenedPreview, reopened))

        // Sampling scans only the prefix range and cannot be committed as a full classification.
        val sample = engine.preview(text, captureSpec, scanLimitChars = 8)
        assertFalse(sample.completeScan)
        assertEquals(SourceRange(0L, 8L), sample.scannedRange)
        assertEquals(listOf("风起"), sample.headings.map { it.title })
        assertThrows(SegmentationSpecException::class.java) { engine.apply(sample, captureSpec) }

        val invalidRegexSpec = SegmentationSpec(pattern = "[bad")
        val invalidRegex = engine.preview(text, invalidRegexSpec)
        assertTrue(invalidRegex.invalidRegex)
        assertTrue(invalidRegex.headings.isEmpty())
        assertThrows(SegmentationSpecException::class.java) { engine.apply(invalidRegex, invalidRegexSpec) }

        val badCaptureSpec = SegmentationSpec(pattern = pattern, captureGroup = 9)
        val badCapture = engine.preview(text, badCaptureSpec)
        assertTrue(badCapture.invalidCapture)
        assertThrows(SegmentationSpecException::class.java) { engine.apply(badCapture, badCaptureSpec) }
    }
}
