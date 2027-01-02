package reader.layout

/**
 * P03 paragraph-level chapter source. [paragraphLength] is cheap metadata (does not read the
 * paragraph); [readParagraph] is the counted text access that must stay bounded to the pages a
 * consumer actually asks for (plus bounded prefetch).
 */
interface ChapterTextSource {
    val chapterId: String
    val order: Int
    val length: Int
    val paragraphCount: Int
    val hasTitle: Boolean get() = false
    fun paragraphLength(index: Int): Int
    fun readParagraph(index: Int): CharSequence
}

/** In-memory source with read counters for the P03 JVM/P evidence. */
class InMemoryChapterSource(
    override val chapterId: String,
    override val order: Int,
    private val paragraphs: List<String>,
    override val hasTitle: Boolean = false,
) : ChapterTextSource {
    var readCalls: Int = 0
        private set
    var charsRead: Long = 0L
        private set
    val paragraphsRead: MutableSet<Int> = LinkedHashSet()

    override val paragraphCount: Int get() = paragraphs.size
    override val length: Int get() = paragraphs.sumOf { it.length }

    override fun paragraphLength(index: Int): Int = paragraphs[index]
        .length

    override fun readParagraph(index: Int): CharSequence {
        readCalls++
        val text = paragraphs[index]
        charsRead += text.length
        paragraphsRead += index
        return text
    }

    fun resetCounters() {
        readCalls = 0
        charsRead = 0L
        paragraphsRead.clear()
    }
}

data class PageWindowKey(val chapterOrder: Int, val pageIndex: Int)

/**
 * A materialised, byte-accounted page window. Text, per-line glyph boxes and optional image
 * bytes are counted separately so the cache budget covers all retained payloads.
 */
data class PageWindow(
    val key: PageWindowKey,
    val chapterId: String,
    val pageIndex: Int,
    val lines: List<PageLine>,
    val sourceStart: Int,
    val sourceEnd: Int,
    val textBytes: Int,
    val lineBytes: Int,
    val imageBytes: Int,
) {
    val byteSize: Int get() = textBytes + lineBytes + imageBytes
}

data class PageWindowCacheStats(
    val cachedPages: Int,
    val totalBytes: Int,
    val textBytes: Int,
    val lineBytes: Int,
    val imageBytes: Int,
    val evictions: Long,
    val prefetchLoads: Long,
    val prefetchSuspended: Boolean,
    val animationsReleased: Boolean,
)

/**
 * P03 on-demand page window cache.
 *
 * - A chapter is scanned paragraph by paragraph only until enough pages are stable for the
 *   requested page + prefetch radius; opening page 0 of a 500k-character chapter never reads the
 *   tail and never computes the chapter's total page count. [knownPageCount] is null until the
 *   chapter was actually scanned to the end.
 * - Prefetch warms the current page's neighbours (±2), the next chapter's first page and (for a
 *   small/previously scanned previous chapter) the previous chapter's last page. Prefetch is off
 *   when suspended or when auto-prefetch is disabled, so foreground-only reads can be measured.
 * - Text + line boxes + image bytes are charged against [byteBudget]; remote pages are evicted
 *   first while the current page and its immediate neighbours are protected.
 * - [trimMemory] releases every remote page and image/animation payload first, keeps the current
 *   page usable and suspends prefetch until [resumePrefetch].
 */
class PageWindowCache(
    private val chapters: List<ChapterTextSource>,
    private val bodyConfig: LayoutConfig,
    private val titleConfig: LayoutConfig,
    private val metricsSource: GlyphMetrics,
    private val pageMetrics: PageMetrics,
    private val byteBudget: Int = DEFAULT_BYTE_BUDGET,
    private val prefetchRadius: Int = 2,
    private var autoPrefetch: Boolean = true,
    private val maxPreviousChapterPrefetchParagraphs: Int = 32,
    private val imageBytesProvider: ((PageWindowKey) -> Int)? = null,
    private val windowCodePoints: Int = StreamingParagraphLayouter.DEFAULT_WINDOW_CODE_POINTS,
) {
    init {
        require(byteBudget > 0) { "byteBudget must be positive" }
        require(prefetchRadius >= 0) { "prefetchRadius must not be negative" }
        require(chapters.map { it.order }.distinct().size == chapters.size) { "chapter orders must be unique" }
    }

    private class ChapterState(val source: ChapterTextSource) {
        val starts: IntArray
        val lineCounts = IntArray(source.paragraphCount) { -1 }
        var scanned = 0
        var complete = false
        var visibleParagraphs: List<Int> = emptyList()
        var slices: List<PageSlice> = emptyList()
        var stablePages = 0
        var blocks: List<PageBlock> = emptyList()
        val paragraphTexts = HashMap<Int, String>()

        init {
            starts = IntArray(source.paragraphCount)
            var cursor = 0
            for (i in 0 until source.paragraphCount) {
                starts[i] = cursor
                cursor += source.paragraphLength(i) + 1
            }
            if (source.paragraphCount == 0) complete = true
        }

        val chapterEnd: Int
            get() = if (source.paragraphCount == 0) 0 else
                starts[source.paragraphCount - 1] + source.paragraphLength(source.paragraphCount - 1)
    }

    private val states = HashMap<Int, ChapterState>()
    private val ordered = chapters.sortedBy { it.order }
    private val windows = LinkedHashMap<PageWindowKey, PageWindow>(16, 0.75f, true)
    private var totalBytes = 0
    private var privateTextBytes = 0
    private var privateLineBytes = 0
    private var privateImageBytes = 0
    private var evictions = 0L
    private var prefetchLoads = 0L
    private var currentKey: PageWindowKey? = null
    private var prefetchSuspended = false
    private var animationsReleased = false
    private val paragraphLayouts = HashMap<Int, ParagraphLayouter>() // diagnostic only, bounded per call

    fun setAutoPrefetch(enabled: Boolean) {
        autoPrefetch = enabled
    }

    /** Resume prefetch after a memory trim, without touching the current page. */
    fun resumePrefetch() {
        prefetchSuspended = false
        animationsReleased = false
    }

    /** Total pages only when the chapter was actually scanned to the end; never triggers a scan. */
    fun knownPageCount(chapterOrder: Int): Int? {
        val state = states[chapterOrder] ?: return null
        return if (state.complete) state.slices.size else null
    }

    fun isChapterComplete(chapterOrder: Int): Boolean = states[chapterOrder]?.complete == true

    /** Foreground page load. Hidden/background prefetch is controlled by [autoPrefetch]/trim. */
    fun loadPage(chapterOrder: Int, pageIndex: Int, allowPrefetch: Boolean = true): PageWindow {
        require(pageIndex >= 0) { "pageIndex must not be negative" }
        val key = PageWindowKey(chapterOrder, pageIndex)
        val window = getOrMaterialize(key)
        currentKey = key
        store(window, protect = setOf(key))
        if (allowPrefetch && autoPrefetch && !prefetchSuspended) prefetchAround(key)
        return window
    }

    /** Warm neighbours without changing the current page (used after trim/resume or tests). */
    fun prefetchAroundCurrent(): Int {
        val key = currentKey ?: return 0
        if (prefetchSuspended || !autoPrefetch) return 0
        return prefetchAround(key)
    }

    /** True when the window is retained in the cache (current page survives trim). */
    fun isCached(chapterOrder: Int, pageIndex: Int): Boolean =
        windows.containsKey(PageWindowKey(chapterOrder, pageIndex))

    fun cachedKeys(): List<PageWindowKey> = windows.keys.toList()

    fun cachedWindow(chapterOrder: Int, pageIndex: Int): PageWindow? =
        windows[PageWindowKey(chapterOrder, pageIndex)]

    fun stats(): PageWindowCacheStats = PageWindowCacheStats(
        cachedPages = windows.size,
        totalBytes = totalBytes,
        textBytes = privateTextBytes,
        lineBytes = privateLineBytes,
        imageBytes = privateImageBytes,
        evictions = evictions,
        prefetchLoads = prefetchLoads,
        prefetchSuspended = prefetchSuspended,
        animationsReleased = animationsReleased,
    )

    /**
     * Memory-warning handling: drop every remote page (and its image/animation payload), keep
     * the current page usable and suspend prefetch until [resumePrefetch].
     */
    fun trimMemory(): Int {
        val current = currentKey
        var removed = 0
        val it = windows.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (current != null && e.key == current) continue
            it.remove()
            totalBytes -= e.value.byteSize
            privateTextBytes -= e.value.textBytes
            privateLineBytes -= e.value.lineBytes
            privateImageBytes -= e.value.imageBytes
            removed++
        }
        prefetchSuspended = true
        animationsReleased = true
        paragraphLayouts.clear()
        return removed
    }

    private fun stateFor(order: Int): ChapterState {
        val source = chapters.firstOrNull { it.order == order }
            ?: error("unknown chapter order $order")
        return states.getOrPut(order) { ChapterState(source) }
    }

    private fun configFor(state: ChapterState, paragraphIndex: Int): LayoutConfig =
        if (state.source.hasTitle && paragraphIndex == 0) titleConfig else bodyConfig

    private fun roleFor(state: ChapterState, paragraphIndex: Int): PageBlockRole =
        if (state.source.hasTitle && paragraphIndex == 0) PageBlockRole.TITLE else PageBlockRole.BODY

    private fun scanParagraph(state: ChapterState, paragraphIndex: Int, keepText: Boolean = true) {
        val text = state.source.readParagraph(paragraphIndex).toString()
        val cfg = configFor(state, paragraphIndex)
        val counter = LineCountSink()
        val session = ParagraphLineStreamSession(
            cfg = cfg,
            metrics = metricsSource,
            paragraphId = paragraphIndex,
            isTitle = state.source.hasTitle && paragraphIndex == 0,
            sink = counter,
            windowCodePoints = windowCodePoints,
        )
        session.append(text)
        session.finish()
        state.lineCounts[paragraphIndex] = counter.lineCount
        if (keepText && counter.lineCount > 0) state.paragraphTexts[paragraphIndex] = text
    }

    private fun ensureStablePages(order: Int, neededExclusive: Int) {
        val state = stateFor(order)
        while (state.stablePages < neededExclusive && !state.complete) {
            val batchEnd = minOf(state.source.paragraphCount, state.scanned + SCAN_BATCH_PARAGRAPHS)
            for (i in state.scanned until batchEnd) scanParagraph(state, i)
            state.scanned = batchEnd
            if (state.paragraphTexts.size > 96) {
                val minKeep = state.scanned - 96
                state.paragraphTexts.keys.removeAll { it < minKeep }
            }
            if (state.scanned >= state.source.paragraphCount) state.complete = true
            val visible = ArrayList<Int>()
            val blocks = ArrayList<PageBlock>()
            for (i in 0 until state.scanned) {
                val lineCount = state.lineCounts[i]
                if (lineCount > 0) {
                    visible += i
                    blocks += PageBlock(role = roleFor(state, i), lineCount = lineCount)
                }
            }
            state.visibleParagraphs = visible
            state.blocks = blocks
            state.slices = PageAssembler(pageMetrics).assemble(blocks).pages
            state.stablePages = if (state.complete) state.slices.size else maxOf(0, state.slices.size - 1)
        }
        require(state.stablePages >= neededExclusive || state.complete) {
            "stable pages ${state.stablePages} < $neededExclusive for chapter $order"
        }
    }

    private fun getOrMaterialize(key: PageWindowKey): PageWindow {
        windows[key]?.let { return it }
        ensureStablePages(key.chapterOrder, key.pageIndex + 1)
        val state = stateFor(key.chapterOrder)
        require(key.pageIndex < state.slices.size) { "page ${key.pageIndex} out of range (${state.slices.size})" }
        return materialize(state, key)
    }

    private fun materialize(state: ChapterState, key: PageWindowKey): PageWindow {
        val slice = state.slices[key.pageIndex]
        val lines = ArrayList<PageLine>()
        var textBytes = 0
        var lineBytes = 0
        var y = 0f
        val pageBlocks = state.blocks
        var previousRole: PageBlockRole? = null
        for (blockIndex in slice.startBlock..slice.endBlock) {
            val paragraphIndex = state.visibleParagraphs[blockIndex]
            val isTitle = roleFor(state, paragraphIndex) == PageBlockRole.TITLE
            val cfg = configFor(state, paragraphIndex)
            val text = state.paragraphTexts[paragraphIndex] ?: state.source.readParagraph(paragraphIndex).toString()
            if (!state.paragraphTexts.containsKey(paragraphIndex)) {
                state.paragraphTexts[paragraphIndex] = text
            }
            val full = ParagraphLayouter(cfg, metricsSource).layout(text)
            val from = if (blockIndex == slice.startBlock) slice.startLine else 0
            val to = if (blockIndex == slice.endBlock) slice.endLine else full.size - 1
            val lineHeight = if (isTitle) pageMetrics.titleLineHeight else pageMetrics.lineHeight
            for (k in from..to) {
                val line = full[k]
                val gap = when {
                    blockIndex == slice.startBlock && k == slice.startLine -> 0f
                    k > 0 -> 0f
                    blockIndex == slice.startBlock -> 0f
                    !isTitle && previousRole == PageBlockRole.TITLE -> pageMetrics.titleSpacingAfter
                    else -> pageMetrics.paragraphSpacing
                }
                y += gap
                lines += PageLine(paragraphIndex, line, y, isTitle = isTitle)
                y += lineHeight
                lineBytes += line.size * GLYPH_BYTES + LINE_OVERHEAD_BYTES
            }
            textBytes += text.length * 2
            if (to >= from) previousRole = pageBlocks[blockIndex].role
        }
        val firstRef = lines.first()
        val lastRef = lines.last()
        val firstParagraph = firstRef.paragraph
        val lastParagraph = lastRef.paragraph
        val sourceStart = state.starts[firstParagraph] + firstRef.line.startOffset
        val sourceEnd = state.starts[lastParagraph] + lastRef.line.endOffset
        val imageBytes = imageBytesProvider?.invoke(key) ?: 0
        return PageWindow(
            key = key,
            chapterId = state.source.chapterId,
            pageIndex = key.pageIndex,
            lines = lines,
            sourceStart = sourceStart,
            sourceEnd = sourceEnd,
            textBytes = textBytes,
            lineBytes = lineBytes,
            imageBytes = imageBytes,
        )
    }

    private fun store(window: PageWindow, protect: Set<PageWindowKey>) {
        if (window.byteSize > byteBudget && window.key !in protect) return
        val old = windows.remove(window.key)
        if (old != null) subtract(old)
        // Evict remote pages first while keeping the new page and protected neighbours.
        while (totalBytes + window.byteSize > byteBudget) {
            val victim = windows.entries
                .filter { it.key !in protect && it.key != window.key }
                .maxWithOrNull(
                    compareBy<Map.Entry<PageWindowKey, PageWindow>> { distance(it.key) }
                        .thenBy { -it.value.key.pageIndex }
                        .thenBy { it.value.byteSize },
                )
            if (victim == null) break
            windows.remove(victim.key)
            subtract(victim.value)
            evictions++
        }
        if (totalBytes + window.byteSize > byteBudget && window.key !in protect) return
        windows[window.key] = window
        totalBytes += window.byteSize
        privateTextBytes += window.textBytes
        privateLineBytes += window.lineBytes
        privateImageBytes += window.imageBytes
    }

    private fun subtract(w: PageWindow) {
        totalBytes -= w.byteSize
        privateTextBytes -= w.textBytes
        privateLineBytes -= w.lineBytes
        privateImageBytes -= w.imageBytes
    }

    private fun distance(key: PageWindowKey): Int {
        val current = currentKey ?: return Int.MAX_VALUE
        return kotlin.math.abs(key.chapterOrder - current.chapterOrder) * 100_000 +
            kotlin.math.abs(key.pageIndex - current.pageIndex)
    }

    private fun prefetchAround(current: PageWindowKey): Int {
        var loaded = 0
        val state = stateFor(current.chapterOrder)
        // 1) Same chapter: current ± prefetchRadius, only pages that can be stable after a
        // bounded scan (never forces the chapter tail).
        for (delta in -prefetchRadius..prefetchRadius) {
            if (delta == 0) continue
            val page = current.pageIndex + delta
            if (page < 0) continue
            if (state.complete && page >= state.slices.size) continue
            if (!loadForPrefetch(PageWindowKey(current.chapterOrder, page), current, ensureStable = true)) continue
            loaded++
        }
        // 2) Next chapter's first page.
        val next = ordered.firstOrNull { it.order == current.chapterOrder + 1 }
        if (next != null) {
            if (loadForPrefetch(PageWindowKey(next.order, 0), current, ensureStable = true)) loaded++
        }
        // 3) Previous chapter's last page: only when already fully known or small enough to be
        // cheap (a huge previous chapter is never scanned to its tail by prefetch).
        val previous = ordered.firstOrNull { it.order == current.chapterOrder - 1 }
        if (previous != null) {
            val pState = stateFor(previous.order)
            if (!pState.complete && previous.paragraphCount <= maxPreviousChapterPrefetchParagraphs) {
                ensureComplete(previous.order)
            }
            if (pState.complete && pState.slices.isNotEmpty()) {
                val lastPage = pState.slices.last().pageIndex
                if (loadForPrefetch(PageWindowKey(previous.order, lastPage), current, ensureStable = true)) loaded++
            }
        }
        return loaded
    }

    private fun ensureComplete(order: Int) {
        val state = stateFor(order)
        if (state.complete) return
        val needed = state.source.paragraphCount
        val batchEnd = minOf(needed, state.scanned + SCAN_BATCH_PARAGRAPHS)
        // Force the normal scan loop to reach the chapter end by asking for a huge page.
        ensureStablePages(order, Int.MAX_VALUE / 2)
        check(batchEnd >= 0)
    }

    private fun loadForPrefetch(key: PageWindowKey, current: PageWindowKey, ensureStable: Boolean): Boolean {
        if (windows.containsKey(key)) return false
        if (prefetchSuspended || !autoPrefetch) return false
        if (ensureStable) {
            val state = stateFor(key.chapterOrder)
            if (!state.complete && state.stablePages <= key.pageIndex) {
                // Do not read a huge chapter's tail just for prefetch: only allow bounded scan
                // (requested page + one confirmation page).
                ensureStablePages(key.chapterOrder, key.pageIndex + 2)
            }
            if (!state.complete && key.pageIndex >= state.stablePages) return false
            if (state.complete && key.pageIndex >= state.slices.size) return false
        }
        val window = try {
            getOrMaterialize(key)
        } catch (_: IllegalArgumentException) {
            return false
        } catch (_: IllegalStateException) {
            return false
        }
        val protect = HashSet<PageWindowKey>()
        protect += current
        for (delta in -1..1) {
            if (current.pageIndex + delta >= 0) protect += PageWindowKey(current.chapterOrder, current.pageIndex + delta)
        }
        if (window.byteSize > byteBudget - totalBytes && windows.keys.none { it !in protect }) return false
        store(window, protect)
        if (windows.containsKey(key)) {
            prefetchLoads++
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_BYTE_BUDGET: Int = 256 * 1024
        private const val SCAN_BATCH_PARAGRAPHS = 4
        private const val GLYPH_BYTES = 28
        private const val LINE_OVERHEAD_BYTES = 64
    }
}
