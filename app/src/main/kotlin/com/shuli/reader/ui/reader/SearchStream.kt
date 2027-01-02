package com.shuli.reader.ui.reader

import com.shuli.reader.data.ShelfEntryState
import com.shuli.reader.data.ShelfSessionBinding
import reader.layout.WindowSearch
import reader.layout.WindowSearchScanner
import reader.layout.WindowSearchSource

/** Q03 search domain: current chapter, whole current book, or all visible books. */
enum class SearchScopeQ03(val label: String) {
    CHAPTER("当前章"),
    BOOK("全书"),
    LIBRARY("跨书"),
}

data class SearchBookRef(
    val bookId: String,
    val title: String,
    val revisionId: String,
    val groupId: String? = null,
)

data class SearchChapterRef(
    val bookId: String,
    val bookTitle: String,
    val revisionId: String,
    val chapterId: String,
    val title: String,
    val startUtf16: Long,
    val endExclusive: Long,
)

/** Q03 permission/visibility gate implemented by S06's shelf binding. */
interface SearchAccessGate {
    val currentBookId: String?
    val currentRevisionId: String?
    fun locked(): Boolean = false
    fun generation(): Long
    fun visibleBooks(): List<SearchBookRef>
}

/** Q03 chapter list + bounded window source for a committed revision. */
interface SearchChapterCatalog {
    fun chapters(book: SearchBookRef): List<SearchChapterRef>
    fun source(chapter: SearchChapterRef): WindowSearchSource
}

data class SearchHit(
    val searchId: Long,
    val bookId: String,
    val bookTitle: String,
    val revisionId: String,
    val chapterId: String,
    val chapterTitle: String,
    val query: String,
    val chapterStartUtf16: Long,
    val chapterEndExclusive: Long,
    val startUtf16: Long,
    val endExclusive: Long,
    val ordinal: Int,
)

enum class SearchStreamStage { SCANNING, COMPLETE, CANCELLED, INVALIDATED }

enum class SearchInvalidReason {
    LOCKED,
    SHELF_CHANGED,
    BOOK_SWITCHED,
    REVISION_CHANGED,
    BOOK_NOT_VISIBLE,
}

data class SearchStreamProgress(
    val charsScanned: Long,
    val totalChars: Long,
    val windows: Int,
    val maxRequest: Int,
    val chaptersScanned: Int,
    val chaptersTotal: Int,
    val matchesFound: Int,
    val fraction: Float,
)

data class SearchStreamSnapshot(
    val searchId: Long,
    val scope: SearchScopeQ03,
    val stage: SearchStreamStage,
    val hits: List<SearchHit>,
    val progress: SearchStreamProgress,
    val invalidReason: SearchInvalidReason?,
    val truncated: Boolean,
    val lateAdvancesBlocked: Int,
    val cancelled: Boolean,
    val complete: Boolean,
    val pendingHits: Int,
)

/** Production gate over S06 [ShelfSessionBinding]: only ready, visible, unlocked books count. */
class ShelfSearchAccessGate(
    private val shelf: ShelfSessionBinding,
    private val openBookId: () -> String? = { null },
    private val openRevisionId: () -> String? = { null },
) : SearchAccessGate {
    override val currentBookId: String? get() = openBookId()
    override val currentRevisionId: String? get() = openRevisionId()
    override fun locked(): Boolean = shelf.snapshot().locked
    override fun generation(): Long = shelf.generation()
    override fun visibleBooks(): List<SearchBookRef> =
        shelf.snapshot().entries
            .filter { it.state == ShelfEntryState.Ready && it.revisionId != null }
            .map { SearchBookRef(it.bookId, it.title, it.revisionId!!, it.groupId) }
}

/**
 * Q03 incremental full-book / cross-book search bound to the shelf visibility generation and the
 * committed revision of every scanned book. Each [advance] call scans at most `maxWindows`
 * bounded source windows. The first hit is published as soon as its window is read; later hits
 * are published in batches of [batchSize]. Progress comes from actually read chars. Cancelling,
 * locking, hiding the book's group, switching the open book or publishing a new revision of any
 * involved book invalidates older results: nothing is read or published afterwards, and already
 * published hits of an invalidated stream are withdrawn.
 */
class SearchResultStream(
    val searchId: Long,
    val scope: SearchScopeQ03,
    val query: String,
    private val gate: SearchAccessGate,
    private val catalog: SearchChapterCatalog,
    currentBookId: String? = gate.currentBookId,
    currentRevisionId: String? = gate.currentRevisionId,
    currentChapterId: String? = null,
    private val windowChars: Int = WindowSearch.DEFAULT_WINDOW_CHARS,
    private val maxResults: Int = 200,
    private val batchSize: Int = 8,
    private val ignoreCase: Boolean = true,
) {
    private val startGeneration: Long
    private val startOpenBookId: String? = gate.currentBookId
    private val units: List<SearchChapterRef>
    private val totalChars: Long

    private var stage: SearchStreamStage = SearchStreamStage.SCANNING
    private var invalidReason: SearchInvalidReason? = null
    private var hits: List<SearchHit> = emptyList()
    private val pending = ArrayList<SearchHit>()
    private var unitIndex = 0
    private var currentScanner: WindowSearchScanner? = null
    private var completedChars = 0L
    private var unitWindows = 0
    private var unitMaxRequest = 0
    private var charsScanned = 0L
    private var windows = 0
    private var maxRequest = 0
    private var totalFound = 0
    private var chaptersScanned = 0
    private var truncated = false
    private var lateAdvancesBlocked = 0

    init {
        require(windowChars >= 1) { "windowChars must be positive" }
        require(maxResults >= 0) { "maxResults must not be negative" }
        require(batchSize >= 1) { "batchSize must be positive" }
        startGeneration = gate.generation()
        val visible = gate.visibleBooks()
        if (gate.locked()) {
            stage = SearchStreamStage.INVALIDATED
            invalidReason = SearchInvalidReason.LOCKED
        }
        val scopedBooks: List<SearchBookRef> = when (scope) {
            SearchScopeQ03.LIBRARY -> visible
            SearchScopeQ03.BOOK, SearchScopeQ03.CHAPTER ->
                if (currentBookId == null) emptyList()
                else visible.filter {
                    it.bookId == currentBookId && (currentRevisionId == null || it.revisionId == currentRevisionId)
                }
        }
        if (stage == SearchStreamStage.SCANNING && scope != SearchScopeQ03.LIBRARY && scopedBooks.isEmpty()) {
            stage = SearchStreamStage.INVALIDATED
            invalidReason = SearchInvalidReason.BOOK_NOT_VISIBLE
        }
        units = if (stage != SearchStreamStage.SCANNING) {
            emptyList()
        } else {
            when (scope) {
                SearchScopeQ03.LIBRARY, SearchScopeQ03.BOOK ->
                    scopedBooks.flatMap { catalog.chapters(it) }
                SearchScopeQ03.CHAPTER ->
                    scopedBooks.flatMap { book ->
                        catalog.chapters(book).filter { it.chapterId == currentChapterId }
                    }
            }
        }
        totalChars = units.sumOf { (it.endExclusive - it.startUtf16).coerceAtLeast(0L) }
    }

    /**
     * Scan up to [maxWindows] source windows (at most one read window each), publishing hits as
     * they become available. Once terminal, later calls publish nothing and increment
     * `lateAdvancesBlocked` so a stale caller is observable.
     */
    fun advance(maxWindows: Int = Int.MAX_VALUE): SearchStreamSnapshot {
        if (stage != SearchStreamStage.SCANNING) {
            lateAdvancesBlocked++
            return snapshot()
        }
        var processed = 0
        while (processed < maxWindows && stage == SearchStreamStage.SCANNING) {
            val reason = validate()
            if (reason != null) {
                invalidate(reason)
                break
            }
            val scanner = currentScanner ?: openCurrentScanner() ?: break
            if (scanner.finished) {
                finishUnit()
                continue
            }
            val newMatches = scanner.next()
            processed++
            val stats = scanner.result.stats
            charsScanned = completedChars + stats.charsRead
            windows = unitWindows + stats.windows
            maxRequest = maxOf(maxRequest, stats.maxRequest)
            val chapter = units[unitIndex]
            for (m in newMatches) {
                pending += SearchHit(
                    searchId = searchId,
                    bookId = chapter.bookId,
                    bookTitle = chapter.bookTitle,
                    revisionId = chapter.revisionId,
                    chapterId = chapter.chapterId,
                    chapterTitle = chapter.title,
                    query = query,
                    chapterStartUtf16 = chapter.startUtf16,
                    chapterEndExclusive = chapter.endExclusive,
                    startUtf16 = chapter.startUtf16 + m.start,
                    endExclusive = chapter.startUtf16 + m.endExclusive,
                    ordinal = totalFound++,
                )
            }
            when {
                totalFound >= maxResults -> {
                    truncated = true
                    if (pending.isNotEmpty()) {
                        val r = validate()
                        if (r != null) {
                            invalidate(r)
                            break
                        }
                        flushPending()
                    }
                    if (scanner.finished) finishUnit()
                    finishComplete()
                    break
                }
                scanner.finished -> {
                    if (stats.truncatedByLimit) truncated = true
                    if (pending.isNotEmpty()) {
                        val r = validate()
                        if (r != null) {
                            invalidate(r)
                            break
                        }
                        flushPending()
                    }
                    finishUnit()
                }
                pending.isNotEmpty() && (hits.isEmpty() || pending.size >= batchSize) -> {
                    val r = validate()
                    if (r != null) {
                        invalidate(r)
                        break
                    }
                    flushPending()
                }
            }
        }
        return snapshot()
    }

    /** Cancel scanning: already published hits stay, no further window is read or published. */
    fun cancel() {
        if (stage != SearchStreamStage.SCANNING) return
        stage = SearchStreamStage.CANCELLED
        currentScanner = null
        pending.clear()
    }

    fun snapshot(): SearchStreamSnapshot = SearchStreamSnapshot(
        searchId = searchId,
        scope = scope,
        stage = stage,
        hits = hits.toList(),
        progress = SearchStreamProgress(
            charsScanned = charsScanned,
            totalChars = totalChars,
            windows = windows,
            maxRequest = maxRequest,
            chaptersScanned = chaptersScanned,
            chaptersTotal = units.size,
            matchesFound = totalFound,
            fraction = when {
                totalChars > 0L -> (charsScanned.toDouble() / totalChars.toDouble()).toFloat()
                stage == SearchStreamStage.COMPLETE -> 1f
                else -> 0f
            },
        ),
        invalidReason = invalidReason,
        truncated = truncated,
        lateAdvancesBlocked = lateAdvancesBlocked,
        cancelled = stage == SearchStreamStage.CANCELLED,
        complete = stage == SearchStreamStage.COMPLETE,
        pendingHits = pending.size,
    )

    private fun openCurrentScanner(): WindowSearchScanner? {
        while (stage == SearchStreamStage.SCANNING) {
            if (unitIndex >= units.size) {
                finishComplete()
                return null
            }
            val remaining = maxResults - totalFound
            if (remaining <= 0) {
                truncated = true
                finishComplete()
                return null
            }
            val chapter = units[unitIndex]
            val source = catalog.source(chapter)
            unitWindows = 0
            unitMaxRequest = 0
            val scanner = WindowSearchScanner(
                source = source, query = query, rangeStart = 0, rangeEnd = source.length,
                windowChars = windowChars, maxResults = remaining, ignoreCase = ignoreCase,
            )
            if (scanner.finished) {
                // Empty query / zero-length chapter / zero result budget: consume no window.
                if (scanner.result.stats.truncatedByLimit) truncated = true
                if (query.isEmpty() || remaining <= 0) {
                    finishComplete()
                    return null
                }
                finishUnit()
                continue
            }
            currentScanner = scanner
            return scanner
        }
        return null
    }

    private fun finishUnit() {
        if (unitIndex < units.size) {
            val chapter = units[unitIndex]
            completedChars += (chapter.endExclusive - chapter.startUtf16).coerceAtLeast(0L)
            chaptersScanned++
            unitIndex++
        }
        unitWindows += currentScanner?.result?.stats?.windows ?: 0
        currentScanner = null
        if (unitIndex >= units.size) finishComplete()
    }

    private fun finishComplete() {
        if (stage != SearchStreamStage.SCANNING) return
        val reason = validate()
        if (reason != null) {
            invalidate(reason)
            return
        }
        if (pending.isNotEmpty()) flushPending()
        stage = SearchStreamStage.COMPLETE
        currentScanner = null
    }

    private fun flushPending() {
        if (pending.isEmpty()) return
        hits = hits + pending
        pending.clear()
    }

    private fun invalidate(reason: SearchInvalidReason) {
        stage = SearchStreamStage.INVALIDATED
        invalidReason = reason
        hits = emptyList()
        pending.clear()
        currentScanner = null
    }

    /**
     * Re-check the S06 visibility generation, the open-book fence, and that every book this
     * stream has touched (published, pending or still to scan) is still visible at the same
     * committed revision.
     */
    private fun validate(): SearchInvalidReason? {
        val visible = gate.visibleBooks()
        if (visible.isEmpty() && gate.locked()) return SearchInvalidReason.LOCKED
        if (gate.generation() != startGeneration) return SearchInvalidReason.SHELF_CHANGED
        if (gate.currentBookId != startOpenBookId) return SearchInvalidReason.BOOK_SWITCHED
        val visibleKeys = visible.map { it.bookId to it.revisionId }.toSet()
        for (h in hits) if ((h.bookId to h.revisionId) !in visibleKeys) return SearchInvalidReason.REVISION_CHANGED
        for (h in pending) if ((h.bookId to h.revisionId) !in visibleKeys) return SearchInvalidReason.REVISION_CHANGED
        for (unit in units) if ((unit.bookId to unit.revisionId) !in visibleKeys) return SearchInvalidReason.REVISION_CHANGED
        return null
    }
}

/** Q03: opening a search hit and returning reuses N04's source-offset jump history. */
internal class SearchHitJumper(private val history: ReaderJumpHistory = ReaderJumpHistory()) {
    fun open(hit: SearchHit, from: ReaderJumpTarget, chapterIndex: Int): ReaderJumpTarget {
        val to = ReaderJumpTarget(
            chapterIndex = chapterIndex,
            charOffset = 0,
            globalOffset = hit.startUtf16,
            pageInChapter = null,
            chapterTitle = hit.chapterTitle,
            context = hit.bookTitle,
        )
        history.record(from, to, JumpRatioMode.CharacterRatio)
        return to
    }

    fun back(resolve: (ReaderJumpTarget) -> ReaderJumpTarget?): ReaderJumpTarget? = history.backTarget(resolve)

    fun size(): Int = history.size
}
