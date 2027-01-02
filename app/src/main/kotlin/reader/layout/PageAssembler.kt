package reader.layout

enum class PageBlockRole { BODY, TITLE, SCENE_BREAK }

/**
 * P01 vertical input block. [lineCount] comes from the L05 line stream (or a recovered line
 * summary); [lineHeight] and [spacingBefore] are optional role overrides (huge fonts, scene
 * spacing). A block with no lines consumes nothing.
 */
data class PageBlock(
    val role: PageBlockRole = PageBlockRole.BODY,
    val lineCount: Int,
    val lineHeight: Float? = null,
    val spacingBefore: Float? = null,
)

data class PageBreakpoint(val block: Int, val line: Int)

data class PageSlice(
    val pageIndex: Int,
    val startBlock: Int,
    val startLine: Int,
    val endBlock: Int,
    val endLine: Int,
    val lineCount: Int,
    val usedHeight: Float,
)

data class PageAssembly(
    val pages: List<PageSlice>,
    val totalLines: Int,
    val breakpoints: List<PageBreakpoint>,
) {
    val pageCount: Int get() = pages.size
}

/**
 * P01 shared vertical state machine. Assembly, page counting and the emitted page-start
 * breakpoints all come from this one loop and the same float precision:
 * - page-top lines never re-apply paragraph spacing;
 * - heading keep-with-next, three-line short paragraph protection and two-line keep-together
 *   use the exact same "need" test as v2 ([PageMetrics.widowOrphanControl] gates them);
 * - an orphan line is pulled back by restoring both the line cursor and the page line count;
 * - oversized headings/lines are relaxed (still consume visible content) so no empty page or
 *   infinite loop is possible.
 *
 * [fastCountPages] / [ChapterLayout] in Pagination.kt remain the v2 test reference until the
 * production entry is switched by the later P tasks.
 */
class PageAssembler(private val metrics: PageMetrics) {
    private data class Placed(
        val block: Int,
        val line: Int,
        val yBefore: Float,
        val gap: Float,
        val lineHeight: Float,
    )

    fun assemble(blocks: List<PageBlock>): PageAssembly {
        val pages = ArrayList<PageSlice>()
        val placed = ArrayList<Placed>()
        var linesOnPage = 0
        var y = 0f
        var previousRole: PageBlockRole? = null

        fun emitPage() {
            if (placed.isEmpty()) return
            val first = placed.first()
            val last = placed.last()
            pages += PageSlice(
                pageIndex = pages.size,
                startBlock = first.block,
                startLine = first.line,
                endBlock = last.block,
                endLine = last.line,
                lineCount = placed.size,
                usedHeight = y,
            )
            placed.clear()
            linesOnPage = 0
            y = 0f
        }

        for (bi in blocks.indices) {
            val block = blocks[bi]
            if (block.lineCount <= 0) continue
            val lh = block.lineHeight ?: if (block.role == PageBlockRole.TITLE) {
                metrics.titleLineHeight
            } else {
                metrics.lineHeight
            }
            var li = 0
            while (li < block.lineCount) {
                val gap = when {
                    linesOnPage == 0 || li > 0 -> 0f
                    block.role == PageBlockRole.BODY && previousRole == PageBlockRole.TITLE ->
                        metrics.titleSpacingAfter
                    else -> block.spacingBefore ?: metrics.paragraphSpacing
                }
                if (shouldBreakBefore(blocks, bi, block, lh, li, linesOnPage, y, gap)) {
                    emitPage()
                    continue
                }
                if (linesOnPage > 0 && y + gap + lh > metrics.pageHeight + EPS) {
                    val remaining = block.lineCount - li
                    if (li > 0 && block.role == PageBlockRole.BODY && metrics.widowOrphanControl &&
                        linesOnPage >= 2 && remaining == 1 && placed.isNotEmpty()
                    ) {
                        // Pull the last placed line to the next page: restore cursor AND count.
                        val last = placed.removeAt(placed.lastIndex)
                        li--
                        linesOnPage--
                        y = last.yBefore
                    }
                    emitPage()
                    continue
                }
                val yBefore = y
                y += gap + lh
                placed += Placed(bi, li, yBefore, gap, lh)
                linesOnPage++
                li++
            }
            previousRole = block.role
        }
        emitPage()
        val breakpoints = pages.drop(1).map { PageBreakpoint(it.startBlock, it.startLine) }
        return PageAssembly(pages, pages.sumOf { it.lineCount }, breakpoints)
    }

    fun countPages(blocks: List<PageBlock>): Int = assemble(blocks).pageCount

    private fun shouldBreakBefore(
        blocks: List<PageBlock>,
        blockIndex: Int,
        block: PageBlock,
        lineHeight: Float,
        lineIndexInBlock: Int,
        linesOnPage: Int,
        y: Float,
        gap: Float,
    ): Boolean {
        if (!metrics.widowOrphanControl || linesOnPage <= 0 || lineIndexInBlock != 0) return false
        val need = when {
            block.role == PageBlockRole.TITLE && hasFollowingContent(blocks, blockIndex) ->
                block.lineCount * lineHeight + metrics.titleSpacingAfter + metrics.lineHeight
            block.role == PageBlockRole.BODY && block.lineCount == 3 -> 3f * lineHeight
            block.role == PageBlockRole.BODY && block.lineCount >= 2 -> 2f * lineHeight
            else -> return false
        }
        return y + gap + need > metrics.pageHeight + PAGE_ASSEMBLY_EPS &&
            need <= metrics.pageHeight + PAGE_ASSEMBLY_EPS
    }

    private fun hasFollowingContent(blocks: List<PageBlock>, blockIndex: Int): Boolean {
        for (i in blockIndex + 1 until blocks.size) {
            if (blocks[i].lineCount > 0) return true
        }
        return false
    }

    private companion object {
        const val PAGE_ASSEMBLY_EPS = 0.01f
    }
}
