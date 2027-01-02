package reader.layout

data class CrossChapterKey(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
)

/** A committed reader frame on an exact chapter page (chapter-local source offsets). */
data class CrossChapterFrame(
    val chapterOrder: Int,
    val chapterId: String,
    val pageIndex: Long,
    val pageStart: Int,
    val pageEnd: Int,
    val percent: Double,
    val anchorUtf16: Int,
    val exact: Boolean = true,
)

data class CrossChapterTailRequest(
    val token: Long,
    val previousChapterOrder: Int,
    val previousChapterId: String,
)

data class CrossChapterTailResult(
    val token: Long,
    val previousFrame: CrossChapterFrame?,
    val scannedLines: Long,
    val elapsedMs: Long,
    val fromCache: Boolean,
    val error: String? = null,
)

sealed class CrossChapterOutcome {
    data class Immediate(val frame: CrossChapterFrame) : CrossChapterOutcome()
    data class Pending(val request: CrossChapterTailRequest, val keptFrame: CrossChapterFrame) : CrossChapterOutcome()
    data class Unavailable(val reason: String) : CrossChapterOutcome()
}

/**
 * Provider for cross-chapter boundaries and *exact* chapter tails. [knownChapterTail] must only
 * return an exact last page (cache/checkpoint/summary). Otherwise [requestChapterTail] starts a
 * real forward scan asynchronously; the session never invents a last page by reverse-fitting a
 * screen, and [cancel] must stop the scan without turning it into a "jump to book start".
 */
interface CrossChapterTailSource {
    fun previousChapterOrder(order: Int): Int?
    fun nextChapterFirstPageIfAtLast(page: CrossChapterFrame): CrossChapterFrame?
    fun knownChapterTail(order: Int): CrossChapterFrame?
    fun requestChapterTail(order: Int, key: CrossChapterKey, token: Long, callback: (CrossChapterTailResult) -> Unit)
    fun cancel(token: Long)
}

/**
 * P07 cross-chapter back session. Starting from a chapter's first page, [previousPage] either
 * returns the previous chapter's exact last page immediately (tail already known) or starts an
 * exact forward scan and keeps the old frame/progress while it runs. Completion commits only the
 * matching request; cancel and retarget preserve the old frame/progress and stale completions
 * are ignored. [nextPage] from a last page moves to the next chapter's first page.
 */
class CrossChapterBackSession(
    val key: CrossChapterKey,
    private val source: CrossChapterTailSource,
    initialFrame: CrossChapterFrame,
) {
    var currentFrame: CrossChapterFrame = initialFrame
        private set

    var pending: CrossChapterTailRequest? = null
        private set

    var lastScan: CrossChapterTailResult? = null
        private set

    var cancelledRequests: Long = 0L
        private set
    var staleResultsIgnored: Long = 0L
        private set

    private var nextToken = 0L

    /** Persistable progress: the committed frame only; never a pending/approximate page. */
    fun persistablePosition(): Pair<Int, Int> = currentFrame.chapterOrder to currentFrame.anchorUtf16

    fun percent(): Double = currentFrame.percent

    fun previousPage(): CrossChapterOutcome {
        val current = currentFrame
        if (current.pageIndex != 0L) {
            return CrossChapterOutcome.Unavailable("previous chapter is only requested from a chapter's first page")
        }
        val prevOrder = source.previousChapterOrder(current.chapterOrder)
            ?: return CrossChapterOutcome.Unavailable("no previous chapter")
        val known = source.knownChapterTail(prevOrder)
        if (known != null) {
            pending?.let { source.cancel(it.token) }
            pending = null
            currentFrame = known
            lastScan = CrossChapterTailResult(-1L, known, 0L, 0L, fromCache = true)
            return CrossChapterOutcome.Immediate(known)
        }
        pending?.let {
            source.cancel(it.token)
            cancelledRequests++
        }
        val token = ++nextToken
        val request = CrossChapterTailRequest(token, prevOrder, "chapter-$prevOrder")
        pending = request
        // The old frame and its progress stay untouched until an exact tail result arrives.
        source.requestChapterTail(prevOrder, key, token) { result -> onTailResult(result) }
        return CrossChapterOutcome.Pending(request, current)
    }

    fun nextPage(): CrossChapterOutcome {
        val next = source.nextChapterFirstPageIfAtLast(currentFrame)
            ?: return CrossChapterOutcome.Unavailable("not at a known chapter last page")
        pending?.let { source.cancel(it.token) }
        pending = null
        currentFrame = next
        return CrossChapterOutcome.Immediate(next)
    }

    /** Cancel the in-flight exact tail scan; keep the current frame and progress untouched. */
    fun cancelPending(): Boolean {
        val request = pending ?: return false
        source.cancel(request.token)
        cancelledRequests++
        pending = null
        return true
    }

    /** Explicitly move/retarget (e.g. user navigation while a scan is in flight). */
    fun retarget(frame: CrossChapterFrame) {
        pending?.let {
            source.cancel(it.token)
            cancelledRequests++
        }
        pending = null
        currentFrame = frame
    }

    private fun onTailResult(result: CrossChapterTailResult) {
        val request = pending
        if (request == null || request.token != result.token) {
            staleResultsIgnored++
            return
        }
        pending = null
        lastScan = result
        if (result.error != null) return
        val frame = result.previousFrame ?: return
        if (!frame.exact) return
        currentFrame = frame
    }

}
