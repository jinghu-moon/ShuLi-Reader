package com.shuli.reader.device

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeWithVelocity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.ui.reader.ContinuousScrollHost
import com.shuli.reader.ui.reader.ContinuousScrollHostState
import com.shuli.reader.ui.reader.ContinuousScrollSession
import com.shuli.reader.ui.reader.ScrollBook
import com.shuli.reader.ui.reader.ScrollLayoutSpec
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
import reader.layout.InMemoryChapterSource
import reader.layout.LayoutConfig
import reader.layout.TextAlign
import reader.layout.TextLineRenderer
import reader.layout.readerPaint
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * V03 on-device evidence (`scrollingWithinOneParagraphRestoresLine`).
 *
 * A real ComponentActivity + Compose LazyColumn host renders finite line groups with the real
 * Android Paint/Typeface metrics. The test scrolls a single giant paragraph for at least 20
 * screens using real touch swipes, exits and reopens at the exact line + in-line offset,
 * prepends earlier line groups (the reading anchor must not move), swipes across the
 * chapter-A → chapter-B boundary, and checks the chapter navigation entries. It records the
 * restored line, in-line offset, materialised line/group counts, whole-paragraph layout count
 * (must be 0) and elapsed time.
 */
@RunWith(AndroidJUnit4::class)
class ContinuousScrollDeviceTest {
    // MIUI blocks instrumentation-initiated ActivityScenario launches; use the exported debug
    // ComponentActivity with a shell `am start` (same pattern as the V01 host tests), an empty
    // Compose rule, a per-test hard timeout and a host-side process kill fallback.
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(180)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val mainThreadId: Long = Looper.getMainLooper().thread.id
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null

    @After
    fun tearDown() {
        hostActivity?.let { activity ->
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
        }
        hostActivity = null
        runShell("input keyevent KEYCODE_HOME")
    }

    private fun runShell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun launchHostActivity(): ComponentActivity {
        val output = runShell(
            "am start -W -f 0x10000000 -n ${context.packageName}/androidx.activity.ComponentActivity",
        )
        assertTrue(
            "shell launch of the host activity failed: $output",
            output.contains("Status: ok") || output.contains("Activity:"),
        )
        val deadline = System.nanoTime() + 10_000_000_000L
        var found: ComponentActivity? = null
        while (found == null && System.nanoTime() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>()
                    .firstOrNull { it.javaClass.name == "androidx.activity.ComponentActivity" }
            }
            if (found == null) Thread.sleep(100)
        }
        val activity = found
        assertNotNull("host activity must reach RESUMED", activity)
        hostActivity = activity
        return activity!!
    }

    private fun repeated(unit: String, codePoints: Int): String {
        val sb = StringBuilder(codePoints + 8)
        var count = 0
        while (count < codePoints) {
            var i = 0
            while (i < unit.length && count < codePoints) {
                val cp = unit.codePointAt(i)
                sb.appendCodePoint(cp)
                i += Character.charCount(cp)
                count++
            }
        }
        return sb.toString()
    }

    private fun paragraphStart(source: InMemoryChapterSource, index: Int): Int {
        var offset = 0
        for (i in 0 until index) offset += source.paragraphLength(i) + 1
        return offset
    }

    private fun chapterContentEnd(source: InMemoryChapterSource): Int {
        if (source.paragraphCount == 0) return 0
        var offset = 0
        for (i in 0 until source.paragraphCount) {
            offset += source.paragraphLength(i) + if (i < source.paragraphCount - 1) 1 else 0
        }
        return offset
    }

    private fun nodeText(tag: String): String =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private fun positionText(): String = nodeText("continuous-scroll-position")

    private fun waitForList(timeoutMs: Long = 20_000) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithTag("continuous-scroll-list").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun swipeOneScreenFraction(listTag: String = "continuous-scroll-list") {
        composeRule.onNodeWithTag(listTag).performTouchInput {
            swipeWithVelocity(
                start = Offset(centerX, top + height * 0.90f),
                end = Offset(centerX, top + height * 0.10f),
                endVelocity = 0f,
                durationMillis = 400,
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun scrollingWithinOneParagraphRestoresLine() {
        val startedAt = System.nanoTime()
        val dm = context.resources.displayMetrics
        val density = dm.density
        val bodyPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, dm)
        val titlePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, dm)
        val typeface = Typeface.create("serif", Typeface.NORMAL)
        val bodyPaint: Paint = readerPaint(bodyPx, typeface)
        val titlePaint: Paint = readerPaint(titlePx, typeface)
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
            allowShortAsciiBreak = true,
        )
        val title = body.copy(fontSize = titlePx, firstLineIndentEm = 0f, align = TextAlign.START)
        val spec = ScrollLayoutSpec(
            textRevision = "device-rev",
            structureRevision = "device-structure",
            layoutKey = "v03-device-body${bodyPx}-title${titlePx}-w${lineWidth}",
            lineHeightPx = bodyPx * 1.6f,
            titleLineHeightPx = titlePx * 1.8f,
            paragraphSpacingPx = bodyPx * 0.6f,
            titleSpacingAfterPx = titlePx * 0.5f,
        )
        val groupSize = 8
        val buffer = 1
        val giant = repeated("山桥下的风从远处来，船灯照着江面，甲乙丙丁。", 90_000)
        val chapterA = InMemoryChapterSource(
            "device-ch-a", 0,
            mutableListOf(
                "第一章 山桥灯火",
                "序：江面起雾，归舟未还，岸上的人还在等。",
                "岸边灯火明灭，风从桥下过，船影在江心摇晃。",
                "这是紧挨巨段的短段，用来验证向前插入行组。",
                giant,
                "末段：江面归舟，灯火渐远。",
            ),
            hasTitle = true,
        )
        val chapterB = InMemoryChapterSource(
            "device-ch-b", 1,
            MutableList(60) { index ->
                "归途上的灯还亮着，原创测试段落第${index}段，山桥在身后远去，江风伴着归舟慢慢靠岸。"
            }.also { it.add(0, "第二章 江面归舟") },
            hasTitle = true,
        )
        val chapterC = InMemoryChapterSource(
            "device-ch-c", 2,
            mutableListOf("第三章 灯尽天明", "天将明时，江面上只剩最后一盏灯。"),
            hasTitle = true,
        )
        val book = ScrollBook(listOf(chapterA, chapterB, chapterC), "device-rev", "device-structure")
        val session1 = ContinuousScrollSession(
            book = book,
            initialLayout = spec,
            bodyConfig = body,
            titleConfig = title,
            metrics = metrics,
            viewportHeightPx = dm.heightPixels.toFloat(),
            groupSize = groupSize,
            bufferGroups = buffer,
            startChapterOrder = 0,
            startParagraphIndex = 4,
            titleMetrics = titleMetrics,
        )
        session1.open()
        val state1 = ContinuousScrollHostState().also { it.publish(session1) }
        val state2 = ContinuousScrollHostState()
        val renderer = TextLineRenderer()
        val navActions = CopyOnWriteArrayList<String>()
        var mode by mutableIntStateOf(1)
        var session2: ContinuousScrollSession? = null

        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.setContent {
                when (mode) {
                    1 -> key(session1) {
                        ContinuousScrollHost(
                            session = session1,
                            state = state1,
                            bodyPaint = bodyPaint,
                            titlePaint = titlePaint,
                            renderer = renderer,
                            onNavigate = { navActions += it },
                        )
                    }
                    2 -> key(session2) {
                        ContinuousScrollHost(
                            session = requireNotNull(session2),
                            state = state2,
                            bodyPaint = bodyPaint,
                            titlePaint = titlePaint,
                            renderer = renderer,
                            onNavigate = { navActions += it },
                        )
                    }
                    else -> Box(Modifier.fillMaxSize().testTag("continuous-scroll-closed"))
                }
            }
        }
        waitForList()
        composeRule.waitUntil(10_000) {
            session1.anchor != null && session1.viewportHeightPx > 0f && session1.stats().materializedLines > 0
        }
        composeRule.waitForIdle()

        // 1) Open: finite groups, one paragraph read, no whole-paragraph layout.
        val viewportPx = session1.viewportHeightPx
        val linesPerScreen = (viewportPx / spec.lineHeightPx).toInt() + 2
        val groupsPerScreen = (linesPerScreen + groupSize - 1) / groupSize
        val maxWindowGroups = groupsPerScreen + 2 * buffer + 2
        val maxWindowLines = maxWindowGroups * groupSize
        val opened = requireNotNull(session1.anchor)
        assertEquals(0, opened.chapterOrder)
        assertEquals(4, opened.paragraphIndex)
        assertEquals(0, opened.lineIndex)
        assertEquals(0f, opened.intraLineOffsetPx, 0.0001f)
        val openStats = session1.stats()
        assertEquals("opening must not whole-layout the giant paragraph", 0, openStats.wholeParagraphLayouts)
        assertTrue("opened groups bounded: ${openStats.discoveredGroups}", openStats.discoveredGroups <= 40)
        assertTrue("opened materialised lines bounded: ${openStats.materializedLines} <= $maxWindowLines",
            openStats.materializedLines <= maxWindowLines)
        assertTrue("opened materialised groups bounded: ${openStats.materializedGroups} <= $maxWindowGroups",
            openStats.materializedGroups <= maxWindowGroups)
        assertEquals("only the starting paragraph was read", 1, chapterA.readCalls)
        assertEquals(setOf(4), chapterA.paragraphsRead)
        assertEquals("the host reports its real LazyColumn position", "${session1.anchorGroupIndex()}:${session1.anchorOffsetInGroupPx().roundToInt()}", positionText())

        // 2) Real touch swipes for more than 20 screens inside the one giant paragraph.
        val firstAnchor = opened
        var swipes = 0
        var maxMaterializedLines = openStats.materializedLines
        var maxMaterializedGroups = openStats.materializedGroups
        while (swipes < 26) {
            val before = requireNotNull(session1.anchor)
            swipeOneScreenFraction()
            composeRule.waitUntil(6_000) { session1.anchor != before }
            val now = requireNotNull(session1.anchor)
            assertEquals("still in the single giant paragraph after swipe $swipes", 4, now.paragraphIndex)
            assertEquals(0, now.chapterOrder)
            assertTrue("swipe $swipes advances the source line: ${before.lineIndex} -> ${now.lineIndex}",
                now.lineIndex > before.lineIndex || now.sourceStart > before.sourceStart)
            val st = session1.stats()
            assertEquals("swipe $swipes must not whole-layout the paragraph", 0, st.wholeParagraphLayouts)
            assertTrue("swipe $swipes materialised lines bounded: ${st.materializedLines} <= $maxWindowLines",
                st.materializedLines <= maxWindowLines)
            assertTrue("swipe $swipes materialised groups bounded: ${st.materializedGroups} <= $maxWindowGroups",
                st.materializedGroups <= maxWindowGroups)
            maxMaterializedLines = maxOf(maxMaterializedLines, st.materializedLines)
            maxMaterializedGroups = maxOf(maxMaterializedGroups, st.materializedGroups)
            swipes++
        }
        val saved = requireNotNull(session1.anchor)
        val scrolledPx = (saved.lineIndex - firstAnchor.lineIndex) * spec.lineHeightPx +
            (saved.intraLineOffsetPx - firstAnchor.intraLineOffsetPx)
        val screensScrolled = scrolledPx / viewportPx
        assertTrue("real swipes scrolled at least 20 screens: $screensScrolled ($swipes swipes)", screensScrolled >= 20f)
        assertTrue("scrolled deep into the paragraph: line ${saved.lineIndex}", saved.lineIndex >= 400)
        val afterScreens = session1.stats()
        assertEquals(0, afterScreens.wholeParagraphLayouts)
        assertEquals(
            "only the giant paragraph was read during scrolling (paragraphs=${chapterA.paragraphsRead}, " +
                "sessionReads=${afterScreens.readParagraphCalls})",
            1,
            chapterA.readCalls,
        )
        assertTrue("offscreen groups released glyph lines: ${afterScreens.evictions}", afterScreens.evictions > 0)
        assertTrue("discovered groups are far fewer than a whole-paragraph line array: ${afterScreens.discoveredGroups}",
            afterScreens.discoveredGroups < 200)
        assertTrue("peak materialised lines ${afterScreens.materializedLinesPeak} <= $maxWindowLines",
            afterScreens.materializedLinesPeak <= maxWindowLines)
        assertTrue("peak materialised groups ${afterScreens.materializedGroupsPeak} <= $maxWindowGroups",
            afterScreens.materializedGroupsPeak <= maxWindowGroups)
        assertTrue("the saved anchor has a real in-line offset: ${saved.intraLineOffsetPx}", saved.intraLineOffsetPx > 0f)

        // 3) Exit and reopen a fresh session with the same layout: exact line + in-line offset.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { mode = 0 }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("continuous-scroll-closed").fetchSemanticsNodes().isNotEmpty()
        }
        session1.close()
        assertEquals("closing releases materialised lines", 0, session1.stats().materializedLines)
        val reopened = session1.reopen()
        val restored = requireNotNull(reopened.anchor)
        assertEquals("reopen restores the exact first visible line", saved.lineIndex, restored.lineIndex)
        assertEquals("reopen restores the first line's source start", saved.sourceStart, restored.sourceStart)
        assertEquals("reopen restores the in-line offset", saved.intraLineOffsetPx, restored.intraLineOffsetPx, 0.0001f)
        assertEquals(saved.groupKey, restored.groupKey)
        state2.publish(reopened)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session2 = reopened
            mode = 2
        }
        waitForList()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) {
            val a = session2?.anchor
            a != null && a.lineIndex == saved.lineIndex && a.sourceStart == saved.sourceStart
        }
        val shownAfterReopen = requireNotNull(session2?.anchor)
        assertEquals(saved, shownAfterReopen)
        val reopenGroup = reopened.groups[reopened.anchorGroupIndex()]
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithTag("scroll-group-0-${reopenGroup.key.firstLineSourceStart}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("the reopened LazyColumn shows the anchor group", "${reopened.anchorGroupIndex()}:${reopened.anchorOffsetInGroupPx().roundToInt()}", positionText())
        val reopenStats = reopened.stats()
        assertEquals(0, reopenStats.wholeParagraphLayouts)
        assertTrue(reopenStats.materializedLines <= maxWindowLines)
        assertEquals("reopen read only the giant paragraph once more", 2, chapterA.readCalls)
        println(
            "[V03-device] swipeScreens=${"%.2f".format(screensScrolled)} swipes=$swipes anchorLine=${saved.lineIndex} " +
                "sourceStart=${saved.sourceStart} intra=${saved.intraLineOffsetPx} " +
                "restoredLine=${shownAfterReopen.lineIndex} restoredSource=${shownAfterReopen.sourceStart} " +
                "restoredIntra=${shownAfterReopen.intraLineOffsetPx} viewportPx=${"%.1f".format(viewportPx)} " +
                "maxMaterializedLines=$maxMaterializedLines maxMaterializedGroups=$maxMaterializedGroups " +
                "peakLines=${afterScreens.materializedLinesPeak} peakGroups=${afterScreens.materializedGroupsPeak} " +
                "discoveredGroups=${afterScreens.discoveredGroups} evictions=${afterScreens.evictions} " +
                "wholeParagraphLayouts=${afterScreens.wholeParagraphLayouts} reopenHostVisible=true",
        )

        // 4) Prepend earlier line groups through the host action: the anchor and the screen stay.
        val beforePrepend = requireNotNull(session2?.anchor)
        val groupsBefore = reopened.groups.size
        val indexBefore = reopened.anchorGroupIndex()
        val visibleBefore = reopened.visibleLines()
        composeRule.onNodeWithTag("continuous-scroll-prepend").performClick()
        composeRule.waitForIdle()
        val afterPrepend = requireNotNull(session2?.anchor)
        assertEquals("prepending earlier groups must not move the reading anchor", beforePrepend, afterPrepend)
        val added = reopened.groups.size - groupsBefore
        assertTrue("the host inserted earlier line groups: $added", added > 0)
        assertEquals("the anchor's list index shifts by the inserted groups", indexBefore + added, reopened.anchorGroupIndex())
        val visibleAfter = reopened.visibleLines()
        assertEquals(
            "the same source lines stay visible after prepend",
            visibleBefore.map { Triple(it.chapterOrder, it.lineIndex, it.sourceStart) },
            visibleAfter.map { Triple(it.chapterOrder, it.lineIndex, it.sourceStart) },
        )
        assertTrue("the prepended group is earlier content: paragraph ${visibleBefore.first().paragraphIndex}",
            visibleAfter.first().paragraphIndex == 4)
        assertEquals("the prepended paragraph was read and inserted before the giant one",
            setOf(3, 4), chapterA.paragraphsRead.take(2).toSet())
        assertEquals("the LazyColumn stays on the anchor group after prepend",
            "${reopened.anchorGroupIndex()}:${reopened.anchorOffsetInGroupPx().roundToInt()}", positionText())
        val afterPrependStats = reopened.stats()
        assertEquals(0, afterPrependStats.wholeParagraphLayouts)
        assertTrue(afterPrependStats.materializedLines <= maxWindowLines)
        assertTrue("prepend actions are counted: ${afterPrependStats.prepends}", afterPrependStats.prepends >= 1)
        println(
            "[V03-device] prepend addedGroups=$added anchorUnmoved=true anchorIndex=$indexBefore->${reopened.anchorGroupIndex()} " +
                "anchorLine=${afterPrepend.lineIndex} sourceStart=${afterPrepend.sourceStart} intra=${afterPrepend.intraLineOffsetPx} " +
                "position=${positionText()}",
        )

        // 5) Swipe across the chapter-A tail into chapter B without a jump; the groups splice.
        val tailStart = paragraphStart(chapterA, 5)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            reopened.jumpToSource(0, tailStart)
            state2.publish(reopened)
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(10_000) {
            val a = reopened.anchor
            a != null && a.chapterOrder == 0 && a.paragraphIndex == 5
        }
        var crossedBySwipe = false
        for (i in 0 until 10) {
            if (reopened.anchor?.chapterOrder == 1) {
                crossedBySwipe = true
                break
            }
            val before = reopened.anchor
            swipeOneScreenFraction()
            composeRule.waitUntil(6_000) { reopened.anchor != before }
        }
        crossedBySwipe = crossedBySwipe || reopened.anchor?.chapterOrder == 1
        assertTrue("real swipes carried the viewport from chapter A into chapter B", crossedBySwipe)
        assertEquals("device-ch-b", requireNotNull(reopened.anchor).chapterId)
        val groupsCross = reopened.groups
        val firstB = groupsCross.indexOfFirst { it.key.chapterOrder == 1 }
        assertTrue("chapter B groups were appended after chapter A", firstB > 0)
        assertEquals("chapter B directly follows chapter A", 0, groupsCross[firstB - 1].key.chapterOrder)
        assertEquals("chapter A's last group ends at chapter A's content end",
            chapterContentEnd(chapterA), groupsCross[firstB - 1].sourceEnd)
        assertEquals("chapter B's first group starts at its chapter source 0", 0, groupsCross[firstB].sourceStart)
        assertTrue("chapter B's first group is its title", groupsCross[firstB].key.isTitle)

        // Bring the viewport to a position that spans the boundary and let the host render it.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var guard = 0
            while (reopened.anchor?.chapterOrder == 1 && guard++ < 40) {
                reopened.scrollByPx(-(reopened.viewportHeightPx * 0.5f))
            }
            guard = 0
            while (guard++ < 120) {
                val vis = reopened.visibleLines()
                val spans = vis.any { it.chapterOrder == 0 } && vis.any { it.chapterOrder == 1 }
                if (spans) break
                reopened.scrollByPx(6f)
            }
            state2.publish(reopened)
        }
        composeRule.waitForIdle()
        val spanning = reopened.visibleLines()
        assertTrue("one viewport shows chapter A's tail and chapter B's head together",
            spanning.any { it.chapterOrder == 0 } && spanning.any { it.chapterOrder == 1 })
        val lastA = spanning.last { it.chapterOrder == 0 }
        val firstLineB = spanning.first { it.chapterOrder == 1 }
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithTag("scroll-group-0-${lastA.groupKey.firstLineSourceStart}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithTag("scroll-group-1-${firstLineB.groupKey.firstLineSourceStart}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("chapter B's title line is in the spanning viewport", firstLineB.isTitle)
        assertTrue("chapter B's title starts at source 0", firstLineB.sourceStart == 0)
        assertEquals(0, reopened.stats().wholeParagraphLayouts)
        println(
            "[V03-device] crossChapter swipedIntoB=$crossedBySwipe firstBGroup=$firstB " +
                "prevSourceEnd=${groupsCross[firstB - 1].sourceEnd} nextSourceStart=${groupsCross[firstB].sourceStart} " +
                "spanningLines=${spanning.size} spansA=${lastA.lineIndex} spansB=${firstLineB.lineIndex} " +
                "titleShown=${firstLineB.isTitle} hostRenderedBoth=true",
        )

        // 6) Chapter navigation entries stay: prev / next / TOC / header-footer.
        // The spanning viewport's top may still belong to chapter A, so position at chapter B's
        // head first; "previous chapter" is only defined from a later chapter.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            reopened.jumpToSource(1, 0)
            state2.publish(reopened)
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { reopened.anchor?.chapterOrder == 1 }
        composeRule.onNodeWithTag("continuous-scroll-prev").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) {
            val a = reopened.anchor
            a != null && a.chapterOrder == 0 && a.paragraphIndex == 0 && a.lineIndex == 0
        }
        val chapterAHead = requireNotNull(reopened.anchor)
        assertEquals(0, chapterAHead.sourceStart)
        composeRule.onNodeWithTag("continuous-scroll-next").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) {
            val a = reopened.anchor
            a != null && a.chapterOrder == 1 && a.paragraphIndex == 0
        }
        assertTrue("chapter navigation lands on chapter B's title", reopened.visibleLines().first().isTitle)
        composeRule.onNodeWithTag("continuous-scroll-toc").performClick()
        composeRule.onNodeWithTag("continuous-scroll-chrome").performClick()
        composeRule.waitForIdle()
        assertTrue("TOC entry is wired: $navActions", navActions.contains("TOC"))
        assertTrue("header/footer entry is wired: $navActions", navActions.contains("CHROME"))
        assertTrue(navActions.contains("PREVIOUS_CHAPTER"))
        assertTrue(navActions.contains("NEXT_CHAPTER"))
        assertTrue("nav row is rendered", composeRule.onAllNodesWithTag("continuous-scroll-nav").fetchSemanticsNodes().isNotEmpty())
        println("[V03-device] navigation actions=$navActions chapterAHeadSource=${chapterAHead.sourceStart}")

        // 7) Real Android font metrics bounds on a single 500k-code-point paragraph.
        val giant500k = repeated("甲，乙。丙；丁！山桥下的风从远处来，船灯照着江面。", 500_000)
        assertEquals(500_000, giant500k.length)
        val hugeSource = InMemoryChapterSource("device-huge", 0, mutableListOf(giant500k), hasTitle = false)
        val hugeBook = ScrollBook(listOf(hugeSource), "device-rev", "device-structure")
        val hugeStarted = System.nanoTime()
        val huge = ContinuousScrollSession(
            book = hugeBook,
            initialLayout = spec,
            bodyConfig = body,
            titleConfig = title,
            metrics = metrics,
            viewportHeightPx = viewportPx,
            groupSize = groupSize,
            bufferGroups = buffer,
            startChapterOrder = 0,
            startParagraphIndex = 0,
            titleMetrics = titleMetrics,
        )
        huge.open()
        assertEquals(0, huge.stats().wholeParagraphLayouts)
        assertEquals(1, hugeSource.readCalls)
        assertEquals(500_000L, hugeSource.charsRead)
        assertTrue("500k open materialised lines bounded: ${huge.stats().materializedLines} <= $maxWindowLines",
            huge.stats().materializedLines <= maxWindowLines)
        assertTrue("500k open discovers only a prefix: ${huge.stats().discoveredGroups} groups", huge.stats().discoveredGroups <= 40)
        var hugeScrolled = 0
        for (i in 0 until 2) {
            assertTrue(huge.scrollByPx(viewportPx * 0.98f))
            val st = huge.stats()
            assertEquals(0, st.wholeParagraphLayouts)
            assertEquals(1, st.readParagraphCalls)
            assertEquals(500_000L, st.charsRead)
            assertEquals("500k retains only the single active paragraph text", 500_000, st.retainedTextChars)
            assertTrue("500k materialised lines bounded at screen $i: ${st.materializedLines} <= $maxWindowLines",
                st.materializedLines <= maxWindowLines)
            assertTrue("500k materialised groups bounded at screen $i: ${st.materializedGroups} <= $maxWindowGroups",
                st.materializedGroups <= maxWindowGroups)
            hugeScrolled = st.materializedLines
        }
        val hugeMs = (System.nanoTime() - hugeStarted) / 1_000_000.0
        val hugeAnchor = requireNotNull(huge.anchor)
        assertTrue("500k scroll stays inside its only paragraph and advances: line ${hugeAnchor.lineIndex}", hugeAnchor.lineIndex >= 20)
        println(
            "[V03-device] huge500k anchorLine=${hugeAnchor.lineIndex} sourceStart=${hugeAnchor.sourceStart} " +
                "materializedLines=$hugeScrolled discoveredGroups=${huge.stats().discoveredGroups} " +
                "readCalls=${huge.stats().readParagraphCalls} charsRead=${huge.stats().charsRead} " +
                "retainedTextChars=${huge.stats().retainedTextChars} wholeParagraphLayouts=${huge.stats().wholeParagraphLayouts} " +
                "peakLines=${huge.stats().materializedLinesPeak} elapsedMs=${"%.1f".format(hugeMs)}",
        )

        val totalMs = (System.nanoTime() - startedAt) / 1_000_000.0
        val summary = "[V03-device] done scrolledScreens=${"%.2f".format(screensScrolled)} " +
            "restoredLine=${shownAfterReopen.lineIndex} restoredSource=${shownAfterReopen.sourceStart} " +
            "restoredIntra=${shownAfterReopen.intraLineOffsetPx} materializedLines=$maxMaterializedLines " +
            "materializedGroups=$maxMaterializedGroups wholeParagraphLayouts=${afterScreens.wholeParagraphLayouts} " +
            "totalMs=${"%.1f".format(totalMs)} mainThreadId=$mainThreadId"
        println(summary)
        Log.i("V03-device", summary)
    }

}
