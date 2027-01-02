package reader.layout

/** Half-open source span used for page ownership and drawn ranges. */
data class PageSourceSpan(val start: Int, val endExclusive: Int) {
    init {
        require(start >= 0) { "Source span start must be non-negative: $start" }
        require(endExclusive >= start) { "Source span end must not precede start: $start..$endExclusive" }
    }

    val length: Int get() = endExclusive - start
    val isEmpty: Boolean get() = endExclusive == start
    fun contains(offset: Int): Boolean = offset >= start && offset < endExclusive
}

/** Drawn/source extent of one page (visible content only, not the ownership interval). */
data class PageDrawRange(val start: Int, val endExclusive: Int)

/** A hidden/zero-page node inside a chapter: its source must be assigned but it has no page. */
data class HiddenNode(val nodeId: Int, val sourceStart: Int, val sourceEnd: Int)

/** Chapter-level input to the page ownership map: its ranges and per-page drawn extents. */
data class ChapterPageDraws(
    val chapterId: String,
    val chapterStart: Int,
    val chapterEnd: Int,
    val pages: List<PageDrawRange>,
    val hiddenNodes: List<HiddenNode> = emptyList(),
)

data class ZeroPageNodeOwnership(
    val nodeKey: String,
    val chapterIndex: Int,
    val chapterId: String,
    val sourceSpan: PageSourceSpan,
    val assignedPageIndex: Int,
)

data class PageSourceInterval(
    val pageIndex: Int,
    val chapterIndex: Int,
    val chapterId: String,
    /** Ownership: contiguous half-open source range; may include hidden/undrawn source. */
    val owned: PageSourceSpan,
    /** Drawn range: visible content extent; may be strictly narrower than [owned]. */
    val draw: PageSourceSpan,
)

/**
 * P02 page ownership map. Purely JVM, independent of drawing. Adjacent pages share a half-open
 * boundary [owned.start, owned.endExclusive); the last page of a chapter owns to chapter end;
 * hidden gaps/newlines before the next page belong to the previous page while a chapter's
 * leading hidden prefix belongs to its first page. Readable chapters always start a new page.
 * Zero-page (hidden) chapters/nodes are declared and assigned to the next readable page's
 * hidden prefix, or to the previous last page when trailing; if the whole book has no readable
 * page, they are declared with assignedPageIndex=-1 and the full range is [unownedRanges].
 */
data class PageSourceMap(
    val bookStart: Int,
    val bookEnd: Int,
    val pages: List<PageSourceInterval>,
    val zeroPageNodes: List<ZeroPageNodeOwnership>,
    val unownedRanges: List<PageSourceSpan>,
) {
    val pageCount: Int get() = pages.size

    /** Forward lookup: first half-open ownership interval containing [offset], else -1. */
    fun pageOfSourceOffset(offset: Int): Int {
        if (pages.isEmpty() || offset < pages.first().owned.start || offset >= pages.last().owned.endExclusive) return -1
        var lo = 0
        var hi = pages.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val span = pages[mid].owned
            when {
                offset < span.start -> hi = mid - 1
                offset >= span.endExclusive -> lo = mid + 1
                else -> return pages[mid].pageIndex
            }
        }
        return -1
    }

    /** Reverse lookup limited to actually drawn ranges; hidden source returns -1. */
    fun pageOfDrawOffset(offset: Int): Int {
        if (pages.isEmpty()) return -1
        var lo = 0
        var hi = pages.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val span = pages[mid].draw
            when {
                offset < span.start -> hi = mid - 1
                offset >= span.endExclusive -> lo = mid + 1
                else -> return pages[mid].pageIndex
            }
        }
        return -1
    }

    fun ownedSpan(pageIndex: Int): PageSourceSpan? = pages.getOrNull(pageIndex)?.owned
    fun drawSpan(pageIndex: Int): PageSourceSpan? = pages.getOrNull(pageIndex)?.draw

    /** First page index of a readable chapter, or null for a zero-page chapter. */
    fun chapterFirstPage(chapterIndex: Int): Int? =
        pages.firstOrNull { it.chapterIndex == chapterIndex }?.pageIndex
}

object PageSourceIndex {
    fun build(chapters: List<ChapterPageDraws>): PageSourceMap {
        if (chapters.isEmpty()) {
            return PageSourceMap(0, 0, emptyList(), emptyList(), emptyList())
        }
        val validated = chapters.mapIndexed { index, chapter ->
            require(chapter.chapterId.isNotBlank()) { "chapter[$index] id must not be blank" }
            require(chapter.chapterStart >= 0 && chapter.chapterEnd >= chapter.chapterStart) {
                "chapter[${chapter.chapterId}] has invalid range ${chapter.chapterStart}..${chapter.chapterEnd}"
            }
            if (index == 0) {
                require(chapter.chapterStart == 0) { "first chapter must start at source offset 0" }
            } else {
                require(chapter.chapterStart == chapters[index - 1].chapterEnd) {
                    "chapters must be contiguous: ${chapters[index - 1].chapterId} ends at " +
                        "${chapters[index - 1].chapterEnd}, ${chapter.chapterId} starts at ${chapter.chapterStart}"
                }
            }
            var previousEnd = chapter.chapterStart
            for (draw in chapter.pages) {
                require(draw.start >= chapter.chapterStart && draw.endExclusive <= chapter.chapterEnd) {
                    "draw range ${draw.start}..${draw.endExclusive} outside chapter ${chapter.chapterId}"
                }
                require(draw.endExclusive >= draw.start) {
                    "draw range reversed in chapter ${chapter.chapterId}"
                }
                require(draw.start >= previousEnd) {
                    "draw ranges overlap or are unsorted in chapter ${chapter.chapterId}: " +
                        "${draw.start} < $previousEnd"
                }
                previousEnd = draw.endExclusive
            }
            for (node in chapter.hiddenNodes) {
                require(node.sourceStart >= chapter.chapterStart && node.sourceEnd <= chapter.chapterEnd) {
                    "hidden node ${node.nodeId} outside chapter ${chapter.chapterId}"
                }
                require(node.sourceEnd > node.sourceStart) {
                    "hidden node ${node.nodeId} must have a positive source span"
                }
            }
            chapter
        }

        val pages = ArrayList<PageSourceInterval>()
        val zeroNodes = ArrayList<ZeroPageNodeOwnership>()
        val pendingHiddenChapterIndices = ArrayList<Int>()
        var pendingHiddenStart: Int? = null
        var pendingHiddenEnd = 0

        fun assignPending(targetPage: Int) {
            if (pendingHiddenStart == null) return
            for (ci in pendingHiddenChapterIndices) {
                val c = validated[ci]
                zeroNodes += ZeroPageNodeOwnership(
                    nodeKey = "chapter:${c.chapterId}",
                    chapterIndex = ci,
                    chapterId = c.chapterId,
                    sourceSpan = PageSourceSpan(c.chapterStart, c.chapterEnd),
                    assignedPageIndex = targetPage,
                )
                for (node in c.hiddenNodes) {
                    zeroNodes += ZeroPageNodeOwnership(
                        nodeKey = "node:${node.nodeId}",
                        chapterIndex = ci,
                        chapterId = c.chapterId,
                        sourceSpan = PageSourceSpan(node.sourceStart, node.sourceEnd),
                        assignedPageIndex = targetPage,
                    )
                }
            }
            pendingHiddenChapterIndices.clear()
            pendingHiddenStart = null
        }

        for (ci in validated.indices) {
            val chapter = validated[ci]
            val readable = chapter.pages.filter { it.endExclusive > it.start }
            if (readable.isEmpty()) {
                pendingHiddenChapterIndices += ci
                if (pendingHiddenStart == null) pendingHiddenStart = chapter.chapterStart
                pendingHiddenEnd = chapter.chapterEnd
                continue
            }
            val firstPageIndex = pages.size
            for (j in readable.indices) {
                val draw = readable[j]
                val ownedStart = if (j == 0) (pendingHiddenStart ?: chapter.chapterStart) else draw.start
                val ownedEnd = if (j < readable.lastIndex) readable[j + 1].start else chapter.chapterEnd
                pages += PageSourceInterval(
                    pageIndex = pages.size,
                    chapterIndex = ci,
                    chapterId = chapter.chapterId,
                    owned = PageSourceSpan(ownedStart, ownedEnd),
                    draw = PageSourceSpan(draw.start, draw.endExclusive),
                )
                if (j == 0 && pendingHiddenStart != null) assignPending(firstPageIndex)
            }
            // Hidden block nodes inside a readable chapter belong to the page owning their start.
            val chapterPagesStart = firstPageIndex
            val chapterPagesEnd = pages.size - 1
            for (node in chapter.hiddenNodes) {
                var assigned = -1
                for (pi in chapterPagesStart..chapterPagesEnd) {
                    if (node.sourceStart >= pages[pi].owned.start && node.sourceEnd <= pages[pi].owned.endExclusive) {
                        assigned = pi
                        break
                    }
                }
                if (assigned < 0) {
                    val lookup = lookupOwned(pages, node.sourceStart)
                    if (lookup >= 0) assigned = lookup
                }
                require(assigned >= 0) {
                    "hidden node ${node.nodeId} in ${chapter.chapterId} is not owned by any page"
                }
                zeroNodes += ZeroPageNodeOwnership(
                    nodeKey = "node:${node.nodeId}",
                    chapterIndex = ci,
                    chapterId = chapter.chapterId,
                    sourceSpan = PageSourceSpan(node.sourceStart, node.sourceEnd),
                    assignedPageIndex = assigned,
                )
            }
        }

        val unowned = ArrayList<PageSourceSpan>()
        if (pendingHiddenStart != null) {
            if (pages.isNotEmpty()) {
                // Trailing zero-page chapters extend the previous last page's ownership to the
                // end of the book; no source is left unowned and no extra page is created.
                val last = pages.last()
                pages[pages.lastIndex] = last.copy(
                    owned = PageSourceSpan(last.owned.start, pendingHiddenEnd),
                )
                assignPending(last.pageIndex)
            } else {
                for (ci in pendingHiddenChapterIndices) {
                    val c = validated[ci]
                    zeroNodes += ZeroPageNodeOwnership(
                        nodeKey = "chapter:${c.chapterId}",
                        chapterIndex = ci,
                        chapterId = c.chapterId,
                        sourceSpan = PageSourceSpan(c.chapterStart, c.chapterEnd),
                        assignedPageIndex = -1,
                    )
                }
                unowned += PageSourceSpan(pendingHiddenStart!!, pendingHiddenEnd)
                for (ci in validated.indices) {
                    val c = validated[ci]
                    for (node in c.hiddenNodes) {
                        if (zeroNodes.none { it.nodeKey == "node:${node.nodeId}" }) {
                            zeroNodes += ZeroPageNodeOwnership(
                                nodeKey = "node:${node.nodeId}",
                                chapterIndex = ci,
                                chapterId = c.chapterId,
                                sourceSpan = PageSourceSpan(node.sourceStart, node.sourceEnd),
                                assignedPageIndex = -1,
                            )
                        }
                    }
                }
            }
        }

        return PageSourceMap(
            bookStart = validated.first().chapterStart,
            bookEnd = validated.last().chapterEnd,
            pages = pages,
            zeroPageNodes = zeroNodes,
            unownedRanges = unowned,
        )
    }

    private fun lookupOwned(pages: List<PageSourceInterval>, offset: Int): Int {
        for (page in pages) {
            if (page.owned.contains(offset)) return page.pageIndex
        }
        return -1
    }
}
