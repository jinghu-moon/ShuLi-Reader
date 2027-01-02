package com.shuli.reader.device

import android.graphics.Paint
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
import com.shuli.reader.data.CopyVisible
import com.shuli.reader.data.HideSource
import com.shuli.reader.data.RangeKind
import com.shuli.reader.data.SourceProjectionMap
import com.shuli.reader.data.SourceProjectionMapBuilder
import com.shuli.reader.ui.reader.SelectionBounds
import com.shuli.reader.ui.reader.SelectionGlyph
import com.shuli.reader.ui.reader.SelectionHandleKind
import com.shuli.reader.ui.reader.SelectionHost
import com.shuli.reader.ui.reader.SelectionHostState
import com.shuli.reader.ui.reader.SelectionMode
import com.shuli.reader.ui.reader.SelectionPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.SourceRange

/**
 * Q04 D evidence (`selectionSurvivesPageEdges`) on a real Activity + Compose host with real
 * Android `Paint` glyph widths: dragging across the page edge extends a selection on the matching
 * page commit in both directions, selection crosses a hidden control character (display copy
 * drops it, source copy keeps it) and a ZWJ emoji/combining cluster without splitting, copy and
 * share/correction carry golden text and source ranges, a small inline limit routes oversized
 * selections to the export entry, rotation recomputes handles from new measured glyph boxes,
 * off-page selections have no dangling handles, background hides handles, and cancel clears
 * handles plus actions.
 */
@RunWith(AndroidJUnit4::class)
class SelectionDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(120)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null

    // source: □□甲乙\u0001丙丁👩‍🚀目标e\u0301戊己 (18 UTF-16 units)
    // display: 甲乙丙丁👩‍🚀目标e\u0301戊己 (15 UTF-16 units)
    private val source = "□□甲乙\u0001丙丁👩\u200D🚀目标e\u0301戊己"
    private val display = "甲乙丙丁👩\u200D🚀目标e\u0301戊己"
    private val map: SourceProjectionMap = SourceProjectionMapBuilder.build(
        source, 0L,
        listOf(
            HideSource(0, 2, RangeKind.HiddenIndent),
            CopyVisible(2, 2),
            HideSource(4, 1, RangeKind.HiddenControl),
            CopyVisible(5, 13),
        ),
    )
    private val clusters = listOf(
        2L to 3L, 3L to 4L, 5L to 6L, 6L to 7L, 7L to 12L,
        12L to 13L, 13L to 14L, 14L to 16L, 16L to 17L, 17L to 18L,
    )

    @After
    fun tearDown() {
        hostActivity?.let { a -> InstrumentationRegistry.getInstrumentation().runOnMainSync { a.finish() } }
        hostActivity = null
        runShell("input keyevent KEYCODE_HOME")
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
        val n = composeRule.onNodeWithTag("q04-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(8_000) { statusText().contains(fragment) }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun main(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    /** Build two pages with real Android Paint widths for each grapheme cluster. */
    private fun buildPages(textSize: Float): List<SelectionPage> {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            textScaleX = 1f
        }
        val top = 20f
        val bottom = top + textSize + 12f
        val gap = 4f
        fun page(id: String, from: Int, to: Int, startOffset: Long, endOffset: Long): SelectionPage {
            var x = 10f
            val glyphs = ArrayList<SelectionGlyph>()
            for (i in from until to) {
                val (s, e) = clusters[i]
                val displayText = map.projectedText.substring(
                    map.projectedRangeFor(SourceRange(s, e)).start,
                    map.projectedRangeFor(SourceRange(s, e)).endExclusive,
                )
                val width = paint.measureText(displayText).coerceAtLeast(4f)
                glyphs += SelectionGlyph(s, e, x, top, x + width, bottom)
                x += width + gap
            }
            return SelectionPage(
                pageId = id,
                sourceStart = startOffset,
                sourceEndExclusive = endOffset,
                bounds = SelectionBounds(0f, top - 8f, x + 10f, bottom + 8f),
                glyphs = glyphs,
            )
        }
        // p0: 甲 乙 丙 丁 emoji 目 (indices 0..5); p1: 标 é 戊 己 (indices 6..9)
        return listOf(page("p0", 0, 6, 2L, 13L), page("p1", 6, 10, 13L, 18L))
    }

    private fun glyph(page: SelectionPage, sourceStart: Long): SelectionGlyph =
        page.glyphs.first { it.sourceStart == sourceStart }

    private fun midX(g: SelectionGlyph): Float = (g.left + g.right) / 2f
    private fun midY(g: SelectionGlyph): Float = (g.top + g.bottom) / 2f

    @Test
    fun selectionSurvivesPageEdges() {
        val pages = buildPages(36f)
        val p0 = pages[0]
        val p1 = pages[1]
        val emoji = glyph(p0, 7L)
        assertTrue("real Paint measured a positive ZWJ emoji advance: ${emoji.right - emoji.left}", emoji.right - emoji.left > 0f)
        assertTrue("source cluster is exactly the ZWJ emoji range", emoji.sourceStart == 7L && emoji.sourceEndExclusive == 12L)
        val state = SelectionHostState("device-rev-1", source, map, pages, "p0", SelectionMode.PAGED, maxInlineCopyChars = 100)
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { SelectionHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("q04-status").fetchSemanticsNodes().isNotEmpty() }

        // Tap 甲 (left half => source 2) and drag to 目 (right half => source 13): [2,13).
        val jia = glyph(p0, 2L)
        val mu = glyph(p0, 12L)
        val midY0 = midY(jia)
        main {
            state.begin(jia.left + 1f, midY0)
            state.drag(mu.right - 1f, midY0)
        }
        composeRule.waitForIdle()
        waitStatus("range=2..13")
        assertTrue("two visible handles attached to glyphs: ${statusText()}",
            statusText().contains("handles=2") && statusText().contains("visible=true"))
        assertEquals(11L, state.snapshot.selectionLengthSource)
        assertEquals(10L, state.snapshot.selectionLengthDisplay)
        val startHandle = state.snapshot.handles.first { it.kind == SelectionHandleKind.START }
        val endHandle = state.snapshot.handles.first { it.kind == SelectionHandleKind.END }
        assertEquals(2L, startHandle.sourceOffset)
        assertEquals(13L, endHandle.sourceOffset)
        assertEquals(mu.right, endHandle.right, 0.01f)
        assertTrue("tap/handle x coordinates come from real measured glyph boxes", startHandle.left == jia.left && mu.right > jia.left)

        // Golden display copy drops the hidden control; source copy keeps it; emoji exactly once.
        click("q04-copy-display")
        assertEquals("TEXT:甲乙丙丁👩\u200D🚀目", state.lastCopy)
        assertFalse("display copy has no hidden control", state.lastCopy.contains('\u0001'))
        assertTrue("emoji copied once as a whole cluster", state.lastCopy.windowed("👩\u200D🚀".length).count { it == "👩\u200D🚀" } == 1)
        click("q04-copy-source")
        assertEquals("TEXT:甲乙\u0001丙丁👩\u200D🚀目", state.lastCopy)
        click("q04-share")
        assertEquals("SHARE:false:甲乙丙丁👩\u200D🚀目:2:13", state.lastAction)
        click("q04-correct")
        assertEquals("CORRECTION:false:甲乙\u0001丙丁👩\u200D🚀目:2:13", state.lastAction)

        // Drag below p0 => NEXT page request; the matching commit extends to p1's end (18).
        main { state.drag(midX(mu), p0.bounds.bottom + 30f) }
        composeRule.waitForIdle()
        waitStatus("pending=PAGED:NEXT#1")
        assertTrue("one page-turn request: ${statusText()}", statusText().contains("pageTurns=1"))
        click("q04-commit-next")
        waitStatus("range=2..18")
        assertTrue("extension covers both pages with two handles: ${statusText()}",
            statusText().contains("handles=2") && statusText().contains("pageTurns=1"))
        click("q04-copy-display")
        assertEquals("TEXT:$display", state.lastCopy)
        assertEquals(15L, state.snapshot.selectionLengthDisplay)
        assertEquals(16L, state.snapshot.selectionLengthSource)

        // Bidirectional: start at the far end of p1 (source 18) and drag above p1 => PREVIOUS;
        // matching commit extends the focus to p0's start (2), still covering [2,18).
        val ji = glyph(p1, 17L)
        main {
            state.begin(ji.right - 1f, midY(ji))
            state.drag(midX(ji), p1.bounds.top - 30f)
        }
        composeRule.waitForIdle()
        waitStatus("pending=PAGED:PREVIOUS#2")
        click("q04-commit-prev")
        waitStatus("range=2..18")
        assertEquals(18L, state.snapshot.anchorSource)
        assertEquals(2L, state.snapshot.focusSource)
        click("q04-copy-display")
        assertEquals("TEXT:$display", state.lastCopy)

        // Scroll mode uses the same source anchor: an edge drag requests SCROLL, and the next
        // viewport commit extends the selection without touching the paged counter.
        click("q04-scroll")
        main {
            state.begin(jia.left + 1f, midY0)
            state.drag(mu.right - 1f, midY0)
            state.drag(midX(mu), p0.bounds.bottom + 30f)
        }
        composeRule.waitForIdle()
        waitStatus("pending=SCROLL:NEXT#3")
        assertTrue("scroll request counted, page turns unchanged: ${statusText()}",
            statusText().contains("scrolls=1") && statusText().contains("pageTurns=2"))
        click("q04-commit-next")
        waitStatus("range=2..18")
        assertEquals(1, state.snapshot.scrollRequests)
        assertEquals(2, state.snapshot.pageTurnRequests)

        // Rotation: fresh real Paint size (52) re-measures wider glyphs; selection range survives
        // and handles move to the new boxes; off-page layout has no dangling handles.
        val rotated = buildPages(52f)
        val oldStartRight = state.snapshot.handles.first { it.kind == SelectionHandleKind.START }.right
        main { state.rotate(rotated, "p0") }
        composeRule.waitForIdle()
        waitStatus("range=2..18")
        val newStartRight = state.snapshot.handles.first { it.kind == SelectionHandleKind.START }.right
        assertTrue("handles recomputed at the new layout (old right=$oldStartRight new right=$newStartRight)", newStartRight > oldStartRight)
        assertTrue("still two handles after rotate: ${statusText()}", statusText().contains("handles=2") && statusText().contains("visible=true"))
        click("q04-copy-display")
        assertEquals("TEXT:$display", state.lastCopy)
        main {
            state.rotate(
                listOf(
                    SelectionPage(
                        "other", 18L, 18L, SelectionBounds(0f, 0f, 300f, 200f), emptyList(),
                    ),
                ),
                "other",
            )
        }
        composeRule.waitForIdle()
        assertTrue("off-page selection has no dangling handles: ${statusText()}",
            statusText().contains("handles=0") && statusText().contains("visible=false") && statusText().contains("range=2..18"))
        main { state.rotate(rotated, "p0") }
        composeRule.waitForIdle()
        assertTrue("handles return once the selection is laid out again: ${statusText()}", statusText().contains("visible=true"))

        // Background hides handles (selection kept); foreground restores; cancel clears handles
        // and every action entry.
        click("q04-background")
        assertTrue("background hides handles: ${statusText()}", statusText().contains("visible=false") && statusText().contains("range=2..18"))
        click("q04-foreground")
        assertTrue("foreground restores handles: ${statusText()}", statusText().contains("visible=true"))
        click("q04-cancel")
        waitStatus("active=false")
        assertTrue("cancel leaves no selection/handles: ${statusText()}", statusText().contains("handles=0") && statusText().contains("range=-..-"))
        click("q04-copy-display")
        assertEquals("EMPTY", state.lastCopy)
        click("q04-share")
        assertEquals("NONE", state.lastAction)

        // Oversized selection with a tiny inline limit: copy routes to export with the source range.
        main { state.reset(10) }
        composeRule.waitForIdle()
        main {
            state.begin(glyph(rotated[0], 2L).left + 1f, midY(glyph(rotated[0], 2L)))
            state.drag(glyph(rotated[0], 12L).right - 1f, midY(glyph(rotated[0], 12L)))
        }
        composeRule.waitForIdle()
        waitStatus("range=2..13")
        click("q04-copy-display")
        assertEquals("TEXT:甲乙丙丁👩\u200D🚀目", state.lastCopy)
        click("q04-copy-source")
        assertEquals("TOOLARGE:11:2:13", state.lastCopy)
        main { state.drag(midX(glyph(rotated[0], 12L)), rotated[0].bounds.bottom + 30f) }
        composeRule.waitForIdle()
        click("q04-commit-next")
        waitStatus("range=2..18")
        click("q04-copy-display")
        assertEquals("TOOLARGE:15:2:18", state.lastCopy)
        click("q04-share")
        assertEquals("SHARE:true:-:2:18", state.lastAction)
        click("q04-correct")
        assertEquals("CORRECTION:true:-:2:18", state.lastAction)

        println(
            "[Q04-device] ${statusText()} lastCopy=${state.lastCopy.replace("\u0001", "<U+0001>")} " +
                "lastAction=${state.lastAction} emojiWidth=${emoji.right - emoji.left} " +
                "oldStartRight=$oldStartRight newStartRight=$newStartRight",
        )
    }
}
