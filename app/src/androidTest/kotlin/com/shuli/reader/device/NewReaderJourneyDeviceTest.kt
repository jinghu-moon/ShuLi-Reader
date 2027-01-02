package com.shuli.reader.device

import android.graphics.Paint
import android.graphics.Typeface
import android.os.ParcelFileDescriptor
import android.util.TypedValue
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
import com.shuli.reader.data.TocFilter
import com.shuli.reader.ui.reader.NewReaderHost
import com.shuli.reader.ui.reader.NewReaderHostState
import com.shuli.reader.ui.reader.NewReaderSession
import com.shuli.reader.ui.reader.V06Chapter
import com.shuli.reader.ui.reader.V06ShelfStore
import com.shuli.reader.ui.reader.V06ViewMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.AndroidFontMetrics
import reader.layout.CrossChapterOutcome
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.TextAlign
import reader.layout.readerPaint

/**
 * V06 D evidence (`newReaderReplaysNavigationJourney`) on a real Activity + Compose host with
 * real Android font metrics: import-in-progress TOC, anchor-preserving rule/layout/view-mode
 * changes, paged and scroll navigation, cross-chapter exact back, async count fencing and
 * shelf reopen are replayed through one NewReaderSession.
 */
@RunWith(AndroidJUnit4::class)
class NewReaderJourneyDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(180)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null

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
        val n = composeRule.onNodeWithTag("v06-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    @Test
    fun newReaderReplaysNavigationJourney() {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val bodyPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, dm)
        val titlePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, dm)
        val typeface = Typeface.create("serif", Typeface.NORMAL)
        val bodyPaint = readerPaint(bodyPx, typeface)
        val titlePaint = readerPaint(titlePx, typeface)
        val metrics = AndroidFontMetrics(bodyPaint)
        val titleMetrics = AndroidFontMetrics(titlePaint)
        val lineWidth = dm.widthPixels - TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, dm)
        val body = LayoutConfig(
            fontSize = bodyPx,
            lineWidth = lineWidth,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            minLastLineGlyphs = 2,
        )
        val title = body.copy(fontSize = titlePx, firstLineIndentEm = 0f, align = TextAlign.START)
        val pageMetrics = PageMetrics(
            pageHeight = dm.heightPixels.toFloat(),
            lineHeight = bodyPx * 1.6f,
            paragraphSpacing = bodyPx * 0.6f,
            titleLineHeight = titlePx * 1.8f,
            titleSpacingAfter = titlePx * 0.5f,
        )
        val chapters = listOf(
            V06Chapter("ch-dev-a", "第一章 山桥灯火", List(40) { "江面起雾，归舟未还；山桥下的风从远处来。第一章第${it}段。" }),
            V06Chapter("ch-dev-b", "第二章 江面归舟", List(10) { "岸边灯火明灭，船影在江心摇晃。第二章第${it}段。" }),
            V06Chapter("ch-dev-c", "第三章 灯尽天明", List(6) { "天将明时，江面上只剩最后一盏灯。第三章第${it}段。" }),
        )
        val shelf = V06ShelfStore()
        val session = NewReaderSession.open(
            bookId = "v06-device-book",
            shelf = shelf,
            chapters = chapters,
            textRevision = "rev-device",
            structureRevision = "st-device-1",
            layoutKey = "layout-device-1",
            viewMode = V06ViewMode.PAGED,
            bodyConfig = body,
            titleConfig = title,
            metrics = metrics,
            titleMetrics = titleMetrics,
            pageMetrics = pageMetrics,
            importing = true,
            readyIds = setOf("ch-dev-a"),
            bookmarkedChapterId = "ch-dev-b",
        )
        val state = NewReaderHostState(
            session, shelf, chapters, "rev-device", body, title, metrics, titleMetrics, pageMetrics, "ch-dev-b",
        )
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { NewReaderHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("v06-status").fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitUntil(8_000) { statusText().contains("importing=true") }
        assertTrue("import TOC only shows ready chapters: ${statusText()}", statusText().contains("toc=1"))

        // Paged turn while importing; old count token becomes stale after a rule change.
        val beforeTurn = state.session.currentAnchorUtf16()
        composeRule.onNodeWithTag("v06-next").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentAnchorUtf16() > beforeTurn }
        val tokenBeforeRule = state.session.requestChapterCount("ch-dev-a")
        val anchorBeforeRule = state.session.currentAnchorUtf16()
        composeRule.onNodeWithTag("v06-rule").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentStructureRevision() == "st-device-2" }
        assertEquals("rule change preserves exact original anchor", anchorBeforeRule, state.session.currentAnchorUtf16())
        assertFalse("old-generation count rejected", state.session.onChapterCountArrived("ch-dev-a", tokenBeforeRule, 99))

        // Seal import: TOC gains all chapters, anchor unchanged.
        composeRule.onNodeWithTag("v06-seal").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { !state.session.isImporting() && statusText().contains("toc=3") }
        assertEquals("seal preserves anchor", anchorBeforeRule, state.session.currentAnchorUtf16())

        // Count all ready chapters: exact total becomes available only after all results arrive.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for ((i, id) in state.session.availableChapterIds().withIndex()) {
                val token = state.session.requestChapterCount(id)
                assertTrue(state.session.onChapterCountArrived(id, token, i + 1))
            }
            state.publish()
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { statusText().contains("exact=true") }
        assertTrue("total after 1+2+3=${statusText()}", statusText().contains("total=6"))

        // C07 TOC filter and jump by stable id.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.session.tocController().setFilter(TocFilter.Bookmarked)
            assertEquals(listOf("ch-dev-b"), state.session.tocController().visibleEntries().map { it.chapterId })
            assertTrue(state.session.selectToc("ch-dev-b"))
            state.publish()
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { statusText().contains("chapter=ch-dev-b") }
        assertEquals(0, state.session.currentPage()?.pageIndex)

        // Cross-chapter back from chapter B's first page waits for exact scan, then lands on
        // chapter A's exact last page without moving while pending.
        assertTrue("at ch-dev-b chapter start", state.session.currentPage()?.pageIndex == 0)
        val chBAnchor = state.session.currentAnchorUtf16()
        val pending = state.session.previousPage()
        assertTrue("cold previous chapter must wait: $pending", pending is CrossChapterOutcome.Pending)
        assertEquals("pending keeps chapter B", "ch-dev-b", state.session.currentChapterId())
        assertEquals("pending keeps anchor", chBAnchor, state.session.currentAnchorUtf16())
        val req = state.session.pendingCrossRequest()
        assertNotNull(req)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertTrue(state.session.deliverTailScan(req!!.token, 500, 2))
            state.publish()
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentChapterId() == "ch-dev-a" }
        val prev = state.session.currentPage()
        assertNotNull(prev)
        assertEquals("exact previous tail is last page of A", prev!!.pageIndex, prev.pageCount - 1)

        // Start a fresh page in chapter A, then switch to scroll at the same anchor; small
        // viewport makes page forward move.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertTrue(state.session.selectToc("ch-dev-a"))
            state.publish()
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentChapterId() == "ch-dev-a" }
        val anchorBeforeScroll = state.session.currentAnchorUtf16()
        composeRule.onNodeWithTag("v06-scroll").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentViewMode() == V06ViewMode.SCROLL }
        assertEquals("scroll switch preserves anchor", anchorBeforeScroll, state.session.currentAnchorUtf16())
        assertNotNull("scroll session active", state.session.scrollSession())
        composeRule.onNodeWithTag("v06-next").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentAnchorUtf16() > anchorBeforeScroll }
        val afterScroll = state.session.currentAnchorUtf16()
        composeRule.onNodeWithTag("v06-paged").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session.currentViewMode() == V06ViewMode.PAGED }
        assertEquals("paged switch preserves anchor", afterScroll, state.session.currentAnchorUtf16())

        // Shelf reopen restores anchor/layout/mode; old session's late result is rejected.
        val savedAnchor = state.session.currentAnchorUtf16()
        val savedLayout = state.session.currentLayoutKey()
        val savedMode = state.session.currentViewMode()
        val savedStructure = state.session.currentStructureRevision()
        val oldSession = state.session
        val lateToken = oldSession.requestChapterCount("ch-dev-a")
        composeRule.onNodeWithTag("v06-reopen").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.session !== oldSession }
        assertEquals("reopen restores anchor", savedAnchor, state.session.currentAnchorUtf16())
        assertEquals("reopen restores layout", savedLayout, state.session.currentLayoutKey())
        assertEquals("reopen restores view mode", savedMode, state.session.currentViewMode())
        assertEquals("reopen restores structure", savedStructure, state.session.currentStructureRevision())
        assertFalse("old session cannot publish late result", oldSession.onChapterCountArrived("ch-dev-a", lateToken, 77))
        val newToken = state.session.requestChapterCount("ch-dev-a")
        assertTrue("reopened session accepts its own count", state.session.onChapterCountArrived("ch-dev-a", newToken, 9))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { state.publish() }
        composeRule.waitForIdle()
        assertTrue("old session result remains rejected after reopen",
            !oldSession.onChapterCountArrived("ch-dev-a", lateToken, 78))
        composeRule.onNodeWithTag("v06-body").assertExists()
        println(
            "[V06-device] ${statusText()} savedAnchor=$savedAnchor savedLayout=$savedLayout " +
                "savedMode=$savedMode savedStructure=$savedStructure oldSessionRejected=true",
        )
    }
}
