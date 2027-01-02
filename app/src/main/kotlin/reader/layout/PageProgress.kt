package reader.layout

/** 1-based global page located in a chapter; [pageInChapter] is 0-based. */
data class PageLocation(val chapterIndex: Int, val pageInChapter: Long)

/** A local chapter page result that never pretends to be an exact global page. */
data class LocalPageProgress(
    val chapterIndex: Int,
    val pageInChapter: Long,
    val chapterPageCount: Long,
    /** 1-based page within the chapter. */
    val chapterPageNumber: Long,
    val chapterPercent: Double,
    val globalPage: Long?,
    val globalExact: Boolean,
    val totalPages: Long?,
)

/**
 * H02 prefix sums with holes and reverse lookup (06 §5.1).
 *
 * Each chapter's page count is either known (including a known zero-page chapter, `0L`) or
 * unknown (`null`). Unknown is never stored as zero. Prefix sums are Long and guarded against
 * overflow; a prefix after an unknown/overflow chapter stays unknown. Known prefix sums and a
 * known chapter page count are sufficient to publish an exact global page number of the current
 * chapter even while later chapters (or the total) are still unknown. Reverse lookup skips
 * zero-page chapters and never places a global page into a hole.
 */
class PageProgressIndex(initialCounts: List<Long?>) {
    private val counts: MutableList<Long?> = initialCounts.toMutableList()
    private var prefix: LongArray = LongArray(0)
    private var prefixKnown: BooleanArray = BooleanArray(0)
    private var maxKnownPrefix: Int = 0

    init {
        require(initialCounts.all { it == null || it >= 0L }) { "chapter page count must be non-negative or unknown" }
        rebuild()
    }

    val chapterCount: Int get() = counts.size

    /** True only when every chapter count is known and no Long prefix overflow occurred. */
    val isComplete: Boolean get() = prefixKnown[counts.size]

    /** Exact total pages, or null when any chapter is unknown or a prefix overflowed. */
    val totalPages: Long? get() = if (prefixKnown[counts.size]) prefix[counts.size] else null

    fun chapterCount(chapter: Int): Long? = counts.getOrNull(chapter)

    fun isChapterKnown(chapter: Int): Boolean =
        chapter in counts.indices && counts[chapter] != null

    /** Sum of page counts of chapters [0, chapter), or null if any preceding count is unknown/overflowed. */
    fun prefixBefore(chapter: Int): Long? {
        require(chapter in 0..counts.size) { "chapter index out of range: $chapter" }
        return if (prefixKnown[chapter]) prefix[chapter] else null
    }

    fun setChapterCount(chapter: Int, pages: Long?) {
        require(chapter in counts.indices) { "chapter index out of range: $chapter" }
        require(pages == null || pages >= 0L) { "page count must be non-negative or unknown" }
        counts[chapter] = pages
        rebuild()
    }

    /**
     * Exact 1-based global page of [chapter] page [pageInChapter], or null when the chapter
     * count is unknown, the page is out of range, a preceding prefix has a hole/overflow, or
     * the addition itself would overflow Long.
     */
    fun globalPageOf(chapter: Int, pageInChapter: Long): Long? {
        if (chapter !in counts.indices || pageInChapter < 0L) return null
        val count = counts[chapter] ?: return null
        if (pageInChapter >= count) return null
        if (!prefixKnown[chapter]) return null
        return try {
            Math.addExact(prefix[chapter], Math.addExact(pageInChapter, 1L))
        } catch (_: ArithmeticException) {
            null
        }
    }

    /**
     * Reverse lookup of a 1-based global page. Zero-page chapters are skipped; pages in an
     * unknown chapter or after a prefix hole return null (never mapped into a hole).
     */
    fun locateGlobalPage(globalPage: Long): PageLocation? {
        if (globalPage < 1L) return null
        val target = globalPage - 1L
        var lo = 0
        var hi = maxKnownPrefix
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (prefix[mid] <= target) lo = mid else hi = mid - 1
        }
        val candidate = lo
        if (candidate >= counts.size) return null
        val count = counts[candidate] ?: return null
        if (count <= 0L) return null
        val page = target - prefix[candidate]
        if (page < 0L || page >= count) return null
        return PageLocation(candidate, page)
    }

    /**
     * Local chapter page information. It is available whenever the chapter's own page count
     * is known, even if an earlier unknown chapter makes the global page inexact.
     */
    fun localPageProgress(chapter: Int, pageInChapter: Long): LocalPageProgress? {
        if (chapter !in counts.indices || pageInChapter < 0L) return null
        val count = counts[chapter] ?: return null
        if (count <= 0L || pageInChapter >= count) return null
        val global = globalPageOf(chapter, pageInChapter)
        return LocalPageProgress(
            chapterIndex = chapter,
            pageInChapter = pageInChapter,
            chapterPageCount = count,
            chapterPageNumber = pageInChapter + 1L,
            chapterPercent = (pageInChapter + 1L).toDouble() / count.toDouble(),
            globalPage = global,
            globalExact = global != null,
            totalPages = totalPages,
        )
    }

    private fun rebuild() {
        val n = counts.size
        prefix = LongArray(n + 1)
        prefixKnown = BooleanArray(n + 1)
        prefixKnown[0] = true
        prefix[0] = 0L
        maxKnownPrefix = 0
        for (i in 1..n) {
            if (!prefixKnown[i - 1]) break
            val count = counts[i - 1] ?: break
            val sum = try {
                Math.addExact(prefix[i - 1], count)
            } catch (_: ArithmeticException) {
                break
            }
            prefix[i] = sum
            prefixKnown[i] = true
            maxKnownPrefix = i
        }
    }
}
