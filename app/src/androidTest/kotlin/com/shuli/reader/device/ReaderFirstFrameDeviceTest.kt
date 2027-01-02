package com.shuli.reader.device

import android.graphics.Paint
import android.graphics.Typeface
import android.os.ParcelFileDescriptor
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.ui.reader.FirstFrameAction
import com.shuli.reader.ui.reader.FirstFrameBook
import com.shuli.reader.ui.reader.FirstFrameCommit
import com.shuli.reader.ui.reader.FirstFrameFont
import com.shuli.reader.ui.reader.FirstFrameGeometry
import com.shuli.reader.ui.reader.FirstFrameImportStatus
import com.shuli.reader.ui.reader.FirstFramePageCounts
import com.shuli.reader.ui.reader.FirstFrameState
import com.shuli.reader.ui.reader.FirstFrameStateHolder
import com.shuli.reader.ui.reader.FirstFrameTaskRunner
import com.shuli.reader.ui.reader.FirstFrameToc
import com.shuli.reader.ui.reader.ReaderFirstFrameController
import com.shuli.reader.ui.reader.ReaderFirstFrameHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.AndroidFontMetrics
import reader.layout.ChapterTextSource
import reader.layout.InMemoryChapterSource
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.TextAlign
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * V01 on-device evidence (`firstReadableFrameBeforeTocAndCount`).
 *
 * A real Compose host is rendered on the device with the real Android Paint/Typeface font
 * metrics, the P03 page-window cache and the L04/L05 line stream. Root/font/geometry meet at a
 * three-party barrier, so sequential acquisition fails. Directory, whole-book counting,
 * write-back and next-chapter prefetch are each blocked on device-side gates; the first readable
 * page and its clickable actions must appear before any of them completes. Late directory/count
 * results must not replace the visible page or move its source anchor.
 */
@RunWith(AndroidJUnit4::class)
class ReaderFirstFrameDeviceTest {
    // MIUI blocks instrumentation-initiated ActivityScenario launches on this device
    // (startActivitySync never returns); every existing Compose device test therefore uses the
    // empty rule plus a shell launch. The debug manifest's exported ComponentActivity is the
    // host; the test mounts ReaderFirstFrameHost into it on the main thread.
    // A hard per-test timeout guarantees a stuck Compose/Idling wait fails the run instead of
    // holding the shared serial device lock forever.
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(120)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val mainThreadId: Long = Looper.getMainLooper().thread.id
    private val mainThreadName: String = Looper.getMainLooper().thread.name
    private val io: java.util.concurrent.ExecutorService = Executors.newFixedThreadPool(4, daemon("v01-device-io"))
    private val layout: java.util.concurrent.ExecutorService =
        Executors.newSingleThreadExecutor(daemon("v01-device-layout"))
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null

    @After
    fun tearDown() {
        io.shutdownNow()
        layout.shutdownNow()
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

    /** Launches the exported debug host activity through the shell, as the other UI tests do. */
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

    private fun daemon(prefix: String): ThreadFactory {
        val next = AtomicInteger()
        return ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${next.incrementAndGet()}").apply { isDaemon = true }
        }
    }

    private fun ioRunner() = FirstFrameTaskRunner { io.execute(it) }
    private fun layoutRunner() = FirstFrameTaskRunner { layout.execute(it) }

    private fun paragraphs(count: Int, unit: String = "山桥下的风从远处来，船灯照着江面。"): MutableList<String> =
        MutableList(count) { index ->
            buildString {
                append(unit)
                append("兰".repeat(index % 23))
                append("这是原创的首帧测试段落第${index}段。")
            }
        }

    private fun largeChapterSource(): InMemoryChapterSource {
        val list = paragraphs(4_000)
        list.add(0, "第一章 山桥灯火")
        val source = InMemoryChapterSource("device-big", 0, list, hasTitle = true)
        assertTrue("device chapter must be large: ${source.length}", source.length > 150_000)
        return source
    }

    private fun smallChapterSource(): InMemoryChapterSource {
        val list = paragraphs(60)
        list.add(0, "第一章 小章")
        return InMemoryChapterSource("device-small", 0, list, hasTitle = true)
    }

    /** Real Android text metrics for the device's density/font scale. */
    private fun deviceFont(): FirstFrameFont {
        val dm = context.resources.displayMetrics
        val bodyPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, dm)
        val paint = Paint().apply {
            isAntiAlias = true
            textSize = bodyPx
            typeface = Typeface.create("serif", Typeface.NORMAL)
        }
        val metrics = AndroidFontMetrics(paint)
        val contentWidth = dm.widthPixels - TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, dm)
        val body = LayoutConfig(
            fontSize = bodyPx,
            lineWidth = contentWidth,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            minLastLineGlyphs = 2,
            allowShortAsciiBreak = true,
        )
        val title = body.copy(firstLineIndentEm = 0f, align = TextAlign.START)
        return FirstFrameFont(body, title, metrics, "device-serif-${bodyPx}px")
    }

    /** Real viewport geometry derived from this device's display metrics. */
    private fun deviceGeometry(): FirstFrameGeometry {
        val dm = context.resources.displayMetrics
        val bodyPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, dm)
        val contentHeight = dm.heightPixels - TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 180f, dm)
        val page = PageMetrics(
            pageHeight = contentHeight,
            lineHeight = bodyPx * 1.6f,
            paragraphSpacing = bodyPx * 0.6f,
            titleLineHeight = bodyPx * 1.8f,
            titleSpacingAfter = bodyPx * 0.6f,
            widowOrphanControl = true,
        )
        return FirstFrameGeometry(page, "device-viewport-${dm.widthPixels}x${dm.heightPixels}")
    }

    /** Three providers must meet at this barrier; sequential acquisition times it out. */
    private class ParallelProbe(parties: Int = 3) {
        private val barrier = CyclicBarrier(parties)
        val allArrived = AtomicBoolean(true)
        val threads = CopyOnWriteArrayList<String>()

        fun arrive(role: String) {
            threads += "$role:${Thread.currentThread().name}"
            try {
                barrier.await(3, TimeUnit.SECONDS)
            } catch (_: Exception) {
                allArrived.set(false)
            }
        }
    }

    private class GatedChapterSource(
        private val delegate: ChapterTextSource,
        private val gate: CountDownLatch,
        val entered: CountDownLatch,
    ) : ChapterTextSource {
        override val chapterId: String get() = delegate.chapterId
        override val order: Int get() = delegate.order
        override val length: Int get() = delegate.length
        override val paragraphCount: Int get() = delegate.paragraphCount
        override val hasTitle: Boolean get() = delegate.hasTitle
        override fun paragraphLength(index: Int): Int = delegate.paragraphLength(index)
        override fun readParagraph(index: Int): CharSequence {
            entered.countDown()
            gate.await(30, TimeUnit.SECONDS)
            return delegate.readParagraph(index)
        }
    }

    @Test
    fun firstReadableFrameBeforeTocAndCount() {
        val big = largeChapterSource()
        val nextGate = CountDownLatch(1)
        val nextEntered = CountDownLatch(1)
        val next = GatedChapterSource(
            InMemoryChapterSource("device-after", 1, paragraphs(24)),
            nextGate,
            nextEntered,
        )
        val probe = ParallelProbe()
        val fontGate = CountDownLatch(1)
        val import = FirstFrameImportStatus(readableCodeUnits = 12_345L, confirmedTitles = 3, sealed = false)
        val holder = FirstFrameStateHolder()
        val readyEmissions = AtomicInteger()

        val afterEntered = CountDownLatch(1)
        val tocGate = CountDownLatch(1)
        val tocEntered = CountDownLatch(1)
        val tocDone = CountDownLatch(1)
        val countGate = CountDownLatch(1)
        val countEntered = CountDownLatch(1)
        val countDone = CountDownLatch(1)
        val writeGate = CountDownLatch(1)
        val writeEntered = CountDownLatch(1)
        val writeDone = CountDownLatch(1)
        val afterThread = AtomicReference<String>()
        val lateToc = FirstFrameToc(listOf("第一章 山桥灯火", "第二章 江面归舟"), complete = true)
        val lateCounts = FirstFramePageCounts(mapOf(0 to 321, 1 to 20), totalPages = 341, complete = true)
        val clicks = ConcurrentHashMap<FirstFrameAction, AtomicInteger>()
        val clickSequence = CopyOnWriteArrayList<FirstFrameAction>()
        lateinit var controller: ReaderFirstFrameController

        controller = ReaderFirstFrameController(
            loadRoot = {
                probe.arrive("root")
                FirstFrameBook(listOf(big, next), targetChapterOrder = 0, targetPageIndex = 0, sealed = true)
            },
            loadFont = {
                probe.arrive("font")
                fontGate.await(60, TimeUnit.SECONDS)
                deviceFont()
            },
            loadGeometry = {
                probe.arrive("geometry")
                deviceGeometry()
            },
            taskRunner = ioRunner(),
            layoutRunner = layoutRunner(),
            stateListener = { state ->
                if (state is FirstFrameState.Ready) readyEmissions.incrementAndGet()
                holder.listener(state)
            },
            afterFirstFrame = { commit ->
                afterThread.set(Thread.currentThread().name)
                afterEntered.countDown()
                thread(name = "v01-toc") {
                    tocEntered.countDown()
                    tocGate.await(30, TimeUnit.SECONDS)
                    controller.applyToc(lateToc)
                    tocDone.countDown()
                }
                thread(name = "v01-count") {
                    countEntered.countDown()
                    countGate.await(30, TimeUnit.SECONDS)
                    controller.applyPageCounts(lateCounts)
                    countDone.countDown()
                }
                thread(name = "v01-writeback") {
                    writeEntered.countDown()
                    writeGate.await(30, TimeUnit.SECONDS)
                    controller.applyWriteBack(true)
                    writeDone.countDown()
                }
            },
            importStatus = { import },
            mainThreadId = mainThreadId,
        )

        try {
            val activity = launchHostActivity()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity.setContent {
                    ReaderFirstFrameHost(
                        controller = controller,
                        state = holder.state,
                        onAction = { action ->
                            clicks.computeIfAbsent(action) { AtomicInteger() }.incrementAndGet()
                            clickSequence += action
                        },
                    )
                }
            }

            // 1) Loading: font is blocked after all three providers reached the barrier. The UI
            // must show real progress/identified information and must not show fake body text.
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithTag("reader-first-frame-loading").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(10_000) {
                val trace = controller.trace()
                trace.rootFinishedAtNanos != null && trace.geometryFinishedAtNanos != null
            }
            assertNull("font is still blocked", controller.trace().fontFinishedAtNanos)
            assertTrue("root/font/geometry must be acquired in parallel: ${probe.threads}", probe.allArrived.get())
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText("已识别 3 章", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "Loading must show progress",
                composeRule.onAllNodesWithText("正在载入正文…", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "Loading must never render body lines",
                composeRule.onAllNodesWithTag("reader-first-frame-body").fetchSemanticsNodes().isEmpty(),
            )
            assertEquals("no Ready frame before inputs are ready", 0, readyEmissions.get())
            assertNull("nothing may be committed while Loading", controller.trace().commit)
            assertEquals("no post-frame work before Ready", afterEntered.count, 1L)
            assertEquals("no next-chapter prefetch before Ready", nextEntered.count, 1L)

            fontGate.countDown()

            // 2) First readable frame: body + clickable actions. It must appear while TOC,
            // counting, write-back and next-chapter prefetch are all still blocked.
            composeRule.waitUntil(20_000) {
                composeRule.onAllNodesWithTag("reader-first-frame-body").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(8_000) { controller.trace().commit != null }
            assertTrue("post-frame work must start after the frame", afterEntered.await(5, TimeUnit.SECONDS))
            assertTrue("TOC job must start after the frame", tocEntered.await(5, TimeUnit.SECONDS))
            assertTrue("count job must start after the frame", countEntered.await(5, TimeUnit.SECONDS))
            assertTrue("write-back job must start after the frame", writeEntered.await(5, TimeUnit.SECONDS))
            assertTrue("next-chapter prefetch must start after the frame", nextEntered.await(5, TimeUnit.SECONDS))
            assertEquals("TOC must still be blocked", 1L, tocDone.count)
            assertEquals("count must still be blocked", 1L, countDone.count)
            assertEquals("write-back must still be blocked", 1L, writeDone.count)

            val trace = controller.trace()
            val commit = trace.commit
            assertNotNull("the host must record a drawn Ready frame", commit)
            commit as FirstFrameCommit
            assertTrue("commit must be confirmed on the main thread: ${commit.threadName}", commit.isMainThread)
            assertTrue(
                "the commit callback must be recorded after the open started",
                commit.recordedAtNanos >= trace.startedAtNanos,
            )
            assertTrue("root/font/geometry must be acquired in parallel: ${probe.threads}", probe.allArrived.get())
            assertEquals(false, trace.rootOnMainThread)
            assertEquals(false, trace.fontOnMainThread)
            assertEquals(false, trace.geometryOnMainThread)
            assertEquals(false, trace.targetOnMainThread)
            assertNotEquals(mainThreadName, trace.rootThread)
            assertNotEquals(mainThreadName, trace.fontThread)
            assertNotEquals(mainThreadName, trace.geometryThread)
            assertNotEquals(mainThreadName, trace.targetThread)
            assertFalse("prefetch is enabled only after Ready", trace.prefetchEnabledBeforeReady)
            assertNotNull("Ready was prepared off the main thread", trace.readyPreparedAtNanos)

            val preFrameTotal = trace.charsReadBeforeFrame + trace.fallbackCharsReadBeforeFrame
            assertTrue(
                "first frame read $preFrameTotal chars / chapter ${big.length} (calls ${trace.readCallsBeforeFrame})",
                preFrameTotal <= 4_000L,
            )
            assertTrue(
                "first frame must read a small prefix: ${trace.charsReadBeforeFrame} / ${big.length}",
                trace.charsReadBeforeFrame * 20 < big.length,
            )
            assertFalse("must never touch the chapter tail", trace.paragraphsReadBeforeFrame.contains(big.paragraphCount - 1))
            assertTrue(
                "pre-frame reads must stay in the chapter prefix: ${trace.paragraphsReadBeforeFrame.maxOrNull()}",
                (trace.paragraphsReadBeforeFrame.maxOrNull() ?: -1) < 100,
            )
            assertEquals("no whole-chapter scan", trace.readCallsBeforeFrame, trace.paragraphsReadBeforeFrame.size)
            assertTrue("the chapter is huge", big.length > 150_000)

            val page = controller.currentPage
            assertNotNull("first frame must expose a real page", page)
            page as com.shuli.reader.ui.reader.FirstFramePage
            assertTrue("first page must contain readable lines", page.lines.isNotEmpty())
            assertTrue("first page must show the real title: ${page.text.take(30)}", page.text.contains("第一章 山桥灯火"))
            assertTrue("first page must show real body text", page.text.contains("山桥下的风从远处来"))
            assertEquals(0, page.chapterOrder)
            assertEquals(0, page.pageIndex)
            assertEquals(0, page.sourceStart)
            assertTrue(page.sourceEnd > page.sourceStart)
            assertTrue("page text must be visible in the Compose tree",
                composeRule.onAllNodesWithText("第一章 山桥灯火", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty())

            // 3) The body and its actions are clickable in the same Ready frame while blocked.
            composeRule.onNodeWithTag("reader-first-frame-body").assertHasClickAction()
            composeRule.onNodeWithTag("reader-first-frame-action-SETTINGS").assertHasClickAction().performClick()
            composeRule.onNodeWithTag("reader-first-frame-action-TOC").assertHasClickAction().performClick()
            composeRule.onNodeWithTag("reader-first-frame-body").performClick()
            composeRule.waitUntil(5_000) { clickSequence.size >= 3 }
            assertEquals(1, clicks[FirstFrameAction.SETTINGS]?.get())
            assertEquals(1, clicks[FirstFrameAction.TOC]?.get())
            assertEquals(1, clicks[FirstFrameAction.BODY]?.get())
            assertEquals("clicks still do not unblock the background gates", 1L, tocDone.count)
            assertEquals("clicking the body is a real action", 1, clicks[FirstFrameAction.BODY]?.get())
            assertNull("no directory result before its job is released", controller.toc)
            assertNull("no page count before its job is released", controller.pageCounts)
            assertEquals("late results cannot have re-emitted Ready", 1, readyEmissions.get())

            // 4) Release all blocked jobs; their late results must not move the visible page/anchor.
            val pageBefore = controller.currentPage
            val anchorBefore = controller.currentAnchor
            tocGate.countDown()
            countGate.countDown()
            writeGate.countDown()
            nextGate.countDown()
            assertTrue("TOC job completes after release", tocDone.await(8, TimeUnit.SECONDS))
            assertTrue("count job completes after release", countDone.await(8, TimeUnit.SECONDS))
            assertTrue("write-back job completes after release", writeDone.await(8, TimeUnit.SECONDS))
            composeRule.waitUntil(8_000) { controller.trace().prefetchFinishedAtNanos != null }
            composeRule.waitForIdle()

            assertEquals("late TOC is retained separately", lateToc, controller.toc)
            assertEquals("late counts are retained separately", lateCounts, controller.pageCounts)
            assertEquals("write-back result is recorded", true, controller.writeBackResult)
            assertSame("late TOC/count must not replace the visible page", pageBefore, controller.currentPage)
            assertEquals("late TOC/count must not move the reading anchor", anchorBefore, controller.currentAnchor)
            assertEquals("late results must not re-emit Ready", 1, readyEmissions.get())
            assertEquals(1, controller.trace().lateTocApplications)
            assertEquals(1, controller.trace().latePageCountApplications)
            assertTrue("body is still displayed after late results",
                composeRule.onAllNodesWithText("第一章 山桥灯火", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty())
            assertTrue("the reading status is still displayed",
                composeRule.onAllNodesWithTag("reader-first-frame-status").fetchSemanticsNodes().isNotEmpty())
            assertNotEquals("post-frame hooks run off the main thread", mainThreadName, afterThread.get())

            // 5) The frame is genuinely interactive after late results: next page commits a later
            // source range while the late directory/count remain separate.
            composeRule.onNodeWithTag("reader-first-frame-action-NEXT_PAGE").performClick()
            composeRule.waitUntil(10_000) { controller.currentPage?.pageIndex == 1 }
            val second = controller.currentPage
            assertNotNull(second)
            second as com.shuli.reader.ui.reader.FirstFramePage
            assertTrue("second page must start at a later source offset: ${second.sourceStart}", second.sourceStart > 0)
            assertNotEquals("a real page turn moves the anchor", anchorBefore, second.anchor)
            assertTrue("second page must show real text", second.lines.isNotEmpty())
            assertTrue("second page reads stay bounded: ${second.targetCharsRead + second.fallbackCharsRead}",
                second.targetCharsRead + second.fallbackCharsRead <= 8_000L)
            assertEquals("page turn does not drop the late TOC", lateToc, controller.toc)

            // Compose's test frame clock is synthetic, so the frame callback time is used for
            // elapsed evidence (monotonic clock), while frameTimeNanos identifies the frame.
            val commitCallbackMs = (commit.recordedAtNanos - trace.startedAtNanos) / 1_000_000.0
            val preparedMs = ((trace.readyPreparedAtNanos ?: 0L) - trace.startedAtNanos) / 1_000_000.0
            val secondPageMs = (second.preparedAtNanos - trace.startedAtNanos) / 1_000_000.0
            val summary = "[V01-device] firstFrameReadyMs=$preparedMs firstFrameCommitCallbackMs=$commitCallbackMs " +
                "frameClockTimeNanos=${commit.frameTimeNanos} " +
                "preFrameReadCalls=${trace.readCallsBeforeFrame} preFrameChars=${trace.charsReadBeforeFrame} " +
                "preFrameFallback=${trace.fallbackCharsReadBeforeFrame} chapterChars=${big.length} " +
                "paragraphsRead=${trace.paragraphsReadBeforeFrame.size} maxParagraph=${trace.paragraphsReadBeforeFrame.maxOrNull()} " +
                "rootThread=${trace.rootThread} fontThread=${trace.fontThread} geometryThread=${trace.geometryThread} " +
                "targetThread=${trace.targetThread} commitThread=${commit.threadName} commitIsMain=${commit.isMainThread} " +
                "afterThread=${afterThread.get()} fontLabel=${probe.threads} secondPageStart=${second.sourceStart} " +
                "secondPageReadChars=${second.targetCharsRead + second.fallbackCharsRead} secondPageMs=$secondPageMs " +
                "readyEmissions=${readyEmissions.get()} gatesHeldBeforeRelease=true lateTocMovedPage=false"
            println(summary)
            Log.i("V01-device", summary)
        } finally {
            fontGate.countDown()
            nextGate.countDown()
            tocGate.countDown()
            countGate.countDown()
            writeGate.countDown()
        }
    }

    @Test
    fun failedFirstFrameCanRetryFromUi() {
        val chapter = smallChapterSource()
        val holder = FirstFrameStateHolder()
        val attempts = AtomicInteger()
        val readyEmissions = AtomicInteger()
        val afterCount = AtomicInteger()
        val clicks = ConcurrentHashMap<FirstFrameAction, AtomicInteger>()
        lateinit var controller: ReaderFirstFrameController

        controller = ReaderFirstFrameController(
            loadRoot = {
                if (attempts.incrementAndGet() == 1) throw IllegalStateException("模拟读取失败")
                FirstFrameBook(listOf(chapter), targetChapterOrder = 0, targetPageIndex = 0, sealed = true)
            },
            loadFont = { deviceFont() },
            loadGeometry = { deviceGeometry() },
            taskRunner = ioRunner(),
            layoutRunner = layoutRunner(),
            stateListener = { state ->
                if (state is FirstFrameState.Ready) readyEmissions.incrementAndGet()
                holder.listener(state)
            },
            afterFirstFrame = { afterCount.incrementAndGet() },
            mainThreadId = mainThreadId,
        )

        try {
            val activity = launchHostActivity()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity.setContent {
                    ReaderFirstFrameHost(
                        controller = controller,
                        state = holder.state,
                        onAction = { action ->
                            clicks.computeIfAbsent(action) { AtomicInteger() }.incrementAndGet()
                        },
                    )
                }
            }
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithTag("reader-first-frame-failed").fetchSemanticsNodes().isNotEmpty()
            }
            val failed = controller.currentState
            assertTrue("root failure must surface as Failed: $failed", failed is FirstFrameState.Failed)
            failed as FirstFrameState.Failed
            assertTrue("failure message must name the cause: ${failed.message}", failed.message.contains("模拟读取失败"))
            assertEquals("no Ready frame on failure", 0, readyEmissions.get())
            assertEquals("no background work on failure", 0, afterCount.get())
            assertTrue("no fake body on failure",
                composeRule.onAllNodesWithTag("reader-first-frame-body").fetchSemanticsNodes().isEmpty())
            assertTrue("failure screen is visible",
                composeRule.onAllNodesWithText("打开失败，可以重试", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty())

            composeRule.onNodeWithTag("reader-first-frame-action-RETRY").assertHasClickAction().performClick()
            composeRule.waitUntil(15_000) {
                composeRule.onAllNodesWithTag("reader-first-frame-body").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(8_000) { controller.trace().commit != null }
            assertEquals("retry must acquire the root a second time", 2, attempts.get())
            val page = controller.currentPage
            assertNotNull(page)
            page as com.shuli.reader.ui.reader.FirstFramePage
            assertTrue("retried frame must show real text: ${page.text.take(30)}", page.text.contains("第一章 小章"))
            composeRule.waitUntil(5_000) { afterCount.get() == 1 }
            assertEquals("background work starts only after the retried frame commits", 1, afterCount.get())
            assertEquals("only one Ready frame was emitted for the first page", 1, readyEmissions.get())
            assertNotNull("retry host committed a real frame", controller.trace().commit)

            val summary = "[V01-device] failureRetry attempts=${attempts.get()} " +
                "failureVisible=true retryReady=true readyEmissions=${readyEmissions.get()} " +
                "afterFirstFrameCalls=${afterCount.get()} preFrameChars=${controller.trace().charsReadBeforeFrame}"
            println(summary)
            Log.i("V01-device", summary)
        } finally {
            // nothing gated here
        }
    }

    @Test
    fun realEndOfBookAndEmptyBookAreDistinct() {
        var scenario by mutableIntStateOf(0)
        val holderA = FirstFrameStateHolder()
        val holderB = FirstFrameStateHolder()
        val afterA = AtomicInteger()
        val afterB = AtomicInteger()
        val readyA = AtomicInteger()
        val readyB = AtomicInteger()
        val eobA = CountDownLatch(1)
        val eobB = CountDownLatch(1)
        lateinit var sealedPastEnd: ReaderFirstFrameController
        lateinit var emptyBook: ReaderFirstFrameController

        sealedPastEnd = ReaderFirstFrameController(
            loadRoot = {
                FirstFrameBook(listOf(smallChapterSource()), targetChapterOrder = 0, targetPageIndex = 50, sealed = true)
            },
            loadFont = { deviceFont() },
            loadGeometry = { deviceGeometry() },
            taskRunner = ioRunner(),
            layoutRunner = layoutRunner(),
            stateListener = { state ->
                if (state is FirstFrameState.Ready) readyA.incrementAndGet()
                if (state is FirstFrameState.EndOfBook) eobA.countDown()
                holderA.listener(state)
            },
            afterFirstFrame = { afterA.incrementAndGet() },
            mainThreadId = mainThreadId,
        )
        emptyBook = ReaderFirstFrameController(
            loadRoot = {
                FirstFrameBook(
                    listOf(InMemoryChapterSource("device-empty", 0, emptyList(), hasTitle = false)),
                    targetChapterOrder = 0,
                    targetPageIndex = 0,
                    sealed = true,
                )
            },
            loadFont = { deviceFont() },
            loadGeometry = { deviceGeometry() },
            taskRunner = ioRunner(),
            layoutRunner = layoutRunner(),
            stateListener = { state ->
                if (state is FirstFrameState.Ready) readyB.incrementAndGet()
                if (state is FirstFrameState.EndOfBook) eobB.countDown()
                holderB.listener(state)
            },
            afterFirstFrame = { afterB.incrementAndGet() },
            mainThreadId = mainThreadId,
        )

        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.setContent {
                if (scenario == 0) {
                    ReaderFirstFrameHost(controller = sealedPastEnd, state = holderA.state)
                } else {
                    ReaderFirstFrameHost(controller = emptyBook, state = holderB.state)
                }
            }
        }

        // Scenario 1: sealed book whose target page is past the measured last page.
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("reader-first-frame-end").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("await EOB state", eobA.await(5, TimeUnit.SECONDS))
        val endA = sealedPastEnd.currentState
        assertTrue("sealed past-end must be EndOfBook: $endA", endA is FirstFrameState.EndOfBook)
        endA as FirstFrameState.EndOfBook
        assertFalse("non-empty book must not be flagged empty", endA.emptyBook)
        assertEquals(0, endA.chapterOrder)
        assertTrue("EOF copy must say the book end: ${endA.message}", endA.message.contains("末尾"))
        assertNull("EOF has no fake page", sealedPastEnd.currentPage)
        assertEquals("EOF must not emit Ready", 0, readyA.get())
        assertEquals("EOF must not start background work", 0, afterA.get())
        assertTrue("EOF screen is visible",
            composeRule.onAllNodesWithText("已经读到书尾", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("EOF does not show a body",
            composeRule.onAllNodesWithTag("reader-first-frame-body").fetchSemanticsNodes().isEmpty())

        // Scenario 2: a sealed book with no text at all is an explicit empty-book end state.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { scenario = 1 }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("reader-first-frame-end").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("await empty-book state", eobB.await(5, TimeUnit.SECONDS))
        val endB = emptyBook.currentState
        assertTrue("empty sealed book must be EndOfBook: $endB", endB is FirstFrameState.EndOfBook)
        endB as FirstFrameState.EndOfBook
        assertTrue("empty book must be flagged empty", endB.emptyBook)
        assertNull("empty book has no page", emptyBook.currentPage)
        assertEquals("empty book must not emit Ready", 0, readyB.get())
        assertEquals("empty book must not start background work", 0, afterB.get())
        assertTrue("empty-book screen is visible",
            composeRule.onAllNodesWithText("这本书没有可读正文", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty())

        val summary = "[V01-device] eof sealedPastEndEmpty=${endA.emptyBook} eofHasPage=${sealedPastEnd.currentPage != null} " +
            "emptyBookFlag=${endB.emptyBook} emptyHasPage=${emptyBook.currentPage != null} " +
            "eofReadyEmissions=${readyA.get()} emptyReadyEmissions=${readyB.get()}"
        println(summary)
        Log.i("V01-device", summary)
    }
}
