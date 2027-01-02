package com.shuli.reader.ui.reader

import com.shuli.reader.data.ContentBookmark
import com.shuli.reader.data.ContentMetadataStore
import reader.layout.AnchorAffinity
import java.util.UUID

/** Q05 bookmark persistence boundary (S05 SQLite store on device, in-memory fake in JVM tests). */
interface BookmarkRepository {
    fun add(bookmark: ContentBookmark): Boolean
    fun delete(bookmarkId: String): Boolean
    fun list(bookId: String): List<ContentBookmark>
    fun get(bookmarkId: String): ContentBookmark?
}

class InMemoryBookmarkRepository : BookmarkRepository {
    private val items = LinkedHashMap<String, ContentBookmark>()

    override fun add(bookmark: ContentBookmark): Boolean {
        if (items.containsKey(bookmark.bookmarkId)) return false
        items[bookmark.bookmarkId] = bookmark
        return true
    }

    override fun delete(bookmarkId: String): Boolean = items.remove(bookmarkId) != null

    override fun list(bookId: String): List<ContentBookmark> =
        items.values.filter { it.bookId == bookId }
            .sortedWith(compareBy<ContentBookmark> { it.createdAt }.thenBy { it.bookmarkId })

    override fun get(bookmarkId: String): ContentBookmark? = items[bookmarkId]
}

/** Production adapter over S05/S03 SQLite bookmarks (revision-bound absolute source offsets). */
class ContentMetadataBookmarkRepository(
    private val store: ContentMetadataStore,
) : BookmarkRepository {
    override fun add(bookmark: ContentBookmark): Boolean = store.addBookmark(bookmark)
    override fun delete(bookmarkId: String): Boolean = store.deleteBookmark(bookmarkId)
    override fun list(bookId: String): List<ContentBookmark> = store.listBookmarks(bookId)
    override fun get(bookmarkId: String): ContentBookmark? = store.readBookmark(bookmarkId)
}

enum class BookmarkViewMode { PAGED, SCROLL }

data class BookmarkSelection(val sourceStart: Long, val sourceEndExclusive: Long) {
    init {
        require(sourceStart >= 0L && sourceEndExclusive >= sourceStart) { "invalid bookmark selection" }
    }
    val isExplicit: Boolean get() = sourceEndExclusive > sourceStart
}

/**
 * What the reader currently shows: the visible page/scroll viewport source ownership range and
 * the first visible line's source range (used when no explicit selection exists).
 */
data class BookmarkVisibleContext(
    val pageId: String,
    val pageSourceStart: Long,
    val pageSourceEndExclusive: Long,
    val firstLineSourceStart: Long,
    val firstLineSourceEndExclusive: Long,
    val viewMode: BookmarkViewMode = BookmarkViewMode.PAGED,
)

data class BookmarkChapter(
    val chapterId: String,
    val title: String,
    val start: Long,
    val endExclusive: Long,
)

sealed interface BookmarkFilter {
    data object All : BookmarkFilter
    data object Visible : BookmarkFilter
    data class Text(val query: String) : BookmarkFilter
}

data class BookmarkItem(
    val bookmarkId: String,
    val bookId: String,
    val revisionId: String,
    val utf16: Long,
    val label: String,
    val excerpt: String,
    val lit: Boolean,
)

sealed interface BookmarkAddResult {
    data class Added(
        val bookmarkId: String,
        val sourceOffset: Long,
        val label: String,
        val excerpt: String,
        val fromSelection: Boolean,
    ) : BookmarkAddResult

    data class Existing(val bookmarkId: String, val sourceOffset: Long) : BookmarkAddResult
    data class NeedsVerification(val candidates: List<Long>, val snippet: String) : BookmarkAddResult
    data class NotFound(val snippet: String) : BookmarkAddResult
    data object Invalid : BookmarkAddResult
}

enum class BookmarkVerifyReason { REVISION_CHANGED }

sealed interface BookmarkJumpResult {
    data class Jump(
        val bookmarkId: String,
        val bookId: String,
        val revisionId: String,
        val sourceOffset: Long,
        val chapterId: String,
        val chapterTitle: String,
        val excerpt: String,
        val viewMode: BookmarkViewMode,
    ) : BookmarkJumpResult

    data class NeedsVerification(
        val bookmarkId: String,
        val reason: BookmarkVerifyReason,
        val message: String,
        val excerpt: String,
    ) : BookmarkJumpResult

    data object Missing : BookmarkJumpResult
}

/**
 * Q05 bookmark session. A bookmark is an S05 revision-bound absolute source offset. Adding
 * prefers an explicit (non-collapsed) selection and otherwise anchors at the first visible line.
 * Lighting is decided by the visible page's source-ownership range and the current revision, so
 * font-size-driven page boundary changes never orphan a bookmark's highlight. Same-screen
 * bookmarks keep independent ids/offsets and are deleted one by one. Repeated snippet text is
 * ambiguous and needs explicit confirmation before creation; a changed content revision needs
 * confirmation before a jump, and old-revision bookmarks are never lit as current.
 */
class BookmarkSession(
    val bookId: String,
    initialRevisionId: String,
    private val repository: BookmarkRepository,
    initialText: String,
    initialChapters: List<BookmarkChapter>,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { "bm-" + UUID.randomUUID() },
) {
    private var currentRevisionId = initialRevisionId
    private var currentText = initialText
    private var chapters = initialChapters.toList()
    val activeRevisionId: String get() = currentRevisionId

    /** Structure-only change (re-chaptering): source offsets and bookmark rows stay untouched. */
    fun onRechaptered(chapters: List<BookmarkChapter>) {
        this.chapters = chapters.toList()
    }

    /** New content revision: existing bookmarks stay bound to the revision they were made in. */
    fun onRevisionChanged(newRevisionId: String, newText: String, newChapters: List<BookmarkChapter>? = null) {
        currentRevisionId = newRevisionId
        currentText = newText
        if (newChapters != null) this.chapters = newChapters.toList()
    }

    fun add(selection: BookmarkSelection?, context: BookmarkVisibleContext, label: String = ""): BookmarkAddResult {
        if (currentText.isEmpty()) return BookmarkAddResult.Invalid
        val explicit = selection != null && selection.isExplicit
        val start = if (explicit) selection!!.sourceStart else context.firstLineSourceStart
        val endExclusive = if (explicit) selection!!.sourceEndExclusive else context.firstLineSourceEndExclusive
        if (start < 0L || start > currentText.length.toLong()) return BookmarkAddResult.Invalid
        val from = start.toInt()
        val to = endExclusive.coerceIn(start, currentText.length.toLong()).toInt()
        val cleanLabel = label.trim().ifEmpty { if (explicit) "选区" else "首行" }
        val excerpt = currentText.substring(from, minOf(to, from + MAX_EXCERPT)).replace('\n', ' ').trim()
        return insertAt(start, cleanLabel, excerpt, fromSelection = explicit)
    }

    fun addFromSnippet(snippet: String, label: String = ""): BookmarkAddResult {
        val clean = snippet.trim()
        if (clean.isEmpty()) return BookmarkAddResult.Invalid
        val candidates = findAll(currentText, clean)
        return when (candidates.size) {
            0 -> BookmarkAddResult.NotFound(clean)
            1 -> insertSnippet(candidates.single(), clean, label)
            else -> BookmarkAddResult.NeedsVerification(candidates, clean)
        }
    }

    fun confirmSnippet(snippet: String, offset: Long, label: String = ""): BookmarkAddResult {
        val clean = snippet.trim()
        if (clean.isEmpty()) return BookmarkAddResult.Invalid
        if (offset < 0L || offset + clean.length > currentText.length.toLong()) return BookmarkAddResult.NotFound(clean)
        if (!currentText.startsWith(clean, offset.toInt())) return BookmarkAddResult.NotFound(clean)
        return insertSnippet(offset, clean, label)
    }

    fun delete(bookmarkId: String): Boolean = repository.delete(bookmarkId)

    fun items(filter: BookmarkFilter = BookmarkFilter.All, context: BookmarkVisibleContext? = null): List<BookmarkItem> {
        val mapped = repository.list(bookId).map { bm ->
            BookmarkItem(
                bookmarkId = bm.bookmarkId,
                bookId = bm.bookId,
                revisionId = bm.revisionId,
                utf16 = bm.utf16,
                label = bm.label,
                excerpt = bm.context,
                lit = context != null && isLit(bm, context),
            )
        }.sortedWith(compareBy<BookmarkItem> { it.utf16 }.thenBy { it.bookmarkId })
        return when (filter) {
            BookmarkFilter.All -> mapped
            BookmarkFilter.Visible -> if (context == null) emptyList() else mapped.filter { it.lit }
            is BookmarkFilter.Text -> {
                val q = filter.query.trim()
                if (q.isEmpty()) mapped
                else mapped.filter { it.label.contains(q, ignoreCase = true) || it.excerpt.contains(q, ignoreCase = true) }
            }
        }
    }

    fun visibleAt(context: BookmarkVisibleContext): List<BookmarkItem> =
        items(BookmarkFilter.Visible, context)

    fun resolveJump(
        bookmarkId: String,
        viewMode: BookmarkViewMode = BookmarkViewMode.PAGED,
        confirmed: Boolean = false,
    ): BookmarkJumpResult {
        val bm = repository.get(bookmarkId) ?: return BookmarkJumpResult.Missing
        if (bm.bookId != bookId) return BookmarkJumpResult.Missing
        if (bm.revisionId != currentRevisionId) {
            if (!confirmed) {
                return BookmarkJumpResult.NeedsVerification(
                    bookmarkId = bookmarkId,
                    reason = BookmarkVerifyReason.REVISION_CHANGED,
                    message = "正文版本已变化（${bm.revisionId} → $currentRevisionId），请核对书签位置后再跳转",
                    excerpt = bm.context,
                )
            }
            val clamped = bm.utf16.coerceIn(0L, currentText.length.toLong())
            return jumpAt(bm, clamped, currentRevisionId, viewMode)
        }
        return jumpAt(bm, bm.utf16, currentRevisionId, viewMode)
    }

    private fun jumpAt(
        bookmark: ContentBookmark,
        offset: Long,
        revisionId: String,
        viewMode: BookmarkViewMode,
    ): BookmarkJumpResult.Jump {
        val chapter = chapterOf(offset)
        return BookmarkJumpResult.Jump(
            bookmarkId = bookmark.bookmarkId,
            bookId = bookId,
            revisionId = revisionId,
            sourceOffset = offset,
            chapterId = chapter?.chapterId ?: "",
            chapterTitle = chapter?.title ?: "",
            excerpt = bookmark.context,
            viewMode = viewMode,
        )
    }

    private fun isLit(bookmark: ContentBookmark, context: BookmarkVisibleContext): Boolean =
        bookmark.bookId == bookId &&
            bookmark.revisionId == currentRevisionId &&
            bookmark.utf16 >= context.pageSourceStart &&
            bookmark.utf16 < context.pageSourceEndExclusive

    private fun insertAt(
        offset: Long,
        label: String,
        excerpt: String,
        fromSelection: Boolean,
    ): BookmarkAddResult {
        val existing = repository.list(bookId).firstOrNull {
            it.revisionId == currentRevisionId && it.utf16 == offset
        }
        if (existing != null) return BookmarkAddResult.Existing(existing.bookmarkId, existing.utf16)
        val id = idFactory()
        val now = nowMillis()
        val bookmark = ContentBookmark(
            bookmarkId = id,
            bookId = bookId,
            revisionId = currentRevisionId,
            utf16 = offset,
            affinity = AnchorAffinity.After,
            context = excerpt,
            label = label,
            createdAt = now,
            updatedAt = now,
            writeSequence = 0L,
        )
        return if (repository.add(bookmark)) {
            BookmarkAddResult.Added(id, offset, label, excerpt, fromSelection)
        } else {
            BookmarkAddResult.Invalid
        }
    }

    private fun insertSnippet(offset: Long, snippet: String, label: String): BookmarkAddResult {
        val from = offset.toInt()
        val to = minOf(currentText.length, from + MAX_EXCERPT)
        val excerpt = currentText.substring(from, to).replace('\n', ' ').trim()
        return insertAt(offset, label.trim().ifEmpty { "摘录" }, excerpt, fromSelection = false)
    }

    private fun findAll(haystack: String, needle: String): List<Long> {
        val out = ArrayList<Long>()
        var index = haystack.indexOf(needle, 0)
        while (index >= 0) {
            out += index.toLong()
            index = haystack.indexOf(needle, index + 1)
        }
        return out
    }

    private fun chapterOf(offset: Long): BookmarkChapter? =
        chapters.firstOrNull { offset >= it.start && offset < it.endExclusive }
            ?: chapters.lastOrNull { offset >= it.start }

    private companion object {
        const val MAX_EXCERPT = 60
    }
}
