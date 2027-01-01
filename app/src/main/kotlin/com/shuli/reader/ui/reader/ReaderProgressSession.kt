package com.shuli.reader.ui.reader

/**
 * N05: visible-position persistence session.
 *
 * Only an actually drawn/committed anchor (page start or first visible scroll line) may advance
 * the sequence. Background/exit flushes the newest visible snapshot; a save with an older
 * sequence must never clear a newer pending snapshot or overwrite the persisted position.
 */
internal data class ReadingAnchor(
    val chapterIndex: Int,
    val charOffset: Int,
    val ratio: Float,
    val scrollOffset: Int = 0,
    val endOffset: Int = 0,
)

internal data class ReadingProgressSnapshot(
    val sequence: Long,
    val anchor: ReadingAnchor,
)

internal class ReaderProgressSession(initialSequence: Long = 0L) {
    private var nextSequence = initialSequence.coerceAtLeast(0L)
    private var persistedSequence = initialSequence.coerceAtLeast(0L)
    private var latestAnchor: ReadingAnchor? = null
    private var pending: ReadingProgressSnapshot? = null

    val sequence: Long get() = nextSequence
    val currentAnchor: ReadingAnchor? get() = latestAnchor
    val pendingSnapshot: ReadingProgressSnapshot? get() = pending

    /** Records a visibly drawn anchor. Returns a new save snapshot, or null if unchanged. */
    fun onVisible(anchor: ReadingAnchor): ReadingProgressSnapshot? {
        val normalized = ReadingAnchor(
            chapterIndex = anchor.chapterIndex.coerceAtLeast(0),
            charOffset = anchor.charOffset.coerceAtLeast(0),
            ratio = if (anchor.ratio.isFinite()) anchor.ratio.coerceIn(0f, 1f) else 0f,
            scrollOffset = anchor.scrollOffset.coerceAtLeast(0),
            endOffset = anchor.endOffset.coerceAtLeast(0),
        )
        if (normalized == latestAnchor) return null
        latestAnchor = normalized
        nextSequence += 1L
        return ReadingProgressSnapshot(nextSequence, normalized).also { pending = it }
    }

    /** Background/onDispose flush uses the newest visible anchor, never a pending jump target. */
    fun snapshotForBackground(): ReadingProgressSnapshot? {
        if (latestAnchor == null) return null
        return pending
    }

    /** Marks the matching pending snapshot persisted; a stale completion returns false. */
    fun onSaved(snapshot: ReadingProgressSnapshot): Boolean {
        if (snapshot.sequence > persistedSequence) persistedSequence = snapshot.sequence
        val current = pending ?: return false
        if (snapshot.sequence != current.sequence) return false
        pending = null
        return true
    }

    /** True when [snapshot] belongs to an older persisted generation and must be rejected. */
    fun isStale(snapshot: ReadingProgressSnapshot): Boolean =
        snapshot.sequence < persistedSequence
}
