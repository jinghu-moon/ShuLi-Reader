package com.shuli.reader.ui.reader

import com.shuli.reader.data.TocEntry
import com.shuli.reader.data.TocListController
import reader.layout.AnchorAffinity
import reader.layout.ChapterPageInfo
import reader.layout.ChapterParagraph
import reader.layout.ChapterPaginationResult
import reader.layout.ChapterReplayDocument
import reader.layout.ChapterReplayPager
import reader.layout.CrossChapterBackSession
import reader.layout.CrossChapterFrame
import reader.layout.CrossChapterKey
import reader.layout.CrossChapterOutcome
import reader.layout.CrossChapterTailRequest
import reader.layout.CrossChapterTailResult
import reader.layout.CrossChapterTailSource
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.ReplayLayoutKey

enum class V06ViewMode { PAGED, SCROLL }

data class V06Chapter(
    val id: String,
    val title: String,
    val paragraphs: List<String>,
)

data class V06Persisted(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
    val viewMode: V06ViewMode,
    val anchorUtf16: Int,
    val affinity: AnchorAffinity = AnchorAffinity.After,
)

/** Per-book durable anchor + active-session fencing; closing/reopening invalidates old sessions. */
class V06ShelfStore {
    private val persisted = HashMap<String, V06Persisted>()
    private val activeSession = HashMap<String, Long>()
    private var nextSessionId = 1L

    fun beginSession(bookId: String): Long {
        val id = nextSessionId++
        activeSession[bookId] = id
        return id
    }

    fun persist(record: V06Persisted) {
        persisted[record.bookId] = record
    }

    fun load(bookId: String): V06Persisted? = persisted[bookId]
    fun close(bookId: String, sessionId: Long) {
        if (activeSession[bookId] == sessionId) activeSession[bookId] = 0L
    }
    fun isActive(bookId: String, sessionId: Long): Boolean = activeSession[bookId] == sessionId
}

data class V06PageInfo(
    val chapterIndex: Int,
    val chapterId: String,
    val chapterTitle: String,
    val pageIndex: Int,
    val pageCount: Int,
    val startUtf16: Int,
    val endUtf16: Int,
)

data class V06FooterInfo(
    val anchorUtf16: Int,
    val chapterTitle: String,
    val page: Int?,
    val totalPages: Int?,
    val exact: Boolean,
    val importing: Boolean,
    val viewMode: V06ViewMode,
)

/**
 * V06 unified new-reader session: C07 TOC, P03/P04 paging, V03 scrolling, P07 cross-chapter
 * back and H06/H07-versioned asynchronous count results share one source anchor. Any structural
 * or layout change increments a generation; results carrying an older generation/session token
 * can never update the visible page, footer or persisted position. During import only ready
 * chapters are navigable; sealing the import adds the rest without moving the user's anchor.
 */
class NewReaderSession private constructor(
    val bookId: String,
    private val shelf: V06ShelfStore,
    val sessionId: Long,
    private var chapters: List<V06Chapter>,
    private var readyIds: Set<String>,
    private var importing: Boolean,
    val textRevision: String,
    private var structureRevision: String,
    private var layoutKey: String,
    private var viewMode: V06ViewMode,
    private val bodyConfig: LayoutConfig,
    private val titleConfig: LayoutConfig,
    private val metrics: GlyphMetrics,
    private val titleMetrics: GlyphMetrics,
    private val pageMetrics: PageMetrics,
    initialAnchorUtf16: Int,
    private val bookmarkedChapterId: String?,
) {
    private var generation = 0L
    private var requestCounter = 0L
    private var activeScroll: ContinuousScrollSession? = null
    private var pagerResults = HashMap<Int, ChapterPaginationResult>()
    private var chapterStarts: IntArray = IntArray(0)
    private var chapterEnds: IntArray = IntArray(0)
    private var chapterDocs: List<ChapterReplayDocument> = emptyList()
    private val tocController: TocListController
    private var selectedChapterId: String? = null
    private var currentChapterIndex: Int = 0
    private var currentPageIndex: Int = 0
    private var currentAnchorUtf16: Int = 0
    private val pageCountTokens = HashMap<String, Pair<Long, Long>>() // chapterId -> (token, generation)
    private val acceptedChapterCounts = HashMap<String, Int>()
    private var crossSession: CrossChapterBackSession? = null
    private var crossSource: V06TailSource? = null
    private var closed = false
    var staleCountResultsIgnored: Int = 0
        private set

    init {
        require(chapters.isNotEmpty()) { "at least one chapter required" }
        require(chapters.map { it.id }.distinct().size == chapters.size) { "chapter ids must be unique" }
        require(readyIds.all { id -> chapters.any { it.id == id } }) { "ready ids must be chapters" }
        if (importing) require(readyIds.isNotEmpty()) { "an importing book needs at least one ready chapter" }
        val starts = IntArray(chapters.size)
        val ends = IntArray(chapters.size)
        var cursor = 0
        chapters.forEachIndexed { i, c ->
            starts[i] = cursor
            val len = chapterTextLength(c)
            ends[i] = cursor + len
            cursor = ends[i] + 1
        }
        chapterStarts = starts
        chapterEnds = ends
        chapterDocs = chapters.map { c ->
            ChapterReplayDocument(
                chapterId = c.id,
                key = ReplayLayoutKey(textRevision, structureRevision, layoutKey),
                paragraphs = buildList {
                    add(ChapterParagraph(c.title, isTitle = true))
                    c.paragraphs.forEach { add(ChapterParagraph(it)) }
                },
            )
        }
        tocController = TocListController(buildTocEntries())
        currentAnchorUtf16 = initialAnchorUtf16.coerceIn(0, chapterEnds.last().coerceAtLeast(0))
        restoreAtAnchor(currentAnchorUtf16)
        rebuildScrollIfNeeded()
    }

    fun currentFooter(): V06FooterInfo {
        val ch = currentChapter()
        return V06FooterInfo(
            anchorUtf16 = currentAnchorUtf16,
            chapterTitle = ch.title,
            page = if (viewMode == V06ViewMode.PAGED) currentPageIndex + 1 else null,
            totalPages = if (importing) null else acceptedChapterCounts.values.sum().takeIf { acceptedChapterCounts.size == readyIds.size },
            exact = !importing && acceptedChapterCounts.size == readyIds.size,
            importing = importing,
            viewMode = viewMode,
        )
    }

    fun currentPage(): V06PageInfo? {
        if (viewMode != V06ViewMode.PAGED) return null
        val pager = ensurePager(currentChapterIndex) ?: return null
        val page = pager.pages.getOrNull(currentPageIndex) ?: return null
        val base = chapterStarts[currentChapterIndex]
        return V06PageInfo(
            chapterIndex = currentChapterIndex,
            chapterId = chapters[currentChapterIndex].id,
            chapterTitle = chapters[currentChapterIndex].title,
            pageIndex = currentPageIndex,
            pageCount = pager.pages.size,
            startUtf16 = base + page.sourceStart,
            endUtf16 = base + page.sourceEnd,
        )
    }

    fun currentAnchorUtf16(): Int = currentAnchorUtf16
    fun currentChapterId(): String = currentChapter().id
    fun currentChapterTitle(): String = currentChapter().title
    fun currentViewMode(): V06ViewMode = viewMode
    fun currentLayoutKey(): String = layoutKey
    fun currentStructureRevision(): String = structureRevision
    fun isImporting(): Boolean = importing
    fun generation(): Long = generation
    /** Update the continuous-scroll viewport (split screen/rotation/insets change) without moving the anchor. */
    fun setViewportHeightPx(px: Float) {
        require(px > 0f) { "viewport must be positive" }
        activeScroll?.setViewportHeight(px)
        activeScroll?.refreshWindow()
    }
    fun availableChapterIds(): List<String> = readyIds.toList()
    fun allChapterIds(): List<String> = chapters.map { it.id }
    fun tocController(): TocListController = tocController
    fun scrollSession(): ContinuousScrollSession? = activeScroll

    fun openTocDuringImport(): TocListController = tocController

    fun selectToc(chapterId: String): Boolean {
        if (chapterId !in readyIds) return false
        if (!tocController.select(chapterId)) return false
        selectedChapterId = chapterId
        jumpToChapter(chapterId)
        return true
    }

    fun jumpToChapter(chapterId: String): Boolean {
        val idx = chapters.indexOfFirst { it.id == chapterId }
        if (idx < 0 || chapterId !in readyIds) return false
        generation++
        currentChapterIndex = idx
        currentPageIndex = 0
        currentAnchorUtf16 = chapterStarts[idx]
        activeScroll = null
        rebuildScrollIfNeeded()
        crossSession = null
        crossSource = null
        return true
    }

    /** Import seal adds remaining chapters without moving the current anchor. */
    fun sealImport(newReadyIds: Set<String>? = null) {
        require(!closed)
        importing = false
        readyIds = newReadyIds?.filter { id -> chapters.any { it.id == id } }?.toSet() ?: chapters.map { it.id }.toSet()
        generation++
        tocController.setEntries(buildTocEntries())
        selectedChapterId?.let { if (it in readyIds) tocController.select(it) }
        val anchor = currentAnchorUtf16
        restoreAtAnchor(anchor)
        rebuildScrollIfNeeded()
    }

    /** Change recognition rules/structure; same original source offset is restored. */
    fun changeSegmentationRule(
        newStructureRevision: String,
        newChapters: List<V06Chapter>,
        readyIds: Set<String>? = null,
    ) {
        require(!closed && newChapters.isNotEmpty())
        chapters = newChapters
        structureRevision = newStructureRevision
        this.readyIds = readyIds?.filter { id -> newChapters.any { it.id == id } }?.toSet()
            ?: newChapters.map { it.id }.toSet()
        val recomputedStarts = IntArray(newChapters.size)
        val recomputedEnds = IntArray(newChapters.size)
        var cursor = 0
        newChapters.forEachIndexed { i, c ->
            recomputedStarts[i] = cursor
            val len = chapterTextLength(c)
            recomputedEnds[i] = cursor + len
            cursor = recomputedEnds[i] + 1
        }
        chapterStarts = recomputedStarts
        chapterEnds = recomputedEnds
        chapterDocs = newChapters.map { c ->
            ChapterReplayDocument(
                c.id,
                ReplayLayoutKey(textRevision, structureRevision, layoutKey),
                buildList {
                    add(ChapterParagraph(c.title, isTitle = true))
                    c.paragraphs.forEach { add(ChapterParagraph(it)) }
                },
            )
        }
        generation++
        pagerResults = HashMap()
        acceptedChapterCounts.clear()
        pageCountTokens.clear()
        tocController.setEntries(buildTocEntries())
        selectedChapterId?.let {
            if (it in this.readyIds) tocController.select(it) else { selectedChapterId = null; tocController.clearSelection() }
        }
        val anchor = currentAnchorUtf16
        restoreAtAnchor(anchor)
        rebuildScrollIfNeeded()
        crossSession = null
        crossSource = null
    }

    /** Switch layout (font/line-height/theme geometry) or view mode at the same source anchor. */
    fun changeLayout(newLayoutKey: String, newViewMode: V06ViewMode = viewMode) {
        require(!closed)
        if (newLayoutKey == layoutKey && newViewMode == viewMode) return
        layoutKey = newLayoutKey
        viewMode = newViewMode
        generation++
        pagerResults = HashMap()
        acceptedChapterCounts.clear()
        pageCountTokens.clear()
        val anchor = currentAnchorUtf16
        restoreAtAnchor(anchor)
        rebuildScrollIfNeeded()
        crossSession = null
        crossSource = null
    }

    fun nextPage(): Boolean {
        if (viewMode == V06ViewMode.SCROLL) {
            val moved = activeScroll?.pageForward() ?: false
            if (moved) syncFromScroll()
            return moved
        }
        val pager = ensurePager(currentChapterIndex) ?: return false
        if (currentPageIndex + 1 < pager.pages.size) {
            currentPageIndex++
            currentAnchorUtf16 = chapterStarts[currentChapterIndex] + pager.pages[currentPageIndex].sourceStart
            return true
        }
        val next = currentChapterIndex + 1
        if (next < chapters.size && chapters[next].id in readyIds) {
            currentChapterIndex = next
            currentPageIndex = 0
            currentAnchorUtf16 = chapterStarts[next]
            return true
        }
        return false
    }

    fun previousPage(): CrossChapterOutcome? {
        if (viewMode == V06ViewMode.SCROLL) {
            val moved = activeScroll?.pageBackward() ?: false
            if (moved) syncFromScroll()
            return null
        }
        val pager = ensurePager(currentChapterIndex) ?: return null
        if (currentPageIndex > 0) {
            currentPageIndex--
            currentAnchorUtf16 = chapterStarts[currentChapterIndex] + pager.pages[currentPageIndex].sourceStart
            return null
        }
        if (currentChapterIndex == 0) return null
        val current = pageFrame(currentChapterIndex, 0)
        val source = V06TailSource(chapters.size, readyIds.toSet())
        val session = CrossChapterBackSession(
            key = CrossChapterKey(bookId, textRevision, structureRevision, layoutKey),
            source = source,
            initialFrame = current,
        )
        crossSession = session
        crossSource = source
        val outcome = session.previousPage()
        if (outcome is CrossChapterOutcome.Immediate) applyCrossFrame(outcome.frame)
        return outcome
    }

    fun pendingCrossRequest(): CrossChapterTailRequest? = crossSession?.pending

    /** Deliver a cold previous-chapter tail scan; stale tokens are ignored by P07. */
    fun deliverTailScan(token: Long, scannedLines: Long = 100L, elapsedMs: Long = 1L): Boolean {
        val source = crossSource ?: return false
        val target = source.requestedOrder[token] ?: return false
        val pageCount = ensurePager(target)?.pages?.size ?: return false
        val last = pageFrame(target, pageCount - 1)
        source.complete(token, last, scannedLines, elapsedMs)
        val frame = crossSession?.currentFrame ?: return false
        if (frame.chapterOrder == target) {
            applyCrossFrame(frame)
            return true
        }
        return false
    }

    fun requestChapterCount(chapterId: String): Long {
        val token = ++requestCounter
        pageCountTokens[chapterId] = token to generation
        return token
    }

    /** Late page-count result is accepted only for this live session + generation + token. */
    fun onChapterCountArrived(chapterId: String, token: Long, count: Int): Boolean {
        if (closed || !shelf.isActive(bookId, sessionId)) {
            staleCountResultsIgnored++
            return false
        }
        val entry = pageCountTokens[chapterId]
        if (entry == null || entry.first != token || entry.second != generation || chapterId !in readyIds) {
            staleCountResultsIgnored++
            return false
        }
        acceptedChapterCounts[chapterId] = count
        return true
    }

    /** Persist source anchor and close this session; late results can no longer publish. */
    fun closeToShelf() {
        if (closed) return
        shelf.persist(
            V06Persisted(
                bookId, textRevision, structureRevision, layoutKey, viewMode,
                currentAnchorUtf16, AnchorAffinity.After,
            ),
        )
        shelf.close(bookId, sessionId)
        closed = true
        activeScroll?.close()
    }

    private fun currentChapter(): V06Chapter = chapters[currentChapterIndex.coerceIn(0, chapters.lastIndex)]

    private fun ensurePager(ci: Int): ChapterPaginationResult? {
        if (ci !in chapters.indices || chapters[ci].id !in readyIds) return null
        return pagerResults.getOrPut(ci) {
            ChapterReplayPager(bodyConfig, titleConfig, pageMetrics, metrics).paginate(chapterDocs[ci])
        }
    }

    private fun restoreAtAnchor(anchor: Int) {
        if (chapters.isEmpty()) return
        val a = anchor.coerceIn(0, chapterEnds.last().coerceAtLeast(0))
        var ci = chapters.indices.lastOrNull { chapterStarts[it] <= a } ?: 0
        if (chapters[ci].id !in readyIds) {
            ci = chapters.indices.lastOrNull { it <= ci && chapters[it].id in readyIds } ?: chapters.indices.firstOrNull { chapters[it].id in readyIds } ?: 0
        }
        currentChapterIndex = ci
        val base = chapterStarts[ci]
        val rel = (a - base).coerceIn(0, maxOf(0, chapterEnds[ci] - base))
        val pager = ensurePager(ci)
        if (pager != null) {
            currentPageIndex = pager.pages.indexOfLast { it.sourceStart <= rel }.coerceAtLeast(0)
        } else {
            currentPageIndex = 0
        }
        currentAnchorUtf16 = a
    }

    private fun rebuildScrollIfNeeded() {
        if (viewMode != V06ViewMode.SCROLL) {
            activeScroll = null
            return
        }
        val sources = chapters.mapIndexed { i, c ->
            reader.layout.InMemoryChapterSource(
                chapterId = c.id,
                order = i,
                paragraphs = buildList {
                    add(c.title)
                    addAll(c.paragraphs)
                },
                hasTitle = true,
            )
        }
        val spec = ScrollLayoutSpec(
            textRevision = textRevision,
            structureRevision = structureRevision,
            layoutKey = layoutKey,
            lineHeightPx = pageMetrics.lineHeight,
            titleLineHeightPx = pageMetrics.titleLineHeight,
            paragraphSpacingPx = pageMetrics.paragraphSpacing,
            titleSpacingAfterPx = pageMetrics.titleSpacingAfter,
        )
        val s = ContinuousScrollSession(
            book = ScrollBook(sources, textRevision, structureRevision),
            initialLayout = spec,
            bodyConfig = bodyConfig,
            titleConfig = titleConfig,
            metrics = metrics,
            titleMetrics = titleMetrics,
            viewportHeightPx = 640f,
            groupSize = 8,
            bufferGroups = 1,
            startChapterOrder = 0,
            startParagraphIndex = 0,
        )
        s.open()
        s.jumpToSource(currentChapterIndex, (currentAnchorUtf16 - chapterStarts[currentChapterIndex]).coerceAtLeast(0))
        activeScroll = s
    }

    private fun syncFromScroll() {
        val a = activeScroll?.anchor ?: return
        currentChapterIndex = a.chapterOrder.coerceIn(0, chapters.lastIndex)
        currentAnchorUtf16 = chapterStarts[currentChapterIndex] + a.sourceStart
        val pager = ensurePager(currentChapterIndex)
        if (pager != null) {
            currentPageIndex = pager.pages.indexOfLast { it.sourceStart <= a.sourceStart }.coerceAtLeast(0)
        }
    }

    private fun applyCrossFrame(frame: CrossChapterFrame) {
        val ci = frame.chapterOrder.coerceIn(0, chapters.lastIndex)
        currentChapterIndex = ci
        currentAnchorUtf16 = chapterStarts[ci] + frame.pageStart
        val pager = ensurePager(ci)
        currentPageIndex = if (pager != null) pager.pages.indexOfLast { it.sourceStart <= frame.pageStart }.coerceAtLeast(0) else 0
    }

    private fun pageFrame(chapterIndex: Int, pageIndex: Int): CrossChapterFrame {
        val pager = ensurePager(chapterIndex) ?: error("chapter $chapterIndex not ready")
        val page = pager.pages[pageIndex]
        val base = chapterStarts[chapterIndex]
        return CrossChapterFrame(
            chapterOrder = chapterIndex,
            chapterId = chapters[chapterIndex].id,
            pageIndex = pageIndex.toLong(),
            pageStart = page.sourceStart,
            pageEnd = page.sourceEnd,
            percent = 100.0 * (pageIndex + 1) / pager.pages.size,
            anchorUtf16 = base + page.sourceStart,
            exact = true,
        )
    }

    private fun buildTocEntries(): List<TocEntry> = chapters.mapIndexedNotNull { i, c ->
        if (c.id !in readyIds) return@mapIndexedNotNull null
        TocEntry(
            chapterId = c.id,
            title = c.title,
            start = chapterStarts[i].toLong(),
            end = chapterEnds[i].toLong(),
            bodyStart = chapterStarts[i].toLong(),
            headingPresent = true,
            bookmarked = c.id == bookmarkedChapterId,
        )
    }

    private fun chapterTextLength(c: V06Chapter): Int =
        c.title.length + 1 + c.paragraphs.sumOf { it.length + 1 } - 1

    private inner class V06TailSource(
        private val chapterCount: Int,
        private val ready: Set<String>,
    ) : CrossChapterTailSource {
        val requestedOrder = HashMap<Long, Int>()
        private val callbacks = HashMap<Long, (CrossChapterTailResult) -> Unit>()

        override fun previousChapterOrder(order: Int): Int? {
            var prev = order - 1
            while (prev >= 0) {
                if (chapters[prev].id in ready) return prev
                prev--
            }
            return null
        }

        override fun nextChapterFirstPageIfAtLast(page: CrossChapterFrame): CrossChapterFrame? {
            val pager = ensurePager(page.chapterOrder) ?: return null
            if (page.pageIndex != (pager.pages.size - 1).toLong()) return null
            var next = page.chapterOrder + 1
            while (next < chapters.size) {
                if (chapters[next].id in ready) return pageFrame(next, 0)
                next++
            }
            return null
        }

        override fun knownChapterTail(order: Int): CrossChapterFrame? = null

        override fun requestChapterTail(
            order: Int,
            key: CrossChapterKey,
            token: Long,
            callback: (CrossChapterTailResult) -> Unit,
        ) {
            requestedOrder[token] = order
            callbacks[token] = callback
        }

        override fun cancel(token: Long) {
            callbacks.remove(token)
        }

        fun complete(token: Long, frame: CrossChapterFrame, scannedLines: Long, elapsedMs: Long) {
            val cb = callbacks.remove(token) ?: return
            cb(CrossChapterTailResult(token, frame, scannedLines, elapsedMs, fromCache = false))
        }
    }

    companion object {
        fun open(
            bookId: String,
            shelf: V06ShelfStore,
            chapters: List<V06Chapter>,
            textRevision: String,
            structureRevision: String,
            layoutKey: String,
            viewMode: V06ViewMode,
            bodyConfig: LayoutConfig,
            titleConfig: LayoutConfig,
            metrics: GlyphMetrics,
            titleMetrics: GlyphMetrics,
            pageMetrics: PageMetrics,
            importing: Boolean = false,
            readyIds: Set<String>? = null,
            bookmarkedChapterId: String? = null,
            fallbackAnchor: Int = 0,
        ): NewReaderSession {
            val sessionId = shelf.beginSession(bookId)
            val persisted = shelf.load(bookId)
            val initialAnchor = if (persisted != null && persisted.textRevision == textRevision) {
                persisted.anchorUtf16
            } else {
                fallbackAnchor
            }
            val mode = if (persisted != null && persisted.textRevision == textRevision) persisted.viewMode else viewMode
            val restoreLayout = if (persisted != null && persisted.textRevision == textRevision) persisted.layoutKey else layoutKey
            return NewReaderSession(
                bookId, shelf, sessionId, chapters,
                readyIds ?: chapters.map { it.id }.toSet(),
                importing,
                textRevision, structureRevision, restoreLayout, mode,
                bodyConfig, titleConfig, metrics, titleMetrics, pageMetrics,
                initialAnchor, bookmarkedChapterId,
            )
        }

        fun reopenFromShelf(
            shelf: V06ShelfStore,
            bookId: String,
            chapters: List<V06Chapter>,
            textRevision: String,
            structureRevision: String,
            layoutKey: String,
            viewMode: V06ViewMode,
            bodyConfig: LayoutConfig,
            titleConfig: LayoutConfig,
            metrics: GlyphMetrics,
            titleMetrics: GlyphMetrics,
            pageMetrics: PageMetrics,
            bookmarkedChapterId: String? = null,
        ): NewReaderSession = open(
            bookId, shelf, chapters, textRevision, structureRevision, layoutKey, viewMode,
            bodyConfig, titleConfig, metrics, titleMetrics, pageMetrics,
            importing = false, readyIds = chapters.map { it.id }.toSet(),
            bookmarkedChapterId = bookmarkedChapterId,
        )
    }
}
