package com.shuli.reader.ui.reader

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.ChapterTextSource
import reader.layout.GlyphMetrics
import reader.layout.InMemoryChapterSource
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.TextAlign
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

/**
 * V01 JVM/P contract (`firstReadableFrameBeforeTocAndCount`):
 *
 * - root, real font and viewport geometry are acquired in parallel; the target page is laid out
 *   only after all three are ready (a three-party barrier inside the providers would time out if
 *   they ran sequentially);
 * - the first readable page is committed while the directory, whole-book counting, next-chapter
 *   prefetch and write-back are still blocked; none of them may start before the first frame is
 *   confirmed drawn by the host;
 * - reads before the first frame come from the P03 counting source and cover only a bounded
 *   prefix of a 500k-character first chapter (never the tail, never the whole chapter);
 * - Loading carries progress/identified import facts and never exposes fake body lines; a
 *   failure can be retried; a sealed book without a target page is a real EndOfBook while an
 *   unsealed one waits for more text;
 * - a late directory/page-count result never replaces the visible page, the anchor or re-emits
 *   Ready.
 */
class ReaderFirstFrameTest {
    private val io = Executors.newFixedThreadPool(4, daemon("v01-test-io"))
    private val layout = Executors.newSingleThreadExecutor(daemon("v01-test-layout"))
    private val mainThreadId = Thread.currentThread().id
    private val mainThreadName = Thread.currentThread().name

    @After
    fun tearDown() {
        io.shutdownNow()
        layout.shutdownNow()
    }

    private fun daemon(prefix: String): ThreadFactory {
        val next = AtomicInteger()
        return ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${next.incrementAndGet()}").apply { isDaemon = true }
        }
    }

    private fun runner(executor: Executor) = FirstFrameTaskRunner { executor.execute(it) }

    private val em = 20f

    private fun metrics() = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            cp == 0x200D || cp == 0x200C || cp == 0x2060 -> 0f
            cp in 0xFE00..0xFE0F -> 0f
            cp in 0x0300..0x036F -> 0f
            cp > 0xFFFF -> em
            else -> em
        }
    }

    private fun bodyConfig() = LayoutConfig(
        fontSize = em,
        lineWidth = 20f * em,
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
        allowShortAsciiBreak = true,
    )

    private fun titleConfig() = bodyConfig().copy(firstLineIndentEm = 0f, align = TextAlign.START)

    private fun pageMetrics() = PageMetrics(
        pageHeight = 100f,
        lineHeight = 20f,
        paragraphSpacing = 4f,
        titleLineHeight = 24f,
        titleSpacingAfter = 6f,
        widowOrphanControl = true,
    )

    private fun repeated(unit: String, times: Int): String {
        val sb = StringBuilder(unit.length * times)
        repeat(times) { sb.append(unit) }
        return sb.toString()
    }

    private fun paragraphs(count: Int, unit: String = "甲乙丙丁。"): MutableList<String> =
        MutableList(count) { repeated(unit, 20) } // 100 code points per body paragraph

    private fun bigFirstChapter(): InMemoryChapterSource {
        val list = paragraphs(5000)
        list.add(0, "第一章 长卷")
        val big = InMemoryChapterSource("big", 0, list, hasTitle = true)
        assertTrue("chapter must exceed 500k chars: ${big.length}", big.length > 500_000)
        return big
    }

    private fun font() = FirstFrameFont(bodyConfig(), titleConfig(), metrics(), "v01-font")
    private fun geometry() = FirstFrameGeometry(pageMetrics(), "v01-geometry")

    /** Three providers meet at this barrier; a sequential implementation makes them time out. */
    private class ParallelProbe(parties: Int = 3) {
        private val barrier = CyclicBarrier(parties)
        val allArrived = AtomicBoolean(true)
        val rootEntered = CountDownLatch(1)
        val threads = CopyOnWriteArrayList<String>()

        fun arrive(role: String) {
            threads += "${role}:${Thread.currentThread().name}"
            if (role == "root") rootEntered.countDown()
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

    private class Recorder {
        val states = CopyOnWriteArrayList<FirstFrameState>()
        val readyEmissions = AtomicInteger()
        val failed = CountDownLatch(1)
        val listener: (FirstFrameState) -> Unit = { state ->
            states += state
            if (state is FirstFrameState.Ready) readyEmissions.incrementAndGet()
            if (state is FirstFrameState.Failed) failed.countDown()
        }
    }

    private fun awaitState(timeoutMs: Long = 10_000, predicate: (FirstFrameState) -> Boolean): FirstFrameState? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            val current = lastController?.currentState
            if (current != null && predicate(current)) return current
            Thread.sleep(5)
        }
        return lastController?.currentState?.takeIf(predicate)
    }

    private var lastController: ReaderFirstFrameController? = null

    private fun controller(
        chapters: List<ChapterTextSource>,
        targetOrder: Int = 0,
        targetPage: Int = 0,
        sealed: Boolean = true,
        probe: ParallelProbe = ParallelProbe(),
        fontGate: CountDownLatch? = null,
        rootAttempts: AtomicInteger? = null,
        importStatus: () -> FirstFrameImportStatus? = { null },
        afterFirstFrame: (FirstFrameCommit) -> Unit = {},
        recorder: Recorder = Recorder(),
    ): ReaderFirstFrameController {
        val c = ReaderFirstFrameController(
            loadRoot = {
                probe.arrive("root")
                if (rootAttempts != null && rootAttempts.incrementAndGet() == 1) {
                    throw IllegalStateException("simulated root failure")
                }
                FirstFrameBook(chapters, targetOrder, targetPage, sealed)
            },
            loadFont = {
                probe.arrive("font")
                fontGate?.await(10, TimeUnit.SECONDS)
                font()
            },
            loadGeometry = {
                probe.arrive("geometry")
                geometry()
            },
            taskRunner = runner(io),
            layoutRunner = runner(layout),
            stateListener = recorder.listener,
            afterFirstFrame = afterFirstFrame,
            importStatus = importStatus,
            mainThreadId = mainThreadId,
        )
        lastController = c
        return c
    }

    private fun awaitReady(predicate: (FirstFrameState.Ready) -> Boolean = { true }): FirstFrameState.Ready {
        val state = awaitState(12_000) { it is FirstFrameState.Ready && predicate(it) }
        assertTrue(
            "first readable frame must be Ready before TOC/count/prefetch/write-back; actual=${lastController?.currentState}",
            state is FirstFrameState.Ready && predicate(state),
        )
        return state as FirstFrameState.Ready
    }

    @Test
    fun firstReadableFrameBeforeTocAndCount() {
        val big = bigFirstChapter()
        val nextGate = CountDownLatch(1)
        val next = GatedChapterSource(InMemoryChapterSource("after", 1, paragraphs(12)), nextGate, CountDownLatch(1))

        val probe = ParallelProbe()
        val fontGate = CountDownLatch(1)
        val afterCount = AtomicInteger()
        val afterThread = AtomicReference<String>()
        val afterLatch = CountDownLatch(1)
        val import = FirstFrameImportStatus(
            readableCodeUnits = 12_345L,
            confirmedTitles = 2,
            sealed = false,
        )
        val recorder = Recorder()
        val controller = controller(
            chapters = listOf(big, next),
            probe = probe,
            fontGate = fontGate,
            importStatus = { import },
            afterFirstFrame = { commit ->
                afterCount.incrementAndGet()
                afterThread.set(Thread.currentThread().name)
                afterLatch.countDown()
            },
            recorder = recorder,
        )

        controller.start()

        // Root/font/geometry run in parallel off the caller thread; while the font is still
        // blocked, the UI state is a truthful Loading with progress and identified import facts.
        assertTrue("root provider must start asynchronously", probe.rootEntered.await(5, TimeUnit.SECONDS))
        val loading = awaitState(3_000) {
            it is FirstFrameState.Loading && it.progress.root == FirstFrameStep.DONE &&
                it.progress.geometry == FirstFrameStep.DONE && it.progress.font == FirstFrameStep.RUNNING
        }
        assertTrue("root/font/geometry must run in parallel; loading=$loading", loading is FirstFrameState.Loading)
        loading as FirstFrameState.Loading
        assertEquals("Loading carries the identified import progress", import, loading.importStatus)
        assertEquals(FirstFrameStep.PENDING, loading.progress.targetPage)
        assertTrue("Loading must not expose body text", loading !is FirstFrameState.Ready)
        assertEquals("no directory/count/write-back may start before the first frame", 0, afterCount.get())
        assertEquals("no prefetch before the first frame", 1, next.entered.count)
        assertTrue("root/font/geometry must be acquired in parallel: ${probe.threads}", probe.allArrived.get())

        fontGate.countDown()
        val ready = awaitReady()
        val page = ready.page

        // The first frame itself: real body lines, a real anchor, and clickable actions in the
        // same Ready state; still nothing after the frame has started.
        assertTrue("first page must contain readable lines", page.lines.isNotEmpty())
        assertTrue("first page text must be real source text: ${page.text.take(40)}", page.text.contains("第一章"))
        assertEquals(0, page.chapterOrder)
        assertEquals(0, page.pageIndex)
        assertEquals(0, page.sourceStart)
        assertTrue("first page must carry an end offset: ${page.sourceEnd}", page.sourceEnd > 0)
        assertTrue(ready.actions.contains(FirstFrameAction.NEXT_PAGE))
        assertTrue(ready.actions.contains(FirstFrameAction.TOC))
        assertTrue(ready.actions.contains(FirstFrameAction.SETTINGS))
        assertTrue(ready.actions.contains(FirstFrameAction.BODY))
        assertEquals("page must be laid out off the main thread", false, page.preparedOnMainThread)
        assertEquals("background work must not start before the Ready frame", 0, afterCount.get())
        assertEquals("prefetch must not start before the Ready frame", 1, next.entered.count)

        // Bounded first-frame reads on the P03 counting source: the 500k chapter's tail is never
        // touched and only a small prefix is read.
        val trace = controller.trace()
        assertNotNull(trace.rootThread)
        assertNotNull(trace.fontThread)
        assertNotNull(trace.geometryThread)
        assertNotNull(trace.targetThread)
        assertEquals("root off main", false, trace.rootOnMainThread)
        assertEquals("font off main", false, trace.fontOnMainThread)
        assertEquals("geometry off main", false, trace.geometryOnMainThread)
        assertEquals("target layout off main", false, trace.targetOnMainThread)
        assertNotEquals(mainThreadId, trace.rootThread)
        assertTrue(
            "first frame read ${trace.charsReadBeforeFrame} chars (fallback ${trace.fallbackCharsReadBeforeFrame}) / ${big.length}",
            trace.charsReadBeforeFrame + trace.fallbackCharsReadBeforeFrame <= 4_000L,
        )
        assertTrue(
            "first frame read must be a small fraction of the chapter: ${trace.charsReadBeforeFrame} / ${big.length}",
            trace.charsReadBeforeFrame * 50 < big.length,
        )
        assertEquals("first frame must not need extra fallback reads", 0L, trace.fallbackCharsReadBeforeFrame)
        assertFalse("must never read the chapter tail", trace.paragraphsReadBeforeFrame.contains(big.paragraphCount - 1))
        assertTrue(
            "only a prefix may be read: max paragraph ${trace.paragraphsReadBeforeFrame.maxOrNull()}",
            (trace.paragraphsReadBeforeFrame.maxOrNull() ?: -1) < 100,
        )
        assertEquals("read budget evidence comes from the counting source", big.length, trace.targetChapterLength)
        assertTrue("no complete-chapter scan", trace.readCallsBeforeFrame <= 16)
        assertNotNull("the ready page was prepared before the frame", trace.readyPreparedAtNanos)

        // The host confirms the ready composition was drawn; only now do prefetch, directory,
        // whole-book counting and write-back start.
        val readyEmissions = recorder.readyEmissions.get()
        controller.onFirstFrameCommitted(1_000_000_000L)
        assertTrue("post-frame work must start after the commit", afterLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, afterCount.get())
        assertNotEquals("after-first-frame hook runs off the main thread", mainThreadName, afterThread.get())
        assertTrue("next-chapter prefetch must start after the commit", next.entered.await(5, TimeUnit.SECONDS))
        assertEquals("calling commit twice is ignored", 1, afterCount.get())
        // The next chapter is deliberately blocked; the visible page must still be the same
        // complete Ready frame, and late directory/count results must not move it.
        val pageBefore = controller.currentPage
        val anchorBefore = controller.currentAnchor
        assertNotNull(pageBefore)
        assertNotNull(anchorBefore)
        assertSame("Ready must still expose the same page", page, controller.currentPage)
        val toc = FirstFrameToc(titles = listOf("第一章 长卷", "第二章 后续"), complete = true)
        val counts = FirstFramePageCounts(pagesByChapter = mapOf(0 to 4_321, 1 to 12), totalPages = 4_333, complete = true)
        controller.applyToc(toc)
        controller.applyPageCounts(counts)
        assertSame("late directory must not replace the visible page", pageBefore, controller.currentPage)
        assertEquals("late directory must not move the anchor", anchorBefore, controller.currentAnchor)
        assertEquals("late directory must not re-emit Ready", readyEmissions, recorder.readyEmissions.get())
        assertEquals("late directory is kept separately", toc, controller.toc)
        assertEquals("late page counts are kept separately", counts, controller.pageCounts)
        assertEquals(1, controller.trace().lateTocApplications)
        assertEquals(1, controller.trace().latePageCountApplications)
        assertEquals(ready.text, (controller.currentState as FirstFrameState.Ready).page.text)

        // Release the next-chapter prefetch; the controller reports completion, and flipping to
        // the next page of the long chapter still works off the same cache.
        nextGate.countDown()
        val prefetchDone = awaitState(5_000) { controller.trace().prefetchFinishedAtNanos != null }
        assertTrue("prefetch must finish after release", prefetchDone != null)
        val prefetchTrace = controller.trace()
        assertTrue("prefetch must warm pages after the frame: loads=${prefetchTrace.prefetchLoads}", prefetchTrace.prefetchLoads > 0)
        assertFalse("prefetch must never run before Ready", prefetchTrace.prefetchEnabledBeforeReady)

        controller.onFirstFrameCommitted(2_000_000_000L)
        assertEquals("first frame commit is recorded only once", 1, controller.trace().afterFirstFrameCalls)

        controller.nextPage()
        val second = awaitReady { it.page.pageIndex == 1 }
        assertTrue("second page must be a later page", second.page.sourceStart > 0)
        assertTrue("second page must carry real text", second.page.lines.isNotEmpty())
        assertNotEquals(anchorBefore, second.anchor)
        assertTrue("next page is still bounded: ${second.page.targetCharsRead + second.page.fallbackCharsRead}", second.page.targetCharsRead + second.page.fallbackCharsRead <= 4_000L)
        assertTrue(second.actions.contains(FirstFrameAction.PREVIOUS_PAGE))

        println(
            "[V01-jvm] firstFrameLines=${page.lines.size} preFrameReadCalls=${trace.readCallsBeforeFrame} " +
                "preFrameChars=${trace.charsReadBeforeFrame} chapterChars=${big.length} " +
                "prefetchLoads=${prefetchTrace.prefetchLoads} secondPageStart=${second.page.sourceStart}",
        )
    }

    @Test
    fun failedFirstFrameCanRetryWithoutStartingBackgroundWork() {
        val big = bigFirstChapter()
        val probe = ParallelProbe()
        val rootAttempts = AtomicInteger()
        val afterCount = AtomicInteger()
        val afterLatch = CountDownLatch(1)
        val recorder = Recorder()
        val controller = controller(
            chapters = listOf(big),
            probe = probe,
            rootAttempts = rootAttempts,
            afterFirstFrame = {
                afterCount.incrementAndGet()
                afterLatch.countDown()
            },
            recorder = recorder,
        )

        controller.start()
        assertTrue("failure must be reported", recorder.failed.await(8, TimeUnit.SECONDS))
        val failed = controller.currentState
        assertTrue("root failure must surface as Failed: $failed", failed is FirstFrameState.Failed)
        failed as FirstFrameState.Failed
        assertTrue("failure must be retryable", failed.retryable)
        assertTrue("failure must name the cause: ${failed.message}", failed.message.contains("simulated root failure"))
        assertEquals("no Ready frame is faked on failure", 0, recorder.readyEmissions.get())
        assertEquals("background work must not start on failure", 0, afterCount.get())
        assertTrue("failed path must keep the error", recorder.states.any { it is FirstFrameState.Failed })

        controller.retry()
        val ready = awaitReady()
        assertTrue("retry must recover real body text", ready.page.text.contains("第一章"))
        assertEquals("background work still waits for the first frame", 0, afterCount.get())
        assertTrue(probe.allArrived.get())
        assertTrue(
            "retry must still read only a bounded prefix: ${controller.trace().charsReadBeforeFrame}",
            controller.trace().charsReadBeforeFrame + controller.trace().fallbackCharsReadBeforeFrame <= 4_000L,
        )
        controller.onFirstFrameCommitted(3_000_000_000L)
        assertTrue("post-frame work starts after the retried frame", afterLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, afterCount.get())
    }

    @Test
    fun loadingFailureAndRealEndOfBookStayDistinct() {
        // 1) Loading with partial progress and identified info.
        run {
            val probe = ParallelProbe()
            val fontGate = CountDownLatch(1)
            val import = FirstFrameImportStatus(readableCodeUnits = 4_096L, confirmedTitles = 1, sealed = false)
            val recorder = Recorder()
            val controller = controller(
                chapters = listOf(bigFirstChapter()),
                probe = probe,
                fontGate = fontGate,
                importStatus = { import },
                recorder = recorder,
            )
            controller.start()
            assertTrue(probe.rootEntered.await(5, TimeUnit.SECONDS))
            val loading = awaitState(3_000) {
                it is FirstFrameState.Loading && it.progress.root == FirstFrameStep.DONE && it.progress.font == FirstFrameStep.RUNNING
            }
            assertTrue("font still loading must stay Loading: $loading", loading is FirstFrameState.Loading)
            loading as FirstFrameState.Loading
            assertEquals(import, loading.importStatus)
            assertEquals("Loading has no body page", null, controller.currentPage)
            assertTrue("Loading must be emitted before Ready", recorder.readyEmissions.get() == 0)
            fontGate.countDown()
            awaitReady()
        }

        // 2) Sealed short book, target far beyond the last page: a real EndOfBook, not Loading.
        run {
            val short = InMemoryChapterSource("short", 0, paragraphs(2))
            val afterCount = AtomicInteger()
            val recorder = Recorder()
            val controller = controller(
                chapters = listOf(short),
                targetPage = 50,
                sealed = true,
                afterFirstFrame = { afterCount.incrementAndGet() },
                recorder = recorder,
            )
            controller.start()
            val state = awaitState(8_000) { it is FirstFrameState.EndOfBook }
            assertTrue("sealed book beyond the last page must be EndOfBook: ${controller.currentState}", state is FirstFrameState.EndOfBook)
            state as FirstFrameState.EndOfBook
            assertFalse("non-empty book is not the empty book", state.emptyBook)
            assertEquals(0, state.chapterOrder)
            assertTrue("EOF message must say so: ${state.message}", state.message.contains("末尾"))
            assertNull("EOF has no fake page", controller.currentPage)
            assertEquals("EOF must not start post-frame work", 0, afterCount.get())
            assertEquals("EOF must never emit Ready", 0, recorder.readyEmissions.get())
        }

        // 3) Empty book: distinct empty-book end state.
        run {
            val empty = InMemoryChapterSource("empty", 0, emptyList())
            val recorder = Recorder()
            val controller = controller(chapters = listOf(empty), targetPage = 0, sealed = true, recorder = recorder)
            controller.start()
            val state = awaitState(8_000) { it is FirstFrameState.EndOfBook }
            assertTrue("empty sealed book must be EndOfBook: ${controller.currentState}", state is FirstFrameState.EndOfBook)
            state as FirstFrameState.EndOfBook
            assertTrue("empty book flag must be honoured", state.emptyBook)
            assertEquals("empty book has no page", null, controller.currentPage)
        }

        // 4) Unsealed book whose current prefix does not reach the target: wait, never claim EOF.
        run {
            val short = InMemoryChapterSource("growing", 0, paragraphs(2))
            val afterCount = AtomicInteger()
            val recorder = Recorder()
            val controller = controller(
                chapters = listOf(short),
                targetPage = 50,
                sealed = false,
                importStatus = { FirstFrameImportStatus(readableCodeUnits = 240L, confirmedTitles = 0, sealed = false) },
                afterFirstFrame = { afterCount.incrementAndGet() },
                recorder = recorder,
            )
            controller.start()
            val state = awaitState(8_000) { it is FirstFrameState.Loading && it.waitingForMoreText }
            assertTrue(
                "unsealed target beyond the indexed prefix must stay Loading(waiting), actual=${controller.currentState}",
                state is FirstFrameState.Loading && state.waitingForMoreText,
            )
            state as FirstFrameState.Loading
            assertEquals(0, state.importStatus?.confirmedTitles)
            assertEquals("waiting for more text must not start post-frame work", 0, afterCount.get())
            assertTrue("waiting must not fake a Ready frame", recorder.readyEmissions.get() == 0)
        }
    }
}
