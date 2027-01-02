package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.data.FileTxtExportSinkFactory
import com.shuli.reader.data.NoTocFallback
import com.shuli.reader.data.NoTocMode
import com.shuli.reader.data.TxtExportChapter
import com.shuli.reader.data.TxtExportNewline
import com.shuli.reader.data.TxtExportOptions
import com.shuli.reader.data.TxtExportStructure
import com.shuli.reader.data.TxtExportVersion
import com.shuli.reader.data.TxtExporter
import com.shuli.reader.ui.reader.TxtExportHost
import com.shuli.reader.ui.reader.TxtExportHostState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import reader.layout.TextSnapshot
import java.io.File

/**
 * O01 D evidence (`exportSnapshotIsByteStable`) on a real Activity + Compose host exporting from
 * a real `.slb3` content file into real output files: READING and ORIGINAL goldens, LF/CRLF,
 * UTF-16LE, complete US-ASCII→UTF-8 fallback, C04 virtual sections never emitted, and a tracking
 * snapshot that publishes a new revision/structure after the first window still exports the
 * pinned golden without mixing the new chapter.
 */
@RunWith(AndroidJUnit4::class)
class TxtExportDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(180)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null
    private var hostState: TxtExportHostState? = null
    private lateinit var dir: File
    private lateinit var contentFile: File

    private val source =
        "第一章 山桥灯火\n\n\n" +
            "\u3000\u3000第一段正文，含双空行后段落。\n" +
            "  第二段缩进两个空格。\n" +
            "\t第三段Tab缩进。\n" +
            "\u3000“你好。”\n" +
            "※※※\n" +
            "（作者的话：感谢阅读，番外稍后更新。）\n\n" +
            "第二章 江面归舟\n\n" +
            "\u3000\u3000尾段正文👩\u200D🚀，含表情与双空行。\n\n\n"

    private val readingGolden =
        "第一章 山桥灯火\n\n" +
            "\u3000\u3000第一段正文，含双空行后段落。\n" +
            "\u3000\u3000第二段缩进两个空格。\n" +
            "\u3000\u3000第三段Tab缩进。\n" +
            "\u3000“你好。”\n\n" +
            "※※※\n\n" +
            "（作者的话：感谢阅读，番外稍后更新。）\n\n" +
            "第二章 江面归舟\n\n" +
            "\u3000\u3000尾段正文👩\u200D🚀，含表情与双空行。\n"

    private val secondStart = source.indexOf("第二章 江面归舟").toLong()

    private val structure = TxtExportStructure(
        structureId = "device-st-1",
        chapters = listOf(
            TxtExportChapter(
                "c1", "第一章 山桥灯火", 0L, secondStart, headingStart = 0L, headingEndExclusive = 8L,
            ),
            TxtExportChapter(
                "c2", "第二章 江面归舟", secondStart, source.length.toLong(),
                headingStart = secondStart, headingEndExclusive = secondStart + 8L,
            ),
        ),
    )

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "o01-${System.nanoTime()}").apply { mkdirs() }
        contentFile = File(dir, "content.slb3")
        TextContentFiles.write(contentFile, source, ByteArray(32) { (it * 5 + 2).toByte() })
    }

    @After
    fun tearDown() {
        hostState?.dispose()
        hostState = null
        hostActivity?.let { a -> InstrumentationRegistry.getInstrumentation().runOnMainSync { a.finish() } }
        hostActivity = null
        runShell("input keyevent KEYCODE_HOME")
        dir.deleteRecursively()
    }

    private fun runShell(command: String): String {
        val d = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(d).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun launchHostActivity(): ComponentActivity {
        val out = runShell("am start -W -f 0x10000000 -n ${context.packageName}/androidx.activity.ComponentActivity")
        assertTrue("shell launch failed: $out", out.contains("Status: ok") || out.contains("Activity:"))
        val deadline = System.nanoTime() + 10_000_000_000L
        var found: ComponentActivity? = null
        while (found == null && System.nanoTime() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>()
                    .firstOrNull { it.javaClass.name == "androidx.activity.ComponentActivity" }
            }
            if (found == null) Thread.sleep(100)
        }
        assertNotNull("host activity RESUMED", found)
        hostActivity = found
        return found!!
    }

    private fun statusText(): String {
        val n = composeRule.onNodeWithTag("o01-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(10_000) { statusText().contains(fragment) }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private class TrackingSnapshot(
        private val delegate: TextSnapshot,
        private val onFirstRead: () -> Unit,
    ) : TextSnapshot {
        private var reads = 0
        override val revisionId: String get() = delegate.revisionId
        override val readableEnd: Long get() = delegate.readableEnd
        override val sealed: Boolean get() = delegate.sealed
        override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
            val n = delegate.readInto(start, dest, offset, count)
            reads++
            if (reads == 1) onFirstRead()
            return n
        }
        override fun close() = delegate.close()
    }

    @Test
    fun exportSnapshotIsByteStable() {
        val state = TxtExportHostState(contentFile, "device-rev", structure, dir)
        hostState = state
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { TxtExportHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("o01-status").fetchSemanticsNodes().isNotEmpty() }

        // READING UTF-8 LF golden through the Compose host and a real output file.
        click("o01-reading")
        waitStatus("O01 READING LF charset=UTF-8 fallback=false")
        assertArrayEquals(readingGolden.toByteArray(Charsets.UTF_8), File(dir, "reading.txt").readBytes())
        val readingResult = state.lastResult!!
        assertEquals("device-rev", readingResult.revisionId)
        assertEquals("device-st-1", readingResult.structureId)
        assertEquals(readingGolden.toByteArray(Charsets.UTF_8).size.toLong(), readingResult.bytesWritten)
        assertEquals(source.length.toLong(), readingResult.charsRead)
        assertTrue("bounded windows: ${readingResult.readCalls}", readingResult.readCalls > 1)
        assertTrue("max request <= 23: ${readingResult.maxRequest}", readingResult.maxRequest <= 23)
        assertEquals(0, readingResult.virtualHeadingsSkipped)
        assertTrue(statusText().contains("bytes=${readingGolden.toByteArray(Charsets.UTF_8).size}"))

        // ORIGINAL UTF-8 LF and CRLF goldens (indentation/blank lines kept; only newline converted).
        click("o01-original")
        waitStatus("O01 ORIGINAL LF charset=UTF-8 fallback=false")
        assertArrayEquals(source.toByteArray(Charsets.UTF_8), File(dir, "original.txt").readBytes())
        click("o01-original-crlf")
        waitStatus("O01 ORIGINAL CRLF charset=UTF-8 fallback=false")
        assertArrayEquals(
            source.replace("\n", "\r\n").toByteArray(Charsets.UTF_8),
            File(dir, "original-crlf.txt").readBytes(),
        )

        // UTF-16LE encodes without BOM and without fallback.
        click("o01-utf16")
        waitStatus("O01 READING LF charset=UTF-16LE fallback=false")
        assertArrayEquals(readingGolden.toByteArray(Charsets.UTF_16LE), File(dir, "reading-utf16.txt").readBytes())
        assertFalse(state.lastResult!!.fallbackToUtf8)
        assertEquals("UTF-16LE", state.lastResult!!.charsetUsed)

        // US-ASCII cannot encode Chinese/emoji: the complete output falls back to UTF-8.
        click("o01-ascii")
        waitStatus("O01 ORIGINAL LF charset=UTF-8 fallback=true")
        assertTrue(state.lastResult!!.fallbackToUtf8)
        assertEquals("UTF-8", state.lastResult!!.charsetUsed)
        assertArrayEquals(
            "fallback file must be the complete UTF-8 golden",
            source.toByteArray(Charsets.UTF_8),
            File(dir, "original-ascii.txt").readBytes(),
        )

        // C04 virtual sections: READING/ORIGINAL never insert virtual titles.
        val noTocText = "\u3000\u3000第一段内容。\n\n\u3000\u3000第二段内容。\n\u3000\u3000第三段内容。\n"
        val decision = NoTocFallback.decide(
            headingsFound = 0, sealed = true, textLength = noTocText.length.toLong(),
            requestedMode = NoTocMode.Sections, sectionTargetChars = 10, text = noTocText,
        )
        assertTrue(decision.sections.isNotEmpty() && decision.sections.all { it.virtual })
        val virtualStructure = TxtExportStructure(
            "device-virtual",
            decision.sections.mapIndexed { i, s ->
                TxtExportChapter("v${i + 1}", "第${i + 1}节", s.range.start, s.range.endExclusive, virtual = s.virtual)
            },
        )
        val virtualContent = File(dir, "virtual.slb3")
        TextContentFiles.write(virtualContent, noTocText, ByteArray(32) { (it + 9).toByte() })
        val virtualOut = File(dir, "virtual-reading.txt")
        val virtualResult = runBlocking {
            TxtExporter.export(
                { TextContentFiles.open(virtualContent, "virtual-rev") },
                "virtual-rev", virtualStructure,
                TxtExportOptions(TxtExportVersion.READING, "UTF-8", TxtExportNewline.LF, windowChars = 7),
                FileTxtExportSinkFactory(virtualOut),
            )
        }
        val virtualGolden = "\u3000\u3000第一段内容。\n\u3000\u3000第二段内容。\n\u3000\u3000第三段内容。\n"
        assertEquals(virtualGolden, virtualOut.readText(Charsets.UTF_8))
        assertFalse("no virtual section title inserted", virtualOut.readText(Charsets.UTF_8).contains("节"))
        assertEquals(decision.sections.size, virtualResult.virtualHeadingsSkipped)

        // Pinned revision/structure: a new revision published right after the first window cannot
        // leak into the in-flight export.
        var liveRevision = "device-rev"
        var liveText = source
        val pinnedOut = File(dir, "pinned.txt")
        val pinned = runBlocking {
            TxtExporter.export(
                {
                    TrackingSnapshot(TextContentFiles.open(contentFile, "device-rev")) {
                        liveRevision = "device-rev-2"
                        liveText = source + "第三章 新增\n新增内容。\n"
                    }
                },
                "device-rev", structure,
                TxtExportOptions(TxtExportVersion.READING, "UTF-8", TxtExportNewline.LF, windowChars = 23),
                FileTxtExportSinkFactory(pinnedOut),
            )
        }
        assertArrayEquals(readingGolden.toByteArray(Charsets.UTF_8), pinnedOut.readBytes())
        assertEquals("device-rev", pinned.revisionId)
        assertEquals("device-st-1", pinned.structureId)
        assertEquals("device-rev-2", liveRevision)
        assertTrue(liveText.contains("新增内容"))
        assertFalse("new chapter content must not enter the pinned export", pinnedOut.readText(Charsets.UTF_8).contains("新增内容"))
        assertFalse(pinnedOut.readText(Charsets.UTF_8).contains("第三章 新增"))

        println(
            "[O01-device] ${statusText()} readingBytes=${File(dir, "reading.txt").length()} " +
                "originalCrlfBytes=${File(dir, "original-crlf.txt").length()} " +
                "utf16Bytes=${File(dir, "reading-utf16.txt").length()} " +
                "virtualSkipped=${virtualResult.virtualHeadingsSkipped} pinned=${pinned.revisionId} " +
                "liveRevision=$liveRevision",
        )
    }
}
