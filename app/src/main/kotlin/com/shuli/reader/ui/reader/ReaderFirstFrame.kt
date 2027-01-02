package com.shuli.reader.ui.reader

import reader.layout.ChapterTextSource
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.PageWindowCache

/**
 * V01 first interactive frame session controller.
 *
 * Opening order (03 §4.1):
 *  1. the book root/chapter sources, the real font metrics and the viewport geometry are
 *     acquired in parallel by three independent tasks ([taskRunner], which must be able to run
 *     three tasks concurrently);
 *  2. only when all three are ready is the single target page laid out on the serialized
 *     [layoutRunner], using the P03 [PageWindowCache] with prefetch disabled;
 *  3. the ready frame carries real display lines, a source anchor and clickable actions;
 *  4. after the host confirms the frame was drawn ([onFirstFrameCommitted]) the controller
 *     enables P03 prefetch and starts [afterFirstFrame] (directory, whole-book counting,
 *     next-chapter preparation, write-back). None of that runs before the commit.
 *
 * All cache access happens on [layoutRunner]; the controller never reads or lays out a chapter
 * on the caller/main thread. [stateListener] is invoked synchronously from whichever worker
 * changed the state, so a UI host must marshal it to the main thread. A late directory or
 * page-count result ([applyToc]/[applyPageCounts]) is stored separately and never replaces the
 * visible page, the anchor or re-emits Ready.
 */
class FirstFrameBook(
    val chapters: List<ChapterTextSource>,
    val targetChapterOrder: Int,
    val targetPageIndex: Int,
    val sealed: Boolean,
)

class FirstFrameFont(
    val bodyConfig: LayoutConfig,
    val titleConfig: LayoutConfig,
    val metrics: GlyphMetrics,
    val label: String = "font",
)

class FirstFrameGeometry(
    val pageMetrics: PageMetrics,
    val label: String = "geometry",
)

/** Runs one unit of first-frame work. The controller never assumes which thread executes it. */
fun interface FirstFrameTaskRunner {
    fun execute(task: () -> Unit)
}

enum class FirstFrameStep { PENDING, RUNNING, DONE, FAILED }

enum class FirstFrameLoadStep { ROOT, FONT, GEOMETRY, TARGET_PAGE }

data class FirstFrameLoadProgress(
    val root: FirstFrameStep = FirstFrameStep.PENDING,
    val font: FirstFrameStep = FirstFrameStep.PENDING,
    val geometry: FirstFrameStep = FirstFrameStep.PENDING,
    val targetPage: FirstFrameStep = FirstFrameStep.PENDING,
) {
    val inputsReady: Boolean
        get() = root == FirstFrameStep.DONE && font == FirstFrameStep.DONE && geometry == FirstFrameStep.DONE

    val completedSteps: Int
        get() = listOf(root, font, geometry, targetPage).count { it == FirstFrameStep.DONE }

    val totalSteps: Int get() = 4

    fun with(step: FirstFrameLoadStep, value: FirstFrameStep): FirstFrameLoadProgress = when (step) {
        FirstFrameLoadStep.ROOT -> copy(root = value)
        FirstFrameLoadStep.FONT -> copy(font = value)
        FirstFrameLoadStep.GEOMETRY -> copy(geometry = value)
        FirstFrameLoadStep.TARGET_PAGE -> copy(targetPage = value)
    }

    fun step(step: FirstFrameLoadStep): FirstFrameStep = when (step) {
        FirstFrameLoadStep.ROOT -> root
        FirstFrameLoadStep.FONT -> font
        FirstFrameLoadStep.GEOMETRY -> geometry
        FirstFrameLoadStep.TARGET_PAGE -> targetPage
    }
}

/** Known prefix state published by the progressive import (I05) while the reader opens. */
data class FirstFrameImportStatus(
    val readableCodeUnits: Long,
    val confirmedTitles: Int,
    val sealed: Boolean,
    val failure: String? = null,
)

data class FirstFrameLine(
    val text: String,
    val isTitle: Boolean,
    val y: Float,
)

data class FirstFrameAnchor(
    val chapterOrder: Int,
    val chapterId: String,
    val pageIndex: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
)

data class FirstFramePage(
    val chapterOrder: Int,
    val chapterId: String,
    val pageIndex: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
    val lines: List<FirstFrameLine>,
    val preparedOnThread: String,
    val preparedOnMainThread: Boolean,
    val preparedAtNanos: Long,
    /** Counted cache reads used for this page (P03 source counters). */
    val targetReadCalls: Int,
    val targetCharsRead: Long,
    /** Extra display-text reads when a cached window no longer held its paragraph strings. */
    val fallbackCharsRead: Long,
    val targetChapterLength: Int,
) {
    val anchor: FirstFrameAnchor
        get() = FirstFrameAnchor(chapterOrder, chapterId, pageIndex, sourceStart, sourceEnd)

    val text: String get() = lines.joinToString("\n") { it.text }
}

enum class FirstFrameAction(val label: String) {
    BODY("正文"),
    PREVIOUS_PAGE("上一页"),
    NEXT_PAGE("下一页"),
    TOC("目录"),
    SETTINGS("设置"),
    RETRY("重试"),
}

sealed interface FirstFrameState {
    data class Loading(
        val progress: FirstFrameLoadProgress = FirstFrameLoadProgress(),
        val importStatus: FirstFrameImportStatus? = null,
        /** True when an unsealed book has no text at the target yet: wait, never claim EOF. */
        val waitingForMoreText: Boolean = false,
        val message: String? = null,
    ) : FirstFrameState

    data class Failed(
        val message: String,
        val progress: FirstFrameLoadProgress = FirstFrameLoadProgress(),
        val detail: String? = null,
        val retryable: Boolean = true,
    ) : FirstFrameState

    data class Ready(
        val page: FirstFramePage,
        val actions: List<FirstFrameAction>,
    ) : FirstFrameState {
        val anchor: FirstFrameAnchor get() = page.anchor
        val text: String get() = page.text
    }

    data class EndOfBook(
        val emptyBook: Boolean,
        val chapterOrder: Int?,
        val lastAnchor: FirstFrameAnchor?,
        val message: String,
    ) : FirstFrameState
}

/** Late directory result. Applying it never touches the visible page or the reading anchor. */
data class FirstFrameToc(
    val titles: List<String>,
    val complete: Boolean,
)

/** Late page-count result. Applying it never touches the visible page or the reading anchor. */
data class FirstFramePageCounts(
    val pagesByChapter: Map<Int, Int>,
    val totalPages: Int?,
    val complete: Boolean,
)

/** Recorded when the host confirms the ready composition was actually drawn. */
data class FirstFrameCommit(
    val frameTimeNanos: Long,
    val recordedAtNanos: Long,
    val threadName: String,
    val isMainThread: Boolean,
    val readyPreparedAtNanos: Long?,
)

/** Read/thread/timing audit of the first-frame path. */
data class FirstFrameTrace(
    val startedAtNanos: Long = 0L,
    val rootThread: String? = null,
    val fontThread: String? = null,
    val geometryThread: String? = null,
    val targetThread: String? = null,
    val rootOnMainThread: Boolean? = null,
    val fontOnMainThread: Boolean? = null,
    val geometryOnMainThread: Boolean? = null,
    val targetOnMainThread: Boolean? = null,
    val rootFinishedAtNanos: Long? = null,
    val fontFinishedAtNanos: Long? = null,
    val geometryFinishedAtNanos: Long? = null,
    val inputsReadyAtNanos: Long? = null,
    val targetRequestedAtNanos: Long? = null,
    val readyPreparedAtNanos: Long? = null,
    val commit: FirstFrameCommit? = null,
    val prefetchStartedAtNanos: Long? = null,
    val prefetchFinishedAtNanos: Long? = null,
    val prefetchEnabledBeforeReady: Boolean = false,
    val prefetchLoads: Int = 0,
    val afterFirstFrameStartedAtNanos: Long? = null,
    val afterFirstFrameCalls: Int = 0,
    val readCallsBeforeFrame: Int = 0,
    val charsReadBeforeFrame: Long = 0L,
    val fallbackCharsReadBeforeFrame: Long = 0L,
    val paragraphsReadBeforeFrame: List<Int> = emptyList(),
    val targetChapterLength: Int = 0,
    val tocAppliedAtNanos: Long? = null,
    val pageCountsAppliedAtNanos: Long? = null,
    val writeBackAppliedAtNanos: Long? = null,
    val lateTocApplications: Int = 0,
    val latePageCountApplications: Int = 0,
)

class ReaderFirstFrameController(
    private val loadRoot: () -> FirstFrameBook,
    private val loadFont: () -> FirstFrameFont,
    private val loadGeometry: () -> FirstFrameGeometry,
    private val taskRunner: FirstFrameTaskRunner,
    private val layoutRunner: FirstFrameTaskRunner,
    private val stateListener: (FirstFrameState) -> Unit,
    private val afterFirstFrame: (FirstFrameCommit) -> Unit = {},
    private val byteBudget: Int = PageWindowCache.DEFAULT_BYTE_BUDGET,
    private val prefetchRadius: Int = 2,
    private val importStatus: () -> FirstFrameImportStatus? = { null },
    private val clockNanos: () -> Long = { System.nanoTime() },
    private val mainThreadId: Long = Thread.currentThread().id,
) {
    private class StaleAttempt : RuntimeException("stale first-frame attempt")
    private class TargetInputs(
        val book: FirstFrameBook,
        val font: FirstFrameFont,
        val geometry: FirstFrameGeometry,
        val generation: Long,
    )

    private val lock = Any()
    private var stateValue: FirstFrameState = FirstFrameState.Loading(
        importStatus = importStatus(),
        message = "正在准备阅读…",
    )
    private var progress = FirstFrameLoadProgress()
    private var started = false
    private var generation = 0L
    private var book: FirstFrameBook? = null
    private var font: FirstFrameFont? = null
    private var geometry: FirstFrameGeometry? = null
    private var cache: PageWindowCache? = null
    private var recorders: Map<Int, RecordingChapterSource> = emptyMap()
    private var waitingForMoreText = false
    private var lastImportStatus: FirstFrameImportStatus? = importStatus()
    private var commit: FirstFrameCommit? = null
    private var pageTransitionInFlight = false
    private var tocValue: FirstFrameToc? = null
    private var pageCountsValue: FirstFramePageCounts? = null
    private var writeBackValue: Boolean? = null
    private var traceValue = FirstFrameTrace(startedAtNanos = 0L)

    val currentState: FirstFrameState get() = synchronized(lock) { stateValue }
    val currentPage: FirstFramePage? get() = (currentState as? FirstFrameState.Ready)?.page
    val currentAnchor: FirstFrameAnchor? get() = currentPage?.anchor
    val toc: FirstFrameToc? get() = synchronized(lock) { tocValue }
    val pageCounts: FirstFramePageCounts? get() = synchronized(lock) { pageCountsValue }
    val writeBackResult: Boolean? get() = synchronized(lock) { writeBackValue }

    fun trace(): FirstFrameTrace = synchronized(lock) { traceValue }

    /** Starts opening once. All work is dispatched to the injected workers; this returns fast. */
    fun start() {
        val gen: Long
        synchronized(lock) {
            if (started) return
            started = true
            gen = resetAttemptLocked()
        }
        launchInputs(gen)
    }

    /** Re-runs root/font/geometry/page acquisition after a Failed frame. */
    fun retry() {
        val gen: Long
        synchronized(lock) {
            started = true
            gen = resetAttemptLocked()
        }
        launchInputs(gen)
    }

    /** Keeps a Loading frame's identified import facts current without touching a Ready frame. */
    fun updateImportStatus(status: FirstFrameImportStatus?) {
        var relaunch: Long = -1L
        synchronized(lock) {
            val previous = lastImportStatus
            lastImportStatus = status
            when (val current = stateValue) {
                is FirstFrameState.Loading -> {
                    stateValue = current.copy(importStatus = status)
                    stateListener(stateValue)
                    if (current.waitingForMoreText) {
                        val grew = status != null && previous != null &&
                            status.readableCodeUnits > previous.readableCodeUnits
                        if (grew || status?.sealed == true) {
                            cache = null
                            recorders = emptyMap()
                            waitingForMoreText = false
                            progress = progress.copy(targetPage = FirstFrameStep.RUNNING)
                            stateValue = FirstFrameState.Loading(
                                progress = progress,
                                importStatus = status,
                                waitingForMoreText = false,
                                message = "正在读取新到达的正文…",
                            )
                            stateListener(stateValue)
                            relaunch = generation
                        }
                    }
                }
                // A late import/directory update must never replace the visible frame or anchor.
                is FirstFrameState.Ready -> Unit
                else -> Unit
            }
        }
        if (relaunch >= 0L) launchTargetLoad(relaunch)
    }

    /**
     * The host calls this only after the Ready composition was committed and drawn. It records
     * the first-frame commit, enables P03 prefetch and starts [afterFirstFrame] off the main
     * thread. Repeated calls are ignored.
     */
    fun onFirstFrameCommitted(frameTimeNanos: Long) {
        var recorded: FirstFrameCommit? = null
        var gen = 0L
        synchronized(lock) {
            if (commit != null) return
            if (stateValue !is FirstFrameState.Ready) return
            val now = clockNanos()
            val thread = Thread.currentThread()
            val value = FirstFrameCommit(
                frameTimeNanos = frameTimeNanos,
                recordedAtNanos = now,
                threadName = thread.name,
                isMainThread = thread.id == mainThreadId,
                readyPreparedAtNanos = traceValue.readyPreparedAtNanos,
            )
            commit = value
            recorded = value
            gen = generation
            traceValue = traceValue.copy(commit = value)
        }
        val value = recorded ?: return
        val attempt = gen
        layoutRunner.execute { runPrefetch(attempt) }
        taskRunner.execute {
            synchronized(lock) {
                if (attempt != generation) return@execute
                traceValue = traceValue.copy(
                    afterFirstFrameStartedAtNanos = clockNanos(),
                    afterFirstFrameCalls = traceValue.afterFirstFrameCalls + 1,
                )
            }
            try {
                afterFirstFrame(value)
            } catch (_: Throwable) {
                // A directory/count/write-back failure must never disturb the readable frame.
            }
        }
    }

    /** Stores a late directory result without touching the visible page/anchor. */
    fun applyToc(toc: FirstFrameToc) {
        synchronized(lock) {
            tocValue = toc
            traceValue = traceValue.copy(
                tocAppliedAtNanos = clockNanos(),
                lateTocApplications = traceValue.lateTocApplications + 1,
            )
        }
    }

    /** Stores a late whole-book page count without touching the visible page/anchor. */
    fun applyPageCounts(counts: FirstFramePageCounts) {
        synchronized(lock) {
            pageCountsValue = counts
            traceValue = traceValue.copy(
                pageCountsAppliedAtNanos = clockNanos(),
                latePageCountApplications = traceValue.latePageCountApplications + 1,
            )
        }
    }

    fun applyWriteBack(ok: Boolean) {
        synchronized(lock) {
            writeBackValue = ok
            traceValue = traceValue.copy(writeBackAppliedAtNanos = clockNanos())
        }
    }

    /** Same-chapter next page. Cross-chapter navigation belongs to the full reader session. */
    fun nextPage() = turnPage(1)

    /** Same-chapter previous page. */
    fun previousPage() = turnPage(-1)

    // ---------------------------------------------------------------------------------------
    // Attempt lifecycle
    // ---------------------------------------------------------------------------------------

    private fun resetAttemptLocked(): Long {
        generation += 1
        val gen = generation
        book = null
        font = null
        geometry = null
        cache = null
        recorders = emptyMap()
        waitingForMoreText = false
        commit = null
        tocValue = null
        pageCountsValue = null
        writeBackValue = null
        pageTransitionInFlight = false
        progress = FirstFrameLoadProgress(
            root = FirstFrameStep.RUNNING,
            font = FirstFrameStep.RUNNING,
            geometry = FirstFrameStep.RUNNING,
            targetPage = FirstFrameStep.PENDING,
        )
        lastImportStatus = importStatus()
        traceValue = FirstFrameTrace(startedAtNanos = clockNanos())
        stateValue = FirstFrameState.Loading(
            progress = progress,
            importStatus = lastImportStatus,
            waitingForMoreText = false,
            message = "正在并行准备根、字体与尺寸…",
        )
        stateListener(stateValue)
        return gen
    }

    private fun launchInputs(gen: Long) {
        // Three independent worker tasks: a runner with fewer than three threads cannot satisfy
        // the parallel acquisition contract.
        taskRunner.execute { runInput(gen, FirstFrameLoadStep.ROOT) { loadRoot() } }
        taskRunner.execute { runInput(gen, FirstFrameLoadStep.FONT) { loadFont() } }
        taskRunner.execute { runInput(gen, FirstFrameLoadStep.GEOMETRY) { loadGeometry() } }
    }

    private fun runInput(gen: Long, step: FirstFrameLoadStep, block: () -> Any) {
        try {
            onInputReady(gen, step, block())
        } catch (t: Throwable) {
            onInputFailed(gen, step, t)
        }
    }

    private fun onInputReady(gen: Long, step: FirstFrameLoadStep, value: Any) {
        var launchTarget = false
        synchronized(lock) {
            if (gen != generation) return
            val now = clockNanos()
            val thread = Thread.currentThread()
            traceValue = when (step) {
                FirstFrameLoadStep.ROOT -> traceValue.copy(
                    rootThread = thread.name,
                    rootOnMainThread = thread.id == mainThreadId,
                    rootFinishedAtNanos = now,
                )
                FirstFrameLoadStep.FONT -> traceValue.copy(
                    fontThread = thread.name,
                    fontOnMainThread = thread.id == mainThreadId,
                    fontFinishedAtNanos = now,
                )
                FirstFrameLoadStep.GEOMETRY -> traceValue.copy(
                    geometryThread = thread.name,
                    geometryOnMainThread = thread.id == mainThreadId,
                    geometryFinishedAtNanos = now,
                )
                FirstFrameLoadStep.TARGET_PAGE -> traceValue
            }
            when (step) {
                FirstFrameLoadStep.ROOT -> book = value as FirstFrameBook
                FirstFrameLoadStep.FONT -> font = value as FirstFrameFont
                FirstFrameLoadStep.GEOMETRY -> geometry = value as FirstFrameGeometry
                FirstFrameLoadStep.TARGET_PAGE -> Unit
            }
            progress = progress.with(step, FirstFrameStep.DONE)
            val failed = progress.root == FirstFrameStep.FAILED ||
                progress.font == FirstFrameStep.FAILED ||
                progress.geometry == FirstFrameStep.FAILED
            if (failed) {
                // A failed input keeps the frame Failed even when the other inputs finish later.
                val current = stateValue as? FirstFrameState.Failed
                stateValue = FirstFrameState.Failed(
                    message = current?.message ?: "无法打开正文",
                    progress = progress,
                    detail = current?.detail,
                    retryable = true,
                )
                stateListener(stateValue)
                return
            }
            if (progress.inputsReady && progress.targetPage == FirstFrameStep.PENDING) {
                traceValue = traceValue.copy(inputsReadyAtNanos = now)
                progress = progress.copy(targetPage = FirstFrameStep.RUNNING)
                launchTarget = true
            }
            stateValue = FirstFrameState.Loading(
                progress = progress,
                importStatus = lastImportStatus,
                waitingForMoreText = false,
                message = loadingMessage(progress),
            )
            stateListener(stateValue)
        }
        if (launchTarget) launchTargetLoad(gen)
    }

    private fun onInputFailed(gen: Long, step: FirstFrameLoadStep, error: Throwable) {
        synchronized(lock) {
            if (gen != generation) return
            progress = progress.with(step, FirstFrameStep.FAILED)
            stateValue = FirstFrameState.Failed(
                message = "无法打开正文：${error.message ?: error.javaClass.simpleName}",
                progress = progress,
                detail = error.javaClass.name,
                retryable = true,
            )
            stateListener(stateValue)
        }
    }

    private fun loadingMessage(progress: FirstFrameLoadProgress): String = when {
        progress.inputsReady && progress.targetPage == FirstFrameStep.RUNNING -> "正在排版当前页…"
        progress.root == FirstFrameStep.DONE && progress.font == FirstFrameStep.DONE &&
            progress.geometry == FirstFrameStep.DONE -> "正在排版当前页…"
        else -> "正在并行准备根、字体与尺寸…"
    }

    // ---------------------------------------------------------------------------------------
    // Target page + cache (all cache access is serialized on layoutRunner)
    // ---------------------------------------------------------------------------------------

    private fun launchTargetLoad(gen: Long) {
        val targets: TargetInputs = synchronized(lock) {
            if (gen != generation) return
            val b = book ?: return
            val f = font ?: return
            val g = geometry ?: return
            traceValue = traceValue.copy(targetRequestedAtNanos = clockNanos())
            TargetInputs(b, f, g, gen)
        }
        layoutRunner.execute { runTargetLoad(targets) }
    }

    private fun runTargetLoad(targets: TargetInputs) {
        val gen = targets.generation
        try {
            val cache = obtainCache(targets)
            val page = loadPageForDisplay(gen, cache, targets.book.targetChapterOrder, targets.book.targetPageIndex)
            val now = page.preparedAtNanos
            synchronized(lock) {
                if (gen != generation) return
                val firstReady = traceValue.readyPreparedAtNanos == null
                val actions = actionsFor(page.pageIndex)
                stateValue = FirstFrameState.Ready(page, actions)
                if (firstReady) {
                    val recorder = recorders[page.chapterOrder]
                    traceValue = traceValue.copy(
                        targetThread = page.preparedOnThread,
                        targetOnMainThread = page.preparedOnMainThread,
                        readyPreparedAtNanos = now,
                        readCallsBeforeFrame = recorder?.recordedReadCalls ?: page.targetReadCalls,
                        charsReadBeforeFrame = recorder?.recordedChars ?: page.targetCharsRead,
                        fallbackCharsReadBeforeFrame = page.fallbackCharsRead,
                        paragraphsReadBeforeFrame = recorder?.recordedParagraphs?.toList() ?: emptyList(),
                        targetChapterLength = page.targetChapterLength,
                        prefetchEnabledBeforeReady = false,
                    )
                }
                stateListener(stateValue)
            }
        } catch (_: StaleAttempt) {
            // A retry superseded this attempt; ignore its late result.
        } catch (t: Throwable) {
            onTargetFailed(gen, targets.book, t)
        }
    }

    private fun obtainCache(targets: TargetInputs): PageWindowCache = synchronized(lock) {
        if (targets.generation != generation) throw StaleAttempt()
        cache?.let { return it }
        val recs = LinkedHashMap<Int, RecordingChapterSource>()
        for (chapter in targets.book.chapters) {
            require(!recs.containsKey(chapter.order)) { "duplicate chapter order: ${chapter.order}" }
            recs[chapter.order] = RecordingChapterSource(chapter)
        }
        val created = PageWindowCache(
            chapters = recs.values.toList(),
            bodyConfig = targets.font.bodyConfig,
            titleConfig = targets.font.titleConfig,
            metricsSource = targets.font.metrics,
            pageMetrics = targets.geometry.pageMetrics,
            byteBudget = byteBudget,
            prefetchRadius = prefetchRadius,
            autoPrefetch = false,
        )
        recorders = recs
        cache = created
        created
    }

    /**
     * Loads one page through the P03 cache with prefetch off and turns its line plan into display
     * text. On the first frame every displayed paragraph was read by the cache during this call,
     * so the recorded text is reused; only later/cached page turns may need bounded fallback
     * reads of the displayed paragraphs.
     */
    private fun loadPageForDisplay(gen: Long, cache: PageWindowCache, order: Int, pageIndex: Int): FirstFramePage {
        val recorder = synchronized(lock) {
            if (gen != generation) throw StaleAttempt()
            recorders[order] ?: throw IllegalStateException("unknown chapter order $order")
        }
        val chapterLength = synchronized(lock) {
            book?.chapters?.firstOrNull { it.order == order }?.length ?: 0
        }
        recorder.beginRecording()
        try {
            val window = cache.loadPage(order, pageIndex, allowPrefetch = false)
            recorder.endRecording()
            val lines = ArrayList<FirstFrameLine>(window.lines.size)
            var fallback = 0L
            for (pageLine in window.lines) {
                val full = recorder.capturedText(pageLine.paragraph) ?: run {
                    val text = recorder.readParagraph(pageLine.paragraph).toString()
                    fallback += text.length
                    text
                }
                val start = pageLine.line.startOffset.coerceIn(0, full.length)
                val end = pageLine.line.endOffset.coerceIn(start, full.length)
                lines += FirstFrameLine(
                    text = full.substring(start, end),
                    isTitle = pageLine.isTitle,
                    y = pageLine.y,
                )
            }
            if (lines.isEmpty()) throw IllegalStateException("target page has no display lines")
            val thread = Thread.currentThread()
            return FirstFramePage(
                chapterOrder = order,
                chapterId = window.chapterId,
                pageIndex = window.pageIndex,
                sourceStart = window.sourceStart,
                sourceEnd = window.sourceEnd,
                lines = lines,
                preparedOnThread = thread.name,
                preparedOnMainThread = thread.id == mainThreadId,
                preparedAtNanos = clockNanos(),
                targetReadCalls = recorder.recordedReadCalls,
                targetCharsRead = recorder.recordedChars,
                fallbackCharsRead = fallback,
                targetChapterLength = chapterLength,
            )
        } finally {
            recorder.endRecording()
        }
    }

    private fun actionsFor(pageIndex: Int): List<FirstFrameAction> = buildList {
        add(FirstFrameAction.BODY)
        if (pageIndex > 0) add(FirstFrameAction.PREVIOUS_PAGE)
        add(FirstFrameAction.NEXT_PAGE)
        add(FirstFrameAction.TOC)
        add(FirstFrameAction.SETTINGS)
    }

    private fun onTargetFailed(gen: Long, book: FirstFrameBook, error: Throwable) {
        synchronized(lock) {
            if (gen != generation) return
            // A failed page turn never replaces the current readable page.
            if (stateValue is FirstFrameState.Ready) return
            val order = book.targetChapterOrder
            val nonEmptyBook = book.chapters.any { it.paragraphCount > 0 }
            if (!nonEmptyBook) {
                stateValue = FirstFrameState.EndOfBook(
                    emptyBook = true,
                    chapterOrder = null,
                    lastAnchor = null,
                    message = "这本书没有可读正文，无法开始阅读。",
                )
                stateListener(stateValue)
                return
            }
            val cache = cache
            val complete = cache?.isChapterComplete(order) == true
            val count = cache?.knownPageCount(order)
            val beyondTargetChapter = complete && count != null && book.targetPageIndex >= count
            if (beyondTargetChapter) {
                val laterReadable = book.chapters.any { it.order > order && it.paragraphCount > 0 }
                if (book.sealed && !laterReadable) {
                    stateValue = FirstFrameState.EndOfBook(
                        emptyBook = false,
                        chapterOrder = order,
                        lastAnchor = null,
                        message = "已到本书末尾，没有更多可读正文。",
                    )
                    stateListener(stateValue)
                    return
                }
                if (!book.sealed) {
                    waitingForMoreText = true
                    progress = progress.copy(targetPage = FirstFrameStep.PENDING)
                    stateValue = FirstFrameState.Loading(
                        progress = progress,
                        importStatus = lastImportStatus,
                        waitingForMoreText = true,
                        message = "正在读取后续正文，尚未到达书尾…",
                    )
                    stateListener(stateValue)
                    return
                }
            }
            // Not a confirmed EOF: a real failure that can be retried, never a fake end.
            waitingForMoreText = false
            progress = progress.copy(targetPage = FirstFrameStep.FAILED)
            stateValue = FirstFrameState.Failed(
                message = "无法排版当前页：${error.message ?: error.javaClass.simpleName}",
                progress = progress,
                detail = error.javaClass.name,
                retryable = true,
            )
            stateListener(stateValue)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Post-commit: prefetch + host background work
    // ---------------------------------------------------------------------------------------

    private fun runPrefetch(gen: Long) {
        val cache = synchronized(lock) {
            if (gen != generation) return
            traceValue = traceValue.copy(prefetchStartedAtNanos = clockNanos())
            cache
        } ?: return
        var loads = 0
        try {
            // Only now may the cache read neighbours/the next chapter.
            cache.setAutoPrefetch(true)
            loads = cache.prefetchAroundCurrent()
        } catch (_: Throwable) {
            // A slow/failed prefetch never takes down the already visible page.
        } finally {
            synchronized(lock) {
                if (gen == generation) {
                    traceValue = traceValue.copy(
                        prefetchFinishedAtNanos = clockNanos(),
                        prefetchLoads = loads,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Same-chapter page turns (background result applied to Ready)
    // ---------------------------------------------------------------------------------------

    private fun turnPage(delta: Int) {
        val gen: Long
        val order: Int
        val targetIndex: Int
        synchronized(lock) {
            val ready = stateValue as? FirstFrameState.Ready ?: return
            if (pageTransitionInFlight) return
            val nextIndex = ready.page.pageIndex + delta
            if (nextIndex < 0) return
            order = ready.page.chapterOrder
            targetIndex = nextIndex
            val cache = cache
            if (delta > 0 && cache?.isChapterComplete(order) == true) {
                val count = cache.knownPageCount(order)
                if (count != null && targetIndex >= count) return
            }
            pageTransitionInFlight = true
            gen = generation
        }
        layoutRunner.execute {
            try {
                if (synchronized(lock) { gen != generation }) return@execute
                val cache = synchronized(lock) { cache } ?: return@execute
                val page = loadPageForDisplay(gen, cache, order, targetIndex)
                synchronized(lock) {
                    if (gen != generation) return@execute
                    stateValue = FirstFrameState.Ready(page, actionsFor(page.pageIndex))
                    stateListener(stateValue)
                }
            } catch (_: StaleAttempt) {
                // Stale page turn results are dropped.
            } catch (_: Throwable) {
                // Keep the current page if the neighbour could not be produced.
            } finally {
                synchronized(lock) {
                    if (gen == generation) pageTransitionInFlight = false
                }
            }
        }
    }

    /** Wraps a P03 chapter source and records exactly which paragraphs a page load read. */
    private class RecordingChapterSource(private val delegate: ChapterTextSource) : ChapterTextSource {
        override val chapterId: String get() = delegate.chapterId
        override val order: Int get() = delegate.order
        override val length: Int get() = delegate.length
        override val paragraphCount: Int get() = delegate.paragraphCount
        override val hasTitle: Boolean get() = delegate.hasTitle

        private val captured = HashMap<Int, String>()
        private var recording = false
        private var currentReadCalls = 0
        private var currentChars = 0L
        private val currentParagraphs = LinkedHashSet<Int>()

        var recordedReadCalls: Int = 0
            private set
        var recordedChars: Long = 0L
            private set
        val recordedParagraphs: Set<Int> get() = currentParagraphs

        fun beginRecording() {
            captured.clear()
            currentParagraphs.clear()
            currentReadCalls = 0
            currentChars = 0L
            recordedReadCalls = 0
            recordedChars = 0L
            recording = true
        }

        fun endRecording() {
            recording = false
            recordedReadCalls = currentReadCalls
            recordedChars = currentChars
        }

        fun capturedText(index: Int): String? = captured[index]

        override fun paragraphLength(index: Int): Int = delegate.paragraphLength(index)

        override fun readParagraph(index: Int): CharSequence {
            val text = delegate.readParagraph(index)
            if (recording) {
                currentReadCalls++
                currentChars += text.length
                currentParagraphs += index
                captured[index] = text.toString()
            }
            return text
        }
    }
}
