package com.shuli.reader.data

import reader.layout.TextSnapshot

enum class TocFilter { All, Modified, MissingTitle, Bookmarked }

data class TocEntry(
    val chapterId: String,
    val title: String,
    val start: Long,
    val end: Long,
    val bodyStart: Long = start,
    val headingPresent: Boolean = true,
    val modified: Boolean = false,
    val bookmarked: Boolean = false,
)

data class TocDiagnostics(
    val missingNumbers: List<Int>,
    val outOfOrder: List<String>,
    val duplicateNumbers: Map<Int, List<String>>,
    val emptyChapters: List<String>,
    val suspectedMissingHeadings: List<String>,
)

data class BatchRenameItem(
    val chapterId: String,
    val oldTitle: String,
    val newTitle: String,
)

data class BatchRenamePreview(
    val items: List<BatchRenameItem>,
)

/**
 * C07 TOC list controller: entries are addressed by stable chapter id, never by visible index.
 * Filtering changes only the visible projection; the selected id and scroll index are kept and
 * background title filling never moves the selection or scroll. Diagnostics and batch rename
 * are read-only until explicitly applied and are always undoable; no operation deletes text.
 */
class TocListController(
    entries: List<TocEntry>,
    private val suspectedGapChars: Long = 25_000L,
) {
    var entries: List<TocEntry> = entries
        private set
    var filter: TocFilter = TocFilter.All
        private set
    var selectedChapterId: String? = null
        private set
    var scrollIndex: Int = 0
        private set
    var pendingRename: BatchRenamePreview? = null
        private set
    private val renameUndoStack = ArrayDeque<List<TocEntry>>()

    init {
        require(entries.all { it.chapterId.isNotBlank() }) { "TOC entry ids must not be blank" }
    }

    fun setEntries(newEntries: List<TocEntry>) {
        require(newEntries.all { it.chapterId.isNotBlank() }) { "TOC entry ids must not be blank" }
        entries = newEntries
        if (selectedChapterId != null && entries.none { it.chapterId == selectedChapterId }) {
            selectedChapterId = null
        }
        scrollIndex = scrollIndex.coerceIn(0, (visibleCount() - 1).coerceAtLeast(0))
    }

    fun setFilter(newFilter: TocFilter) {
        if (filter == newFilter) return
        filter = newFilter
        scrollIndex = scrollIndex.coerceIn(0, (visibleCount() - 1).coerceAtLeast(0))
    }

    fun visibleEntries(): List<TocEntry> = when (filter) {
        TocFilter.All -> entries
        TocFilter.Modified -> entries.filter { it.modified }
        TocFilter.MissingTitle -> entries.filter { it.title.isBlank() }
        TocFilter.Bookmarked -> entries.filter { it.bookmarked }
    }

    fun visibleCount(): Int = visibleEntries().size

    /** Virtualized read: only the requested slice is materialized, O(slice size). */
    fun visibleRows(firstVisible: Int, count: Int): List<TocEntry> {
        val visible = visibleEntries()
        if (visible.isEmpty() || count <= 0) return emptyList()
        val from = firstVisible.coerceIn(0, visible.size)
        val to = minOf(visible.size, from + count)
        return visible.subList(from, to).toList()
    }

    fun visibleSelectionIndex(): Int? {
        val id = selectedChapterId ?: return null
        val index = visibleEntries().indexOfFirst { it.chapterId == id }
        return if (index >= 0) index else null
    }

    fun select(chapterId: String): Boolean {
        if (entries.none { it.chapterId == chapterId }) return false
        selectedChapterId = chapterId
        return true
    }

    fun clearSelection() {
        selectedChapterId = null
    }

    fun scrollTo(index: Int) {
        scrollIndex = index.coerceIn(0, (visibleCount() - 1).coerceAtLeast(0))
    }

    /** Jump to the last visible row; selection is not changed by scrolling. */
    fun jumpToBottom(): Int {
        scrollIndex = (visibleCount() - 1).coerceAtLeast(0)
        return scrollIndex
    }

    fun bookmarkedEntry(): TocEntry? = entries.firstOrNull { it.bookmarked }

    fun diagnostics(): TocDiagnostics {
        val missing = ArrayList<Int>()
        val outOfOrder = ArrayList<String>()
        val duplicateNumbers = LinkedHashMap<Int, MutableList<String>>()
        val empty = ArrayList<String>()
        val suspected = ArrayList<String>()
        var previousNumber: Int? = null
        val numbers = HashMap<Int, MutableList<String>>()
        for (entry in entries) {
            val number = parseChapterNumber(entry.title)
            if (number != null) {
                numbers.getOrPut(number) { ArrayList() }.add(entry.chapterId)
                val previous = previousNumber
                if (previous != null && number < previous) outOfOrder += entry.chapterId
                previousNumber = number
            }
            if (entry.end <= entry.start) empty += entry.chapterId
            if (entry.end - entry.start > suspectedGapChars) suspected += entry.chapterId
        }
        if (numbers.isNotEmpty()) {
            val present = numbers.keys
            val max = present.max()
            for (n in 1..minOf(max, MAX_MISSING_SCAN)) {
                if (n !in present) missing += n
            }
        }
        for ((number, ids) in numbers) {
            if (ids.size > 1) duplicateNumbers[number] = ids
        }
        return TocDiagnostics(
            missingNumbers = missing,
            outOfOrder = outOfOrder,
            duplicateNumbers = duplicateNumbers,
            emptyChapters = empty,
            suspectedMissingHeadings = suspected,
        )
    }

    fun previewBatchRename(ids: List<String>, rename: (TocEntry) -> String): BatchRenamePreview {
        val byId = entries.associateBy { it.chapterId }
        val items = ArrayList<BatchRenameItem>()
        val seen = HashSet<String>()
        for (id in ids) {
            if (!seen.add(id)) continue
            val entry = byId[id] ?: continue
            val next = rename(entry)
            if (next.isBlank()) continue
            items += BatchRenameItem(id, entry.title, next)
        }
        val preview = BatchRenamePreview(items)
        pendingRename = preview
        return preview
    }

    /** Applies the pending preview; entries are renamed only, never removed or reordered. */
    fun applyPendingBatchRename(): Boolean {
        val preview = pendingRename ?: return false
        if (preview.items.isEmpty()) {
            pendingRename = null
            return false
        }
        val newTitles = preview.items.associate { it.chapterId to it.newTitle }
        val before = entries
        val after = entries.map { entry ->
            val title = newTitles[entry.chapterId]
            if (title == null) entry else entry.copy(title = title)
        }
        if (after == before) {
            pendingRename = null
            return false
        }
        renameUndoStack.addLast(before)
        entries = after
        pendingRename = null
        return true
    }

    fun cancelBatchRename() {
        pendingRename = null
    }

    fun undoBatchRename(): Boolean {
        val previous = renameUndoStack.removeLastOrNull() ?: return false
        entries = previous
        return true
    }

    fun canUndoBatchRename(): Boolean = renameUndoStack.isNotEmpty()

    /** Background title filling: updates title only; selection/scroll/filter are untouched. */
    fun updateFilledTitle(chapterId: String, title: String): Boolean {
        if (title.isBlank()) return false
        val index = entries.indexOfFirst { it.chapterId == chapterId }
        if (index < 0) return false
        val current = entries[index]
        if (current.title.isNotBlank()) return false
        val next = entries.toMutableList()
        next[index] = current.copy(title = title)
        entries = next
        return true
    }

    private fun parseChapterNumber(title: String): Int? {
        val trimmed = title.trim()
        var i = trimmed.indexOf('第')
        if (i < 0 || i + 1 >= trimmed.length) return null
        i += 1
        while (i < trimmed.length && (trimmed[i] == ' ' || trimmed[i] == '\u3000' || trimmed[i] == '\u00A0' || trimmed[i] == '\t')) i += 1
        val start = i
        while (i < trimmed.length && trimmed[i] in '0'..'9') i += 1
        if (i == start) return null
        if (i >= trimmed.length || trimmed[i] !in "章节回卷集部篇") return null
        return trimmed.substring(start, i).toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
    }

    companion object {
        private const val MAX_MISSING_SCAN = 100_000
    }
}

/**
 * C07 bounded title backfill: for each blank-title entry, read at most one small window at the
 * start of its first body region and extract the first non-blank line fragment. It never reads
 * a whole chapter, never touches selection/scroll and checks cancellation between entries.
 */
class TocTitleBackfill(
    private val snapshot: TextSnapshot,
    private val maxTitleChars: Int = 24,
    private val maxWindowChars: Int = 64,
) {
    var readCalls: Long = 0L
        private set
    var charsRead: Long = 0L
        private set

    suspend fun backfill(
        controller: TocListController,
        isCancelled: () -> Boolean = { false },
        onTitleFilled: (String, String) -> Unit = { _, _ -> },
    ): Int {
        require(maxTitleChars > 0) { "maxTitleChars must be positive" }
        require(maxWindowChars >= maxTitleChars) { "maxWindowChars must be at least maxTitleChars" }
        var filled = 0
        val targets = controller.entries.filter { it.title.isBlank() }
        val buffer = CharArray(maxWindowChars)
        for (entry in targets) {
            if (isCancelled()) break
            val start = entry.bodyStart.coerceAtLeast(0L)
            val n = snapshot.readInto(start, buffer, 0, maxWindowChars)
            readCalls += 1
            if (n <= 0) continue
            charsRead += n.toLong()
            val title = firstLineFragment(buffer, n)
            if (title.isNotEmpty() && controller.updateFilledTitle(entry.chapterId, title)) {
                filled += 1
                onTitleFilled(entry.chapterId, title)
            }
        }
        return filled
    }

    private fun firstLineFragment(buffer: CharArray, length: Int): String {
        var i = 0
        while (i < length) {
            while (i < length && buffer[i].isWhitespace()) i += 1
            var end = i
            while (end < length && buffer[end] != '\n' && buffer[end] != '\r') end += 1
            if (end > i) {
                val take = minOf(maxTitleChars, end - i)
                return String(buffer, i, take).trim()
            }
            i = end + 1
        }
        return ""
    }
}
