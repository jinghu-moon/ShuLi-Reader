package com.shuli.reader.data

class StaleStructureDraftException(message: String) : IllegalStateException(message)

class StructureDraftException(message: String) : IllegalStateException(message)

data class StructureDraftChapter(
    val chapterId: String,
    val start: Long,
    val end: Long,
    val headingStart: Long,
    val headingEnd: Long,
    val title: String,
    val kind: String = "body",
    val ordinal: Int = 0,
) {
    init {
        require(chapterId.isNotBlank()) { "Chapter id must not be blank" }
        require(start >= 0L && end >= start) { "Invalid chapter range $start..$end" }
        require(headingStart >= start && headingEnd <= end && headingStart <= headingEnd) {
            "Heading range $headingStart..$headingEnd outside chapter $start..$end"
        }
    }
}

data class DraftSplitMapping(
    val sourceChapterId: String,
    val resultingChapterIds: List<String>,
)

data class DraftMergeMapping(
    val sourceChapterIds: List<String>,
    val resultingChapterId: String,
)

/**
 * C06 complete structure draft over one immutable content revision. Chapters always tile the
 * whole source; operations never alter text or anchors and unchanged chapters keep their ids.
 * [specDigest] binds the draft to the rule/segmentation spec it was produced with.
 */
data class StructureDraft(
    val draftId: String,
    val bookId: String,
    val revisionId: String,
    val baseStructureId: String,
    val specDigest: ByteArray,
    val chapters: List<StructureDraftChapter>,
    val splits: List<DraftSplitMapping> = emptyList(),
    val merges: List<DraftMergeMapping> = emptyList(),
) {
    fun normalized(): StructureDraft =
        copy(chapters = chapters.mapIndexed { index, chapter -> chapter.copy(ordinal = index) })

    companion object {
        private const val LIST_SEPARATOR = '\u0001'

        internal fun joinIds(ids: List<String>): String = ids.joinToString(LIST_SEPARATOR.toString())
        internal fun splitIds(raw: String): List<String> =
            if (raw.isEmpty()) emptyList() else raw.split(LIST_SEPARATOR).filter { it.isNotEmpty() }
    }
}

enum class StructureDraftState(val dbValue: String) {
    Editing("editing"),
    Committed("committed"),
    Discarded("discarded"),
}

internal fun structureDraftStateFromDb(value: String): StructureDraftState =
    StructureDraftState.entries.firstOrNull { it.dbValue == value }
        ?: throw ContentMetadataException("Unknown structure draft state: $value")

data class StructureDraftRecord(
    val draft: StructureDraft,
    val state: StructureDraftState,
    val createdAt: Long,
    val updatedAt: Long,
)

/** C06 pure policy: structural completeness and staleness against the committed root/spec. */
object StructureDraftPolicy {
    fun validateChapters(chapters: List<StructureDraftChapter>, revisionLength: Long? = null) {
        if (chapters.isEmpty()) {
            if (revisionLength != null && revisionLength != 0L) {
                throw StructureDraftException("A non-empty revision needs chapters")
            }
            return
        }
        val ids = HashSet<String>()
        var cursor = 0L
        for ((index, chapter) in chapters.withIndex()) {
            if (chapter.chapterId.isBlank() || !ids.add(chapter.chapterId)) {
                throw StructureDraftException("Duplicate or blank chapter id ${chapter.chapterId}")
            }
            if (chapter.start != cursor) {
                throw StructureDraftException("Chapters must be contiguous at $cursor, got ${chapter.start}")
            }
            if (chapter.ordinal != index) {
                throw StructureDraftException("Chapter ordinal must be sequential at $index")
            }
            cursor = chapter.end
        }
        if (revisionLength != null && cursor != revisionLength) {
            throw StructureDraftException("Chapters end at $cursor but revision length is $revisionLength")
        }
    }

    /** Returns a human-readable stale reason, or null when the draft may be committed. */
    fun staleReason(
        draft: StructureDraft,
        currentRevisionId: String?,
        currentStructureId: String?,
        currentSpecDigest: ByteArray?,
    ): String? {
        if (currentRevisionId != draft.revisionId) {
            return "Content revision changed from ${draft.revisionId} to $currentRevisionId"
        }
        if (currentStructureId != draft.baseStructureId) {
            return "Structure changed from ${draft.baseStructureId} to $currentStructureId"
        }
        if (currentSpecDigest == null || !draft.specDigest.contentEquals(currentSpecDigest)) {
            return "Segmentation rules/spec changed after the draft was previewed"
        }
        return null
    }
}

/**
 * C06 structure draft editor. All operations return a new immutable draft; [undo] reverts the
 * last operation. Unchanged chapter ids are preserved across rename/split/merge/ignore, and
 * split/merge mappings are recorded so later tasks can translate anchors/history.
 */
class StructureDraftEditor(initial: StructureDraft) {
    private val initialDraft = initial.normalized()
    private val undoStack = ArrayDeque<StructureDraft>()
    private var draft = initialDraft

    val current: StructureDraft get() = draft
    val canUndo: Boolean get() = undoStack.isNotEmpty()

    private fun mutate(next: StructureDraft): StructureDraft {
        undoStack.addLast(draft)
        draft = next.normalized()
        return draft
    }

    fun ignoreHeading(chapterId: String): StructureDraft {
        val index = indexOf(chapterId)
        val target = draft.chapters[index]
        if (target.headingStart == target.headingEnd && target.kind == "body") return draft
        val chapters = draft.chapters.toMutableList()
        if (chapters.size == 1) {
            chapters[index] = target.copy(headingStart = target.start, headingEnd = target.start)
            return mutate(draft.copy(chapters = chapters))
        }
        if (index > 0) {
            val previous = chapters[index - 1]
            chapters[index - 1] = previous.copy(end = target.end)
            chapters.removeAt(index)
            return mutate(
                draft.copy(
                    chapters = chapters,
                    merges = draft.merges + DraftMergeMapping(listOf(previous.chapterId, target.chapterId), previous.chapterId),
                ),
            )
        }
        val next = chapters[1]
        chapters[1] = next.copy(start = target.start)
        chapters.removeAt(0)
        return mutate(
            draft.copy(
                chapters = chapters,
                merges = draft.merges + DraftMergeMapping(listOf(target.chapterId, next.chapterId), next.chapterId),
            ),
        )
    }

    fun splitChapter(chapterId: String, offset: Long, newChapterId: String, secondTitle: String? = null): StructureDraft {
        val index = indexOf(chapterId)
        val target = draft.chapters[index]
        if (offset <= target.start || offset >= target.end) {
            throw StructureDraftException("Split offset $offset must be strictly inside ${target.start}..${target.end}")
        }
        if (offset < target.headingEnd && target.headingEnd > target.headingStart) {
            throw StructureDraftException("Split offset $offset must not cut the heading range ${target.headingStart}..${target.headingEnd}")
        }
        if (newChapterId.isBlank() || draft.chapters.any { it.chapterId == newChapterId }) {
            throw StructureDraftException("Split chapter id $newChapterId must be new and non-blank")
        }
        val first = target.copy(end = offset)
        val second = target.copy(
            chapterId = newChapterId,
            start = offset,
            headingStart = offset,
            headingEnd = offset,
            title = secondTitle ?: target.title,
            kind = "split",
        )
        val chapters = draft.chapters.toMutableList()
        chapters[index] = first
        chapters.add(index + 1, second)
        return mutate(
            draft.copy(
                chapters = chapters,
                splits = draft.splits + DraftSplitMapping(target.chapterId, listOf(target.chapterId, newChapterId)),
            ),
        )
    }

    fun mergeChapters(firstChapterId: String, secondChapterId: String): StructureDraft {
        val firstIndex = indexOf(firstChapterId)
        val secondIndex = indexOf(secondChapterId)
        if (secondIndex != firstIndex + 1) {
            throw StructureDraftException("Only adjacent chapters can be merged: $firstChapterId + $secondChapterId")
        }
        val first = draft.chapters[firstIndex]
        val second = draft.chapters[secondIndex]
        val chapters = draft.chapters.toMutableList()
        chapters[firstIndex] = first.copy(end = second.end)
        chapters.removeAt(secondIndex)
        return mutate(
            draft.copy(
                chapters = chapters,
                merges = draft.merges + DraftMergeMapping(listOf(first.chapterId, second.chapterId), first.chapterId),
            ),
        )
    }

    fun renameChapter(chapterId: String, newTitle: String): StructureDraft {
        if (newTitle.isBlank()) throw StructureDraftException("Chapter title must not be blank")
        val index = indexOf(chapterId)
        val chapters = draft.chapters.toMutableList()
        chapters[index] = chapters[index].copy(title = newTitle)
        return mutate(draft.copy(chapters = chapters))
    }

    fun undo(): StructureDraft {
        if (undoStack.isEmpty()) return draft
        draft = undoStack.removeLast()
        return draft
    }

    fun resetToInitial(): StructureDraft {
        undoStack.clear()
        draft = initialDraft
        return draft
    }

    private fun indexOf(chapterId: String): Int {
        val index = draft.chapters.indexOfFirst { it.chapterId == chapterId }
        if (index < 0) throw StructureDraftException("Unknown chapter $chapterId")
        return index
    }
}
