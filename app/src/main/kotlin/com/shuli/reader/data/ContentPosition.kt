package com.shuli.reader.data

import reader.layout.AnchorAffinity

/**
 * S05: authoritative reading position is bound to the book, the immutable content revision and
 * an absolute UTF-16 offset with affinity. Chapter ordinals, page numbers and layout keys are
 * derived hints and never stored here.
 */
data class ContentReadingPosition(
    val bookId: String,
    val revisionId: String,
    val utf16: Long,
    val affinity: AnchorAffinity = AnchorAffinity.After,
    val context: String = "",
    val writeSequence: Long = 0L,
    val updatedAt: Long = 0L,
) {
    init {
        require(bookId.isNotBlank()) { "Reading position requires a book id" }
        require(revisionId.isNotBlank()) { "Reading position requires a content revision id" }
        require(utf16 >= 0L) { "Reading position offset must be non-negative" }
        require(writeSequence >= 0L) { "Reading position write sequence must be non-negative" }
    }
}

/**
 * S05 bookmark: stable identity plus the same revision-bound anchor as a reading position.
 * Removing a bookmark only removes this association; source text and structure stay untouched.
 */
data class ContentBookmark(
    val bookmarkId: String,
    val bookId: String,
    val revisionId: String,
    val utf16: Long,
    val affinity: AnchorAffinity = AnchorAffinity.After,
    val context: String = "",
    val label: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val writeSequence: Long = 0L,
) {
    init {
        require(bookmarkId.isNotBlank()) { "Bookmark requires an id" }
        require(bookId.isNotBlank()) { "Bookmark requires a book id" }
        require(revisionId.isNotBlank()) { "Bookmark requires a content revision id" }
        require(utf16 >= 0L) { "Bookmark offset must be non-negative" }
        require(writeSequence >= 0L) { "Bookmark write sequence must be non-negative" }
    }
}

/** S05 pure acceptance rules shared by the SQLite store and JVM contract tests. */
internal object PositionWritePolicy {
    /** A positional save may only target the currently committed content revision. */
    fun acceptsRevision(candidateRevision: String, activeRevision: String?): Boolean =
        activeRevision != null && candidateRevision.isNotBlank() && candidateRevision == activeRevision

    /** Sequence numbers are strictly increasing; equal or older saves are late and must be dropped. */
    fun acceptsSequence(currentSequence: Long?, incomingSequence: Long): Boolean =
        incomingSequence >= 0L && (currentSequence == null || incomingSequence > currentSequence)

    /** Offsets may point one past the last code unit (end anchor) but never beyond the revision. */
    fun anchorFits(utf16: Long, revisionLength: Long): Boolean =
        revisionLength >= 0L && utf16 in 0L..revisionLength
}
