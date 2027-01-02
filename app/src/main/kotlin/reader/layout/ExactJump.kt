package reader.layout

import kotlin.math.floor

/**
 * H06 exact whole-book jump (06 §5.1) — a pure JVM controller with no threads of its own.
 *
 * The jump first binary-searches the already exact prefix (H02 [PageProgressIndex]):
 *  - a target inside an uncounted prefix keeps the current visible page and submits only the
 *    missing prefix chapters to the H04 [PaginationScheduler] with [PageDemandKind.TARGET_PREFIX]
 *    (same-key demands merge, batches never commit, pause/background/import-seal are H04 policy);
 *  - once the prefix is exact, the chapter is located by binary reverse lookup (zero-page chapters
 *    skipped) and the chapter's page starts are taken from the P04 replay provider (cache or async
 *    replay), then committed exactly once;
 *  - a target beyond the exact/real total is rejected explicitly, never clamped to a previous page;
 *  - every completion is checked against the request token (job id, replay token, key); cancel,
 *    a newer request or a book/text/structure/layout key change keeps the visible page/anchor and
 *    writes no history.
 *
 * A slider drag locks its semantics at [dragStart]: the exact total (or its absence) and the
 * drag session id are frozen, so background counting that finishes mid-gesture cannot move the
 * dragged target and never writes history; only [dragRelease] resolves the target and, after the
 * page is exact, appends exactly one history entry.
 *
 * [onSchedulerTick] is the deterministic executor/clock: it runs one H04 tick and records the
 * logical tick number used in history entries. Time is never read from a wall clock.
 */

/** Identity of one exact-jump context: switching book, text, structure or layout expires work. */
data class ExactJumpKey(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
) {
    fun pageCountKey(chapterId: String): PageCountKey =
        PageCountKey(bookId, textRevision, structureRevision, layoutKey, chapterId)
}

/**
 * A committed exact page. [pageStart]/[pageEnd]/[anchorUtf16] are chapter-local UTF-16 offsets,
 * like P04 page starts. [globalPage] is the exact 1-based whole-book page (null only for a frame
 * restored without an exact prefix); [totalPages] is the exact total snapshot at commit time.
 */
data class ExactJumpPage(
    val chapterIndex: Int,
    val chapterId: String,
    val pageInChapter: Long,
    val pageStart: Int,
    val pageEnd: Int,
    val chapterPageCount: Long,
    val globalPage: Long?,
    val totalPages: Long? = null,
    val anchorUtf16: Int = pageStart,
) {
    init {
        require(chapterIndex >= 0) { "chapterIndex must be non-negative: $chapterIndex" }
        require(chapterId.isNotBlank()) { "chapterId must not be blank" }
        require(pageInChapter >= 0L) { "pageInChapter must be non-negative: $pageInChapter" }
        require(chapterPageCount > pageInChapter) {
            "page $pageInChapter is outside chapter count $chapterPageCount"
        }
        require(pageStart >= 0 && pageEnd >= pageStart) { "invalid page range [$pageStart, $pageEnd)" }
        require(globalPage == null || globalPage >= 1L) { "global page must be 1-based: $globalPage" }
        require(totalPages == null || totalPages >= 0L) { "total pages must be non-negative: $totalPages" }
        require(anchorUtf16 in pageStart..pageEnd) { "anchor $anchorUtf16 outside [$pageStart, $pageEnd]" }
    }

    /** 1-based page number within the chapter. */
    val chapterPageNumber: Long get() = pageInChapter + 1L
}

/** What caused a successful jump. Every commit appends exactly one history entry. */
enum class ExactJumpTrigger { DIRECT, DRAG_RELEASE }

/** One committed jump. [logicalTick] is the deterministic scheduler tick, not wall-clock time. */
data class ExactJumpHistoryEntry(
    val sequence: Int,
    val requestId: Long,
    val trigger: ExactJumpTrigger,
    val targetGlobalPage: Long,
    val chapterIndex: Int,
    val chapterId: String,
    val pageInChapter: Long,
    val pageStart: Int,
    val anchorUtf16: Int,
    val logicalTick: Long,
)

/**
 * Locked drag preview. [lockedTotalPages] is the exact total seen at [ExactJumpController.dragStart]
 * (null when the total was still unknown). When it is non-null, [targetGlobalPage] is fixed by the
 * locked total and the ratio (`1 + floor(ratio * (total - 1) + 0.5)`); when it is null the preview
 * never invents a global target while the user drags, even if the total becomes known mid-gesture.
 */
data class ExactJumpDragPreview(
    val dragId: Long,
    val key: ExactJumpKey,
    val ratio: Double,
    val lockedTotalPages: Long?,
    val targetGlobalPage: Long?,
) {
    val hasExactTarget: Boolean get() = targetGlobalPage != null
}

enum class ExactJumpPhase { WAITING_FOR_PREFIX, WAITING_FOR_PAGE }

/** An in-flight jump. [requestId] is the session/request token checked by every completion. */
data class ExactJumpRequest(
    val requestId: Long,
    val targetGlobalPage: Long,
    val trigger: ExactJumpTrigger,
    val phase: ExactJumpPhase,
    val countingChapterIndex: Int? = null,
    val countingJobId: Long? = null,
    val chapterIndex: Int? = null,
    val pageInChapter: Long? = null,
    val replayToken: Long? = null,
)

enum class ExactJumpRejectReason {
    /** `g < 1`: the target is not a 1-based page. */
    INVALID_TARGET,

    /** The target is beyond the exact total or the real total discovered by counting. */
    OUT_OF_RANGE,

    /** A Long prefix overflow prevents an exact global page for the requested target. */
    OVERFLOW,

    /** A drag released while the total was still unknown, so the ratio cannot be resolved exactly. */
    TOTAL_UNKNOWN,

    /** `dragRelease` without an active drag. */
    NO_ACTIVE_DRAG,

    /** A counting job finished without an exact chapter page count. */
    COUNT_FAILED,

    /** The replayed page starts did not match the exact chapter page count/index/target. */
    REPLAY_FAILED,
}

sealed class ExactJumpOutcome {
    /** A single committed page (exactly one history entry). */
    data class Committed(
        val page: ExactJumpPage,
        val requestId: Long,
        val historySize: Int,
    ) : ExactJumpOutcome()

    /** The visible page is kept while missing prefix/replay work runs. */
    data class Pending(
        val request: ExactJumpRequest,
        val keptPage: ExactJumpPage,
    ) : ExactJumpOutcome()

    /** Explicit feedback; the visible page and history are unchanged. */
    data class Rejected(
        val reason: ExactJumpRejectReason,
        val message: String,
        val keptPage: ExactJumpPage,
        val targetGlobalPage: Long? = null,
    ) : ExactJumpOutcome()
}

/** Chapter-local exact page starts (P04 page starts) for one chapter. */
data class ExactJumpChapterPages(
    val chapterIndex: Int,
    val pageStarts: List<Int>,
    val chapterEnd: Int,
) {
    init {
        require(chapterIndex >= 0) { "chapterIndex must be non-negative: $chapterIndex" }
        require(chapterEnd >= 0) { "chapterEnd must be non-negative: $chapterEnd" }
        require(pageStarts.all { it in 0..chapterEnd }) { "page start outside chapter [0, $chapterEnd]" }
        require(pageStarts.zipWithNext().all { (a, b) -> a < b }) { "page starts must be strictly ascending" }
        require(pageStarts.isEmpty() || pageStarts.last() < chapterEnd) {
            "last page must own a non-empty range"
        }
    }

    val pageCount: Long get() = pageStarts.size.toLong()

    fun pageStart(pageInChapter: Long): Int? {
        if (pageInChapter < 0L || pageInChapter >= pageStarts.size.toLong()) return null
        return pageStarts[pageInChapter.toInt()]
    }

    fun pageEnd(pageInChapter: Long): Int? {
        if (pageInChapter < 0L || pageInChapter >= pageStarts.size.toLong()) return null
        val index = pageInChapter.toInt()
        return if (index + 1 < pageStarts.size) pageStarts[index + 1] else chapterEnd
    }
}

data class ExactJumpReplayRequest(
    val token: Long,
    val chapterIndex: Int,
    val chapterId: String,
    val pageInChapter: Long,
)

data class ExactJumpReplayResult(
    val token: Long,
    val chapterIndex: Int,
    val pages: ExactJumpChapterPages?,
    val error: String? = null,
)

/** Reverse lookup of a known global page to its chapter-local source range. */
data class ExactJumpSourceLocation(
    val chapterIndex: Int,
    val chapterId: String,
    val pageInChapter: Long,
    val pageStart: Int,
    val pageEnd: Int,
    val globalPage: Long,
)

/**
 * Provider boundary for H06. Counting work is handed to the H04 [PaginationScheduler]; exact
 * chapter page starts come from a synchronous cache or an asynchronous P04 replay. Implementations
 * must not start UI work on their own: the controller drives counting through
 * [PaginationScheduler.runTick] and receives replay completions through the callback (which may be
 * invoked synchronously from [requestPageStarts]).
 */
interface ExactJumpPageSource {
    /** Work allocation for an H04 counting job of one chapter key. */
    fun countWork(key: PageCountKey): PageCountWork

    /** Exact chapter page count after a counting job for [key] completed; null if counting failed. */
    fun countedChapterPageCount(key: PageCountKey): Long?

    /** Exact page starts already known from cache/summary, or null when a replay is required. */
    fun cachedPageStarts(chapterIndex: Int): ExactJumpChapterPages? = null

    /** Start (or resolve inline) a P04 replay for the page starts of one chapter. */
    fun requestPageStarts(
        request: ExactJumpReplayRequest,
        key: ExactJumpKey,
        callback: (ExactJumpReplayResult) -> Unit,
    )

    /** Stop an in-flight replay; late callbacks are ignored by the controller's token check. */
    fun cancelPageStarts(token: Long) {}
}

/**
 * H06 exact-jump controller. Confined to one caller/thread: no real threads, timers or wall clock
 * are used. [onSchedulerTick] is the deterministic executor, [onJobCompleted] and the replay
 * callback are the completion entry points. The controller never writes a page or history entry
 * from prefix batches, progress ticks or stale tokens.
 */
class ExactJumpController(
    initialKey: ExactJumpKey,
    chapterIds: List<String>,
    initialCounts: List<Long?>,
    initialPage: ExactJumpPage,
    private val pageSource: ExactJumpPageSource,
    cpuBudgetPerTick: Int = 8,
    ioBudgetPerTick: Int = 8,
) {
    init {
        require(chapterIds.isNotEmpty()) { "at least one chapter is required" }
        require(initialCounts.size == chapterIds.size) { "initialCounts must match chapterIds" }
        require(initialPage.chapterIndex in chapterIds.indices) { "initial page chapter out of range" }
        require(initialPage.chapterId == chapterIds[initialPage.chapterIndex]) {
            "initial page chapter id does not match chapterIds"
        }
        require(cpuBudgetPerTick >= 0 && ioBudgetPerTick >= 0) { "budgets must not be negative" }
    }

    var key: ExactJumpKey = initialKey
        private set
    private var chapters: List<String> = chapterIds.toList()
    private var index: PageProgressIndex = PageProgressIndex(initialCounts)

    var currentPage: ExactJumpPage = initialPage
        private set

    /** Exact 1-based current page, or null when no exact prefix reaches the current chapter. */
    val currentGlobalPage: Long?
        get() = currentPage.globalPage ?: index.globalPageOf(currentPage.chapterIndex, currentPage.pageInChapter)

    /** 0-based page index inside the current chapter. */
    val currentChapterPage: Long get() = currentPage.pageInChapter

    /** 1-based page number inside the current chapter. */
    val currentChapterPageNumber: Long get() = currentPage.pageInChapter + 1L

    /** Visible anchor (chapter-local UTF-16 offset) of the committed page; never a pending target. */
    val currentAnchorUtf16: Int get() = currentPage.anchorUtf16

    private val historyEntries = ArrayList<ExactJumpHistoryEntry>()

    /** Committed jump log; one entry per successful jump (direct, drag release or reread). */
    val history: List<ExactJumpHistoryEntry> get() = historyEntries.toList()
    val historyCount: Int get() = historyEntries.size

    var pendingRequest: ExactJumpRequest? = null
        private set
    var lastOutcome: ExactJumpOutcome? = null
        private set
    var lastDragPreview: ExactJumpDragPreview? = null
        private set
    val dragging: Boolean get() = drag != null

    /** Deterministic logical clock: incremented once per [onSchedulerTick]. */
    var logicalTick: Long = 0L
        private set
    var cancelledRequests: Long = 0L
        private set
    var committedJumps: Long = 0L
        private set
    var staleJobCompletionsIgnored: Long = 0L
        private set
    var staleReplayResultsIgnored: Long = 0L
        private set

    val chapterCount: Int get() = chapters.size

    /** True only when every chapter page count is known and no Long prefix overflow occurred. */
    val isTotalExact: Boolean get() = index.isComplete

    /** Exact total pages, or null while any chapter is uncounted or a prefix overflowed. */
    val totalPages: Long? get() = index.totalPages

    private var nextRequestId = 0L
    private var nextDragId = 0L
    private var drag: DragState? = null

    /** Jobs whose result was already absorbed, so a duplicate/late callback cannot apply twice. */
    private val absorbedJobs = HashSet<Long>()

    private val scheduler = PaginationScheduler(
        cpuBudgetPerTick = cpuBudgetPerTick,
        ioBudgetPerTick = ioBudgetPerTick,
        workFactory = { demandKey -> pageSource.countWork(demandKey) },
        isChapterComplete = { demandKey ->
            demandKey.matchesKey(key) &&
                chapterIndexOf(demandKey.chapterId)?.let { index.isChapterKnown(it) } == true
        },
    )

    private sealed class JumpPlan {
        data class Known(val location: PageLocation) : JumpPlan()
        data class NeedCount(val chapterIndex: Int) : JumpPlan()
        data class Reject(val reason: ExactJumpRejectReason, val message: String) : JumpPlan()
    }

    private data class DragState(
        val dragId: Long,
        val key: ExactJumpKey,
        /** Exact total at dragStart, or null when unknown then; never refreshed during the gesture. */
        val totalAtStart: Long?,
        val ratio: Double,
    )

    // ------------------------------------------------------------------ read-only queries

    fun knownChapterCount(chapterIndex: Int): Long? = index.chapterCount(chapterIndex)

    /** Binary reverse lookup of a 1-based global page in the exact prefix; zero-page chapters skipped. */
    fun locateGlobalPage(globalPage: Long): PageLocation? = index.locateGlobalPage(globalPage)

    /** Exact 1-based global page of a chapter page, or null when its prefix/own count is unknown. */
    fun globalPageOf(chapterIndex: Int, pageInChapter: Long): Long? =
        index.globalPageOf(chapterIndex, pageInChapter)

    /** Exact reverse lookup page -> chapter-local source range, using only already-known data. */
    fun sourceLocationOf(globalPage: Long): ExactJumpSourceLocation? {
        val location = index.locateGlobalPage(globalPage) ?: return null
        val pages = pageSource.cachedPageStarts(location.chapterIndex) ?: return null
        if (pages.chapterIndex != location.chapterIndex) return null
        val count = index.chapterCount(location.chapterIndex) ?: return null
        if (pages.pageStarts.size.toLong() != count) return null
        val start = pages.pageStart(location.pageInChapter) ?: return null
        val end = pages.pageEnd(location.pageInChapter) ?: return null
        return ExactJumpSourceLocation(
            chapterIndex = location.chapterIndex,
            chapterId = chapters[location.chapterIndex],
            pageInChapter = location.pageInChapter,
            pageStart = start,
            pageEnd = end,
            globalPage = globalPage,
        )
    }

    /** Exact reverse lookup chapter-local source offset -> 1-based global page, or null if unknown. */
    fun globalPageAtSource(chapterIndex: Int, sourceOffset: Int): Long? {
        if (chapterIndex !in chapters.indices || sourceOffset < 0) return null
        val pages = pageSource.cachedPageStarts(chapterIndex) ?: return null
        if (pages.chapterIndex != chapterIndex) return null
        val count = index.chapterCount(chapterIndex) ?: return null
        if (pages.pageStarts.size.toLong() != count) return null
        if (sourceOffset >= pages.chapterEnd) return null
        var lo = 0
        var hi = pages.pageStarts.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (pages.pageStarts[mid] <= sourceOffset) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (found < 0) return null
        val end = pages.pageEnd(found.toLong()) ?: return null
        if (sourceOffset >= end) return null
        return index.globalPageOf(chapterIndex, found.toLong())
    }

    // ------------------------------------------------------------------ scheduler / H04 bridge

    /** The H04 job currently counted for the pending jump, if any. */
    fun pendingJob(): PageCountJob? = pendingRequest?.countingJobId?.let { scheduler.job(it) }

    /** Snapshot of all H04 jobs (pending jump prefix and background/seal work). */
    fun schedulerJobs(): List<PageCountJob> = scheduler.jobs()

    /** Pause only the pending jump's prefix job; the visible page and any replay stay untouched. */
    fun pausePrefixCounting(reason: String = "user pause"): Boolean =
        pendingRequest?.countingJobId?.let { scheduler.pause(it, reason) } ?: false

    fun resumePrefixCounting(): Boolean =
        pendingRequest?.countingJobId?.let { scheduler.resume(it) } ?: false

    /** H04 background policy: counts pause in background, page/jump submission never blocks. */
    fun setBackground(backgrounded: Boolean) {
        scheduler.setBackground(backgrounded)
    }

    /**
     * H04 import-seal policy for other consumers of this controller: schedule all still-unknown
     * chapters as REMAINING_CHAPTERS background work. A pending jump's TARGET_PREFIX job for the
     * same key is merged with (and keeps priority over) the seal demand. This is never called by a
     * jump itself: a jump counts only the prefix it needs.
     */
    fun scheduleRemainingAfterSeal(): List<PageRequestResult> {
        val missing = (0 until chapters.size)
            .filter { !index.isChapterKnown(it) }
            .map { chapter ->
                PageCountKey(key.bookId, key.textRevision, key.structureRevision, key.layoutKey, chapters[chapter])
            }
        return scheduler.onImportSealed(key.bookId, missing)
    }

    /**
     * Run one H04 tick (one deterministic executor step) and absorb every job it completed. Only
     * the pending jump's own job completion can move it to page resolution/commit; a batch that
     * merely executed inside the tick never commits and never writes history.
     */
    fun onSchedulerTick(): SchedulerTickResult {
        logicalTick++
        val tick = scheduler.runTick()
        for (jobId in tick.completedJobIds) {
            onJobCompleted(jobId)
        }
        return tick
    }

    /**
     * Absorb a completed counting job exactly once. Jobs of an old key, cancelled jobs and
     * duplicate/already-absorbed completions are ignored as stale. A completed job's exact chapter
     * page count is recorded in the H02 index; only when it is the pending jump's own job does the
     * jump advance (locate -> replay -> commit, or explicit rejection).
     */
    fun onJobCompleted(jobId: Long): Boolean {
        if (!absorbedJobs.add(jobId)) {
            staleJobCompletionsIgnored++
            return false
        }
        val job = scheduler.job(jobId)
        if (job == null || job.state != PageJobState.COMPLETED) {
            absorbedJobs.remove(jobId)
            staleJobCompletionsIgnored++
            return false
        }
        if (!job.key.matchesKey(key)) {
            staleJobCompletionsIgnored++
            return false
        }
        val chapterIndex = chapterIndexOf(job.key.chapterId)
        if (chapterIndex == null) {
            staleJobCompletionsIgnored++
            return false
        }
        val countedPages = pageSource.countedChapterPageCount(job.key)
        if (countedPages == null || countedPages < 0L) {
            val pending = pendingRequest
            if (pending != null && pending.countingJobId == jobId) {
                failPending(pending, ExactJumpRejectReason.COUNT_FAILED, "计页任务完成但没有返回精确章页数")
            }
            return false
        }
        // Exact chapter facts are recorded even when a newer request no longer waits for this job;
        // the jump itself advances only for its own job token.
        index.setChapterCount(chapterIndex, countedPages)
        val pending = pendingRequest
        if (pending != null && pending.countingJobId == jobId) {
            advance(pending)
        }
        return true
    }

    // ------------------------------------------------------------------ jumping

    /**
     * Jump to 1-based whole-book page [target]. An invalid/out-of-range target returns
     * [ExactJumpOutcome.Rejected] and leaves the page/history untouched. A target in an uncounted
     * prefix returns Pending and counts only the prefix it needs; a target in the exact prefix (or
     * the exact last page) returns Committed once the page starts are available (cache/inline), or
     * Pending until the replay callback commits exactly once.
     */
    fun jumpToGlobalPage(target: Long): ExactJumpOutcome {
        cancelDragInternal() // an explicit navigation supersedes any drag gesture without committing it
        return performRequest(target, ExactJumpTrigger.DIRECT)
    }

    /**
     * Cancel the pending jump (prefix job and/or chapter replay) and any drag. The current page,
     * visible anchor and history stay untouched; late job/replay callbacks become stale.
     * Returns true if there was something to cancel.
     */
    fun cancel(): Boolean {
        var cancelled = false
        if (drag != null) {
            cancelDragInternal()
            cancelled = true
        }
        val pending = pendingRequest
        if (pending != null) {
            pendingRequest = null
            cancelledRequests++
            cancelled = true
            when (pending.phase) {
                ExactJumpPhase.WAITING_FOR_PREFIX ->
                    pending.countingJobId?.let { cancelJumpJob(it, "exact-jump cancelled") }
                ExactJumpPhase.WAITING_FOR_PAGE ->
                    pending.replayToken?.let { pageSource.cancelPageStarts(it) }
            }
        }
        return cancelled
    }

    fun clearHistory() {
        historyEntries.clear()
    }

    /**
     * Switch book/text/structure/layout context. All non-terminal scheduler jobs of the old key,
     * the pending replay and any drag are cancelled/expired; late callbacks from the old key are
     * stale. [currentPage] is kept as the old visible frame unless [anchorPage] supplies the page
     * already anchored in the new context. [counts] defaults to the previous per-chapter counts.
     */
    fun switchKey(
        newKey: ExactJumpKey,
        chapterIds: List<String> = chapters,
        counts: List<Long?> = List(chapterIds.size) { index.chapterCount(it) },
        anchorPage: ExactJumpPage? = null,
    ) {
        require(chapterIds.isNotEmpty()) { "at least one chapter is required" }
        require(counts.size == chapterIds.size) { "counts must match chapterIds" }
        cancelDragInternal()
        pendingRequest?.let { pending ->
            when (pending.phase) {
                ExactJumpPhase.WAITING_FOR_PAGE ->
                    pending.replayToken?.let { pageSource.cancelPageStarts(it) }
                ExactJumpPhase.WAITING_FOR_PREFIX ->
                    pending.countingJobId?.let { cancelJumpJob(it, "exact-jump key changed") }
            }
        }
        pendingRequest = null
        for (job in scheduler.jobs()) {
            if (job.state == PageJobState.COMPLETED || job.state == PageJobState.CANCELLED) continue
            if (!job.key.matchesKey(newKey)) scheduler.cancel(job.id, "exact-jump key changed")
        }
        key = newKey
        chapters = chapterIds.toList()
        index = PageProgressIndex(counts)
        if (anchorPage != null) {
            require(anchorPage.chapterIndex in chapters.indices) { "anchor page chapter out of range" }
            require(anchorPage.chapterId == chapters[anchorPage.chapterIndex]) {
                "anchor page chapter id does not match chapterIds"
            }
            currentPage = anchorPage
        }
    }

    // ------------------------------------------------------------------ drag (ratio semantics locked)

    /**
     * Start a drag gesture. The pending jump (if any) is superseded without committing, the drag
     * session id is assigned and the exact total (or its absence) is frozen for the whole gesture.
     */
    fun dragStart(initialRatio: Double = 0.0): ExactJumpDragPreview {
        supersedePending(keepChapterIndex = null)
        cancelDragInternal()
        val dragId = ++nextDragId
        val ratio = initialRatio.coerceIn(0.0, 1.0)
        val state = DragState(dragId, key, index.totalPages, ratio)
        drag = state
        return publishPreview(state, ratio)
    }

    /**
     * Update the dragged ratio. The preview uses only the frozen drag state: with a known total it
     * maps the ratio to a 1-based target, without one it stays "no global target" even when the
     * total becomes ready mid-drag. Never commits, never writes history.
     */
    fun dragUpdate(ratio: Double): ExactJumpDragPreview {
        val state = drag ?: error("dragUpdate without dragStart")
        val clamped = ratio.coerceIn(0.0, 1.0)
        val updated = state.copy(ratio = clamped)
        drag = updated
        return publishPreview(updated, clamped)
    }

    /**
     * End the drag and resolve its target exactly once. With a total known at dragStart the target
     * is the locked preview target; with an unknown total at dragStart the target is mapped from
     * the total known at release (if still unknown the release is rejected as TOTAL_UNKNOWN).
     * Resolution follows the same prefix/replay path as [jumpToGlobalPage] and appends one history
     * entry on commit (never before).
     */
    fun dragRelease(finalRatio: Double? = null): ExactJumpOutcome {
        val state = drag
        if (state == null) {
            cancelDragInternal()
            return rejectImmediate(null, ExactJumpRejectReason.NO_ACTIVE_DRAG, "没有正在进行的拖动")
        }
        val clamped = (finalRatio ?: state.ratio).coerceIn(0.0, 1.0)
        val preview = publishPreview(state, clamped)
        drag = null
        val lockedTotal = state.totalAtStart
        val target: Long? = when {
            lockedTotal != null && lockedTotal > 0L -> preview.targetGlobalPage
            lockedTotal != null -> null // the book had no pages when this drag began
            else -> index.totalPages?.let { total -> if (total > 0L) targetForRatio(clamped, total) else null }
        }
        if (target == null) {
            val totalNow = index.totalPages
            return if (lockedTotal == 0L || (lockedTotal == null && totalNow == 0L)) {
                rejectImmediate(null, ExactJumpRejectReason.OUT_OF_RANGE, "全书没有可跳转的页")
            } else {
                rejectImmediate(null, ExactJumpRejectReason.TOTAL_UNKNOWN, "全书总页数尚未知，松手时无法解析比例目标")
            }
        }
        return performRequest(target, ExactJumpTrigger.DRAG_RELEASE)
    }

    // ------------------------------------------------------------------ request pipeline

    private fun performRequest(target: Long, trigger: ExactJumpTrigger): ExactJumpOutcome {
        val requestId = ++nextRequestId
        val plan = plan(target)
        supersedePending(keepChapterIndex = if (plan is JumpPlan.NeedCount) plan.chapterIndex else null)
        return when (plan) {
            is JumpPlan.Known -> startPageResolution(requestId, target, trigger, plan.location)
            is JumpPlan.NeedCount -> startCounting(requestId, target, trigger, plan.chapterIndex)
            is JumpPlan.Reject -> rejectImmediate(target, plan.reason, plan.message)
        }
    }

    /**
     * Drop the previous pending request. A previous prefix job is kept only when the new target
     * needs the very same still-missing chapter (the new demand then merges into it in H04);
     * otherwise it is cancelled. A previous replay is always cancelled.
     */
    private fun supersedePending(keepChapterIndex: Int?) {
        val pending = pendingRequest ?: return
        pendingRequest = null
        when (pending.phase) {
            ExactJumpPhase.WAITING_FOR_PAGE ->
                pending.replayToken?.let { pageSource.cancelPageStarts(it) }
            ExactJumpPhase.WAITING_FOR_PREFIX -> {
                val jobId = pending.countingJobId
                if (jobId != null && pending.countingChapterIndex != keepChapterIndex) {
                    cancelJumpJob(jobId, "superseded by a newer exact jump")
                }
            }
        }
    }

    private fun cancelJumpJob(jobId: Long, reason: String) {
        val job = scheduler.job(jobId) ?: return
        if (job.state == PageJobState.COMPLETED || job.state == PageJobState.CANCELLED) return
        val sharedWithOtherWaiters = job.waiters.keys.any { it != JUMP_SLOT }
        if (sharedWithOtherWaiters) {
            scheduler.onSlotHidden(JUMP_SLOT, job.key)
        } else {
            scheduler.cancel(jobId, reason)
        }
    }

    /**
     * Decide what an exact jump to [target] needs right now: an exact location in the known prefix,
     * the first missing prefix chapter to count, or explicit rejection.
     */
    private fun plan(target: Long): JumpPlan {
        if (target < 1L) {
            return JumpPlan.Reject(
                ExactJumpRejectReason.INVALID_TARGET,
                "全书页码必须为从 1 开始的整数（收到 $target）",
            )
        }
        // First: binary search the already exact prefix (H02 skips zero-page chapters and never
        // maps a target into a hole).
        val located = index.locateGlobalPage(target)
        if (located != null) return JumpPlan.Known(located)

        val knownEnd = knownPrefixEndChapter()
        val knownPages = index.prefixBefore(knownEnd) ?: 0L
        if (target - 1L < knownPages) {
            // Defensive: locateGlobalPage covers every page of the known prefix unless the index
            // is inconsistent/overflowed; never estimate in that case.
            return JumpPlan.Reject(
                ExactJumpRejectReason.OVERFLOW,
                "无法在已知前缀内精确定位全书第 $target 页",
            )
        }
        if (knownEnd >= chapters.size) {
            // Every chapter is known and the prefix did not overflow: this is the exact total.
            return JumpPlan.Reject(
                ExactJumpRejectReason.OUT_OF_RANGE,
                "全书共 $knownPages 页，第 $target 页超出范围",
            )
        }
        if (index.chapterCount(knownEnd) == null) {
            // Only the first chapter after the exact prefix is needed; nothing beyond it is counted.
            return JumpPlan.NeedCount(knownEnd)
        }
        // Defensive: a known chapter whose prefix addition overflowed Long cannot start at a
        // representable exact global page for this target.
        return JumpPlan.Reject(
            ExactJumpRejectReason.OVERFLOW,
            "第 $knownEnd 章之后的前缀超出 Long 范围，无法精确定位全书第 $target 页",
        )
    }

    /**
     * Exact prefix length in chapters: largest c with prefixBefore(c) known, found by binary search
     * (prefixKnown is monotone). [index.prefixBefore] is the exact total pages of chapters [0, c).
     */
    private fun knownPrefixEndChapter(): Int {
        var lo = 0
        var hi = chapters.size
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (index.prefixBefore(mid) != null) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun startCounting(
        requestId: Long,
        target: Long,
        trigger: ExactJumpTrigger,
        chapterIndex: Int,
    ): ExactJumpOutcome {
        val demandKey = PageCountKey(
            key.bookId, key.textRevision, key.structureRevision, key.layoutKey, chapters[chapterIndex],
        )
        val demand = PageCountDemand(
            key = demandKey,
            kind = PageDemandKind.TARGET_PREFIX,
            slotId = JUMP_SLOT,
            targetPage = target,
        )
        val request = ExactJumpRequest(
            requestId = requestId,
            targetGlobalPage = target,
            trigger = trigger,
            phase = ExactJumpPhase.WAITING_FOR_PREFIX,
            countingChapterIndex = chapterIndex,
        )
        pendingRequest = request
        return when (val result = scheduler.submit(demand)) {
            is PageRequestResult.Created -> {
                pendingRequest = request.copy(countingJobId = result.jobId)
                pendingOutcome()
            }
            is PageRequestResult.Merged -> {
                // Same-key demand from this or another slot: one job, one work allocation, one
                // batch stream; the batch progress already executed is preserved by H04.
                pendingRequest = request.copy(countingJobId = result.jobId)
                pendingOutcome()
            }
            is PageRequestResult.AlreadyKnown -> {
                pendingRequest = null
                val counted = pageSource.countedChapterPageCount(demandKey)
                if (counted != null && counted >= 0L) {
                    index.setChapterCount(chapterIndex, counted)
                    when (val next = plan(target)) {
                        is JumpPlan.Known -> startPageResolution(requestId, target, trigger, next.location)
                        is JumpPlan.NeedCount -> startCounting(requestId, target, trigger, next.chapterIndex)
                        is JumpPlan.Reject -> rejectImmediate(target, next.reason, next.message)
                    }
                } else {
                    rejectImmediate(
                        target, ExactJumpRejectReason.COUNT_FAILED,
                        "第 $chapterIndex 章的页数已标记完成但无法取得精确值",
                    )
                }
            }
            is PageRequestResult.Rejected -> {
                pendingRequest = null
                rejectImmediate(
                    target, ExactJumpRejectReason.COUNT_FAILED,
                    "无法为第 $chapterIndex 章调度前缀计页：${result.reason}",
                )
            }
        }
    }

    private fun advance(pending: ExactJumpRequest) {
        if (pendingRequest?.requestId != pending.requestId) return
        when (pending.phase) {
            ExactJumpPhase.WAITING_FOR_PREFIX -> when (val next = plan(pending.targetGlobalPage)) {
                is JumpPlan.Known -> startPageResolution(
                    pending.requestId, pending.targetGlobalPage, pending.trigger, next.location,
                )
                is JumpPlan.NeedCount -> startCounting(
                    pending.requestId, pending.targetGlobalPage, pending.trigger, next.chapterIndex,
                )
                is JumpPlan.Reject -> failPending(pending, next.reason, next.message)
            }
            ExactJumpPhase.WAITING_FOR_PAGE -> Unit // only the matching replay callback may commit
        }
    }

    private fun startPageResolution(
        requestId: Long,
        target: Long,
        trigger: ExactJumpTrigger,
        location: PageLocation,
    ): ExactJumpOutcome {
        val chapterIndex = location.chapterIndex
        if (chapterIndex !in chapters.indices) {
            return rejectImmediate(
                target, ExactJumpRejectReason.OUT_OF_RANGE,
                "定位到的第 $chapterIndex 章已不在当前结构内",
            )
        }
        val request = ExactJumpRequest(
            requestId = requestId,
            targetGlobalPage = target,
            trigger = trigger,
            phase = ExactJumpPhase.WAITING_FOR_PAGE,
            chapterIndex = chapterIndex,
            pageInChapter = location.pageInChapter,
            replayToken = requestId,
        )
        pendingRequest = request
        val cached = pageSource.cachedPageStarts(chapterIndex)
        if (cached != null && pagesMatchIndex(cached, chapterIndex, location.pageInChapter)) {
            return commit(request, cached)
        }
        // Register WAITING_FOR_PAGE before starting the replay: the provider may complete inline.
        pageSource.requestPageStarts(
            ExactJumpReplayRequest(requestId, chapterIndex, chapters[chapterIndex], location.pageInChapter),
            key,
        ) { result -> onReplayCompleted(result) }
        val after = pendingRequest
        return if (after != null && after.requestId == requestId) {
            val outcome = ExactJumpOutcome.Pending(after, currentPage)
            lastOutcome = outcome
            outcome
        } else {
            lastOutcome ?: ExactJumpOutcome.Pending(request, currentPage)
        }
    }

    private fun onReplayCompleted(result: ExactJumpReplayResult) {
        val pending = pendingRequest
        if (pending == null || pending.phase != ExactJumpPhase.WAITING_FOR_PAGE ||
            pending.replayToken != result.token || pending.requestId != result.token
        ) {
            staleReplayResultsIgnored++
            return
        }
        val chapterIndex = pending.chapterIndex
        if (chapterIndex == null || result.chapterIndex != chapterIndex) {
            staleReplayResultsIgnored++
            return
        }
        if (result.error != null) {
            failPending(pending, ExactJumpRejectReason.REPLAY_FAILED, "章内页重放失败：${result.error}")
            return
        }
        val pages = result.pages
        if (pages == null) {
            failPending(pending, ExactJumpRejectReason.REPLAY_FAILED, "章内页重放没有返回页首列表")
            return
        }
        commit(pending, pages)
    }

    private fun pagesMatchIndex(
        pages: ExactJumpChapterPages,
        chapterIndex: Int,
        pageInChapter: Long,
    ): Boolean {
        if (pages.chapterIndex != chapterIndex) return false
        val count = index.chapterCount(chapterIndex) ?: return false
        if (pages.pageStarts.size.toLong() != count) return false
        return pageInChapter in 0 until pages.pageStarts.size.toLong()
    }

    /** The single commit point: validates the exact facts, replaces the page and appends one history entry. */
    private fun commit(pending: ExactJumpRequest, pages: ExactJumpChapterPages): ExactJumpOutcome {
        if (pendingRequest?.requestId != pending.requestId) {
            return lastOutcome ?: ExactJumpOutcome.Pending(pending, currentPage)
        }
        val chapterIndex = pending.chapterIndex
        val pageInChapter = pending.pageInChapter
        if (chapterIndex == null || pageInChapter == null || chapterIndex !in chapters.indices) {
            return failPending(pending, ExactJumpRejectReason.REPLAY_FAILED, "等待页缺少章节/章内页定位信息")
        }
        val count = index.chapterCount(chapterIndex)
        if (count == null || !pagesMatchIndex(pages, chapterIndex, pageInChapter)) {
            return failPending(
                pending, ExactJumpRejectReason.REPLAY_FAILED,
                "第 $chapterIndex 章的页首列表与精确页数不一致：starts=${pages.pageStarts.size} " +
                    "index=$count page=$pageInChapter",
            )
        }
        val start = pages.pageStart(pageInChapter)
        val end = pages.pageEnd(pageInChapter)
        if (start == null || end == null) {
            return failPending(pending, ExactJumpRejectReason.REPLAY_FAILED, "章内页 $pageInChapter 没有页首范围")
        }
        val global = index.globalPageOf(chapterIndex, pageInChapter)
        if (global == null || global != pending.targetGlobalPage) {
            return failPending(
                pending, ExactJumpRejectReason.REPLAY_FAILED,
                "章内页 $chapterIndex/$pageInChapter 反查全书页 $global 与目标 ${pending.targetGlobalPage} 不一致",
            )
        }
        val page = ExactJumpPage(
            chapterIndex = chapterIndex,
            chapterId = chapters[chapterIndex],
            pageInChapter = pageInChapter,
            pageStart = start,
            pageEnd = end,
            chapterPageCount = count,
            globalPage = global,
            totalPages = index.totalPages,
            anchorUtf16 = start,
        )
        currentPage = page
        pendingRequest = null
        val entry = ExactJumpHistoryEntry(
            sequence = historyEntries.size + 1,
            requestId = pending.requestId,
            trigger = pending.trigger,
            targetGlobalPage = pending.targetGlobalPage,
            chapterIndex = chapterIndex,
            chapterId = page.chapterId,
            pageInChapter = pageInChapter,
            pageStart = start,
            anchorUtf16 = page.anchorUtf16,
            logicalTick = logicalTick,
        )
        historyEntries += entry
        committedJumps++
        val outcome = ExactJumpOutcome.Committed(page, pending.requestId, historyEntries.size)
        lastOutcome = outcome
        return outcome
    }

    private fun failPending(
        pending: ExactJumpRequest,
        reason: ExactJumpRejectReason,
        message: String,
    ): ExactJumpOutcome {
        if (pendingRequest?.requestId != pending.requestId) {
            return lastOutcome ?: ExactJumpOutcome.Pending(pending, currentPage)
        }
        pendingRequest = null
        val outcome = ExactJumpOutcome.Rejected(reason, message, currentPage, pending.targetGlobalPage)
        lastOutcome = outcome
        return outcome
    }

    private fun pendingOutcome(): ExactJumpOutcome {
        val pending = pendingRequest ?: error("no pending request")
        val outcome = ExactJumpOutcome.Pending(pending, currentPage)
        lastOutcome = outcome
        return outcome
    }

    private fun rejectImmediate(target: Long?, reason: ExactJumpRejectReason, message: String): ExactJumpOutcome {
        val outcome = ExactJumpOutcome.Rejected(reason, message, currentPage, target)
        lastOutcome = outcome
        return outcome
    }

    // ------------------------------------------------------------------ drag helpers

    private fun publishPreview(state: DragState, ratio: Double): ExactJumpDragPreview {
        val total = state.totalAtStart
        val target = if (total != null && total > 0L) targetForRatio(ratio, total) else null
        val preview = ExactJumpDragPreview(state.dragId, state.key, ratio, total, target)
        lastDragPreview = preview
        return preview
    }

    private fun targetForRatio(ratio: Double, totalPages: Long): Long {
        val scaled = floor(ratio * (totalPages - 1L).toDouble() + 0.5).toLong()
        return 1L + scaled.coerceIn(0L, totalPages - 1L)
    }

    private fun cancelDragInternal() {
        if (drag != null) {
            drag = null
            lastDragPreview = null
        }
    }

    // ------------------------------------------------------------------ small helpers

    private fun chapterIndexOf(chapterId: String): Int? = chapters.indexOf(chapterId).takeIf { it >= 0 }

    private fun PageCountKey.matchesKey(other: ExactJumpKey): Boolean =
        bookId == other.bookId && textRevision == other.textRevision &&
            structureRevision == other.structureRevision && layoutKey == other.layoutKey

    private companion object {
        const val JUMP_SLOT = "exact-jump-target"
    }
}
