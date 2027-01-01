package com.shuli.reader.data

/**
 * S06: shelf metadata contributed by the shelf presentation layer (title, author, cover,
 * category/group, manual order and display progress). Metadata only decorates rows that the
 * committed root or an explicit import task makes visible; it can never grant visibility.
 */
data class ShelfBookMetadata(
    val bookId: String,
    val title: String,
    val author: String = "",
    val coverRef: String? = null,
    val groupId: String? = null,
    val manualOrder: Int = Int.MAX_VALUE,
    val importedAt: Long = 0L,
    val lastReadAt: Long = 0L,
    val lastEditAt: Long = 0L,
    val isPinned: Boolean = false,
    val progress: Float = 0f,
    val isFinished: Boolean = false,
    val byteSize: Long = 0L,
)

enum class ShelfTaskState { Importing, Failed }

/** A task explicitly registered by the import coordinator. It is never a committed version. */
data class ShelfImportTask(
    val bookId: String,
    val title: String,
    val state: ShelfTaskState,
)

enum class ShelfEntryState { Ready, Importing, Failed }

/** One shelf row. Only [ShelfEntryState.Ready] carries a readable revision and position. */
data class ShelfBookEntry(
    val bookId: String,
    val title: String,
    val author: String = "",
    val coverRef: String? = null,
    val groupId: String? = null,
    val manualOrder: Int = Int.MAX_VALUE,
    val importedAt: Long = 0L,
    val lastReadAt: Long = 0L,
    val lastEditAt: Long = 0L,
    val isPinned: Boolean = false,
    val progress: Float = 0f,
    val isFinished: Boolean = false,
    val byteSize: Long = 0L,
    val state: ShelfEntryState,
    val revisionId: String? = null,
    val position: ContentReadingPosition? = null,
)

/** A snapshot is either a locked empty shelf or the filtered/sorted visible rows. */
data class ShelfSnapshot(
    val entries: List<ShelfBookEntry> = emptyList(),
    val locked: Boolean = false,
    val hiddenCount: Int = 0,
    val generation: Long = 0L,
)

/**
 * S06 reader session bound to one committed revision and one shelf visibility generation.
 * Locking, switching groups or changing hidden groups invalidates older sessions, so a
 * late-returning reader cannot expose previews or reading history while locked/hidden.
 */
data class ShelfSession(
    val bookId: String,
    val revisionId: String,
    val generation: Long,
    val position: ContentReadingPosition?,
    val lastReadAt: Long?,
)

class ShelfSessionBinding(
    private val store: ContentMetadataStore,
    private val metadata: Map<String, ShelfBookMetadata> = emptyMap(),
    private val tasks: List<ShelfImportTask> = emptyList(),
) {
    private var locked = false
    private var hiddenGroupIds: Set<String> = emptySet()
    private var selectedGroupId: String? = null
    private var generationValue = 0L
    private var activeSession: ShelfSession? = null

    private fun invalidate() {
        generationValue += 1L
        activeSession = null
    }

    fun setLocked(value: Boolean) {
        if (locked == value) return
        locked = value
        invalidate()
    }

    fun setHiddenGroups(ids: Set<String>) {
        val next = ids.toSet()
        if (hiddenGroupIds == next) return
        hiddenGroupIds = next
        invalidate()
    }

    fun selectGroup(groupId: String?) {
        if (selectedGroupId == groupId) return
        selectedGroupId = groupId
        invalidate()
    }

    fun generation(): Long = generationValue

    fun snapshot(
        sort: ShelfSort = ShelfSort.RecentRead,
        ascending: Boolean = sort.defaultAscending,
        pinFirst: Boolean = true,
    ): ShelfSnapshot {
        if (locked) {
            return ShelfSnapshot(entries = emptyList(), locked = true, hiddenCount = 0, generation = generationValue)
        }
        val visible = ArrayList<ShelfBookEntry>()
        var hiddenCount = 0
        for (entry in visibleEntries()) {
            if (entry.groupId != null && entry.groupId in hiddenGroupIds) {
                hiddenCount += 1
                continue
            }
            if (selectedGroupId != null && entry.groupId != selectedGroupId) continue
            visible += entry
        }
        val keyOrder = Comparator<ShelfBookEntry> { a, b ->
            val compared = when (sort) {
                ShelfSort.RecentRead -> a.lastReadAt.compareTo(b.lastReadAt)
                ShelfSort.RecentImport -> a.importedAt.compareTo(b.importedAt)
                ShelfSort.RecentEdit -> a.lastEditAt.compareTo(b.lastEditAt)
                ShelfSort.Title -> a.title.lowercase().compareTo(b.title.lowercase())
                ShelfSort.Author -> a.author.lowercase().compareTo(b.author.lowercase())
                ShelfSort.Progress -> a.progress.compareTo(b.progress)
                ShelfSort.Size -> a.byteSize.compareTo(b.byteSize)
                ShelfSort.Manual -> a.manualOrder.compareTo(b.manualOrder)
            }
            when {
                compared != 0 -> if (ascending) compared else -compared
                else -> a.bookId.compareTo(b.bookId)
            }
        }
        val ordered = if (pinFirst) {
            visible.sortedWith { a, b ->
                val pinned = b.isPinned.compareTo(a.isPinned)
                if (pinned != 0) pinned else keyOrder.compare(a, b)
            }
        } else {
            visible.sortedWith(keyOrder)
        }
        return ShelfSnapshot(
            entries = ordered,
            locked = false,
            hiddenCount = hiddenCount,
            generation = generationValue,
        )
    }

    fun openSession(bookId: String): ShelfSession? {
        if (locked) return null
        val entry = visibleEntries().firstOrNull { it.bookId == bookId } ?: return null
        if (!isAccessible(entry) || entry.state != ShelfEntryState.Ready) return null
        val revisionId = entry.revisionId ?: return null
        val session = ShelfSession(
            bookId = bookId,
            revisionId = revisionId,
            generation = generationValue,
            position = entry.position,
            lastReadAt = entry.lastReadAt,
        )
        activeSession = session
        return session
    }

    fun isSessionValid(session: ShelfSession): Boolean {
        if (locked) return false
        if (session.generation != generationValue || activeSession != session) return false
        return currentReadyEntry(session.bookId, session.revisionId) != null
    }

    fun sessionSnapshot(session: ShelfSession): ShelfSession? {
        if (!isSessionValid(session)) return null
        val entry = currentReadyEntry(session.bookId, session.revisionId) ?: return null
        return session.copy(position = entry.position, lastReadAt = entry.lastReadAt)
    }

    fun closeSession(session: ShelfSession) {
        if (activeSession == session) activeSession = null
    }

    private fun isAccessible(entry: ShelfBookEntry): Boolean {
        if (entry.groupId != null && entry.groupId in hiddenGroupIds) return false
        if (selectedGroupId != null && entry.groupId != selectedGroupId) return false
        return true
    }

    private fun currentReadyEntry(bookId: String, revisionId: String): ShelfBookEntry? {
        val entry = visibleEntries().firstOrNull { it.bookId == bookId } ?: return null
        if (entry.state != ShelfEntryState.Ready || entry.revisionId != revisionId) return null
        if (!isAccessible(entry)) return null
        return entry
    }

    /** Rows from committed roots or explicit tasks; metadata never makes a book visible. */
    private fun visibleEntries(): List<ShelfBookEntry> {
        val byBook = LinkedHashMap<String, ShelfBookEntry>()
        for (summary in store.listBookSummaries()) {
            val root = if (summary.importState == "ready" && summary.activeRevision != null) {
                runCatching { store.readRoot(summary.bookId) }.getOrNull()
            } else {
                null
            }
            if (root != null) {
                val position = store.readReadingPosition(summary.bookId)
                    ?.takeIf { it.revisionId == root.activeRevision }
                byBook[summary.bookId] = buildEntry(
                    bookId = summary.bookId,
                    title = metadata[summary.bookId]?.title ?: summary.bookId,
                    state = ShelfEntryState.Ready,
                    revisionId = root.activeRevision,
                    position = position,
                )
            } else {
                val task = tasks.firstOrNull { it.bookId == summary.bookId } ?: continue
                byBook[summary.bookId] = taskEntry(task)
            }
        }
        for (task in tasks) {
            if (byBook.containsKey(task.bookId)) continue
            // An explicit task may precede the book row while import setup is still running.
            byBook[task.bookId] = taskEntry(task)
        }
        return byBook.values.toList()
    }

    private fun taskEntry(task: ShelfImportTask): ShelfBookEntry {
        return buildEntry(
            bookId = task.bookId,
            title = task.title,
            state = when (task.state) {
                ShelfTaskState.Importing -> ShelfEntryState.Importing
                ShelfTaskState.Failed -> ShelfEntryState.Failed
            },
            revisionId = null,
            position = null,
        )
    }

    private fun buildEntry(
        bookId: String,
        title: String,
        state: ShelfEntryState,
        revisionId: String?,
        position: ContentReadingPosition?,
    ): ShelfBookEntry {
        val meta = metadata[bookId]
        return ShelfBookEntry(
            bookId = bookId,
            title = title,
            author = meta?.author ?: "",
            coverRef = meta?.coverRef,
            groupId = meta?.groupId,
            manualOrder = meta?.manualOrder ?: Int.MAX_VALUE,
            importedAt = meta?.importedAt ?: 0L,
            lastReadAt = meta?.lastReadAt ?: 0L,
            lastEditAt = meta?.lastEditAt ?: 0L,
            isPinned = meta?.isPinned ?: false,
            progress = meta?.progress ?: 0f,
            isFinished = meta?.isFinished ?: false,
            byteSize = meta?.byteSize ?: 0L,
            state = state,
            revisionId = revisionId,
            position = position,
        )
    }
}
