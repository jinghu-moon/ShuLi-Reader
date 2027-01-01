package reader.layout

/** N01 source-coordinate primitives independent of chapter/page/typography. */
enum class AnchorAffinity { Before, After }

data class SourceRange(val start: Long, val endExclusive: Long) {
    init {
        require(start >= 0L) { "Source range start must be non-negative" }
        require(endExclusive >= start) { "Source range end must not precede start" }
    }

    val length: Long get() = endExclusive - start
    val isEmpty: Boolean get() = endExclusive == start

    fun contains(offset: Long): Boolean = offset >= start && offset < endExclusive
}

data class TextAnchor(
    val bookId: String,
    val textRevision: Long,
    val utf16: Long,
    val affinity: AnchorAffinity = AnchorAffinity.After,
) {
    init {
        require(bookId.isNotBlank()) { "Text anchor requires a book id" }
        require(textRevision >= 0L) { "Text anchor revision must be non-negative" }
        require(utf16 >= 0L) { "Text anchor offset must be non-negative" }
    }

    fun shiftedBy(delta: Long): TextAnchor =
        copy(utf16 = (utf16 + delta).coerceAtLeast(0L))
}

data class ChapterSpan(val chapterId: String, val range: SourceRange)

data class LocatedSource(
    val chapterIndex: Int,
    val chapterId: String,
    val charOffset: Long,
    val globalOffset: Long,
)

/**
 * N01 v2-compatible adapter: chapter boundaries can change freely, while the global
 * UTF-16 coordinate of unchanged text and every anchor stays identical.
 */
class SourceAnchorIndex(val spans: List<ChapterSpan>) {
    init {
        require(spans.isNotEmpty()) { "At least one chapter span is required" }
        for (i in spans.indices) {
            require(spans[i].chapterId.isNotBlank()) { "Chapter id must not be blank" }
            if (i == 0) require(spans[i].range.start == 0L) { "First chapter must start at zero" }
            else require(spans[i].range.start == spans[i - 1].range.endExclusive) {
                "Chapter spans must be contiguous and non-overlapping"
            }
        }
    }

    val totalLength: Long get() = spans.last().range.endExclusive

    fun globalOffset(chapterIndex: Int, charOffset: Long): Long {
        require(chapterIndex in spans.indices) { "Chapter index out of range: $chapterIndex" }
        val span = spans[chapterIndex]
        require(charOffset in 0L..span.range.length) {
            "Chapter offset $charOffset out of range 0..${span.range.length}"
        }
        return span.range.start + charOffset
    }

    fun locate(globalOffset: Long): LocatedSource? {
        if (globalOffset < 0L || globalOffset >= totalLength) return null
        var low = 0
        var high = spans.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val span = spans[mid]
            when {
                globalOffset < span.range.start -> high = mid - 1
                globalOffset >= span.range.endExclusive -> low = mid + 1
                else -> return LocatedSource(
                    chapterIndex = mid,
                    chapterId = span.chapterId,
                    charOffset = globalOffset - span.range.start,
                    globalOffset = globalOffset,
                )
            }
        }
        return null
    }
}
