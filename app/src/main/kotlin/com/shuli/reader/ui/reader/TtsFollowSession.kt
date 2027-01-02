package com.shuli.reader.ui.reader

/** T02 follow state. Only a live, visible sentence may be highlighted; stale callbacks are dropped. */
enum class TtsFollowStatus { IDLE, PLAYING, PAUSED, WAITING_FOR_PREFIX, FINISHED }

/** One spoken batch with its chapter-relative UTF-16 source range. */
data class TtsSpokenRange(
    val chapterId: String,
    val chapterOrder: Int,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val text: String,
    val batchId: Long,
)

data class TtsFollowSnapshot(
    val status: TtsFollowStatus,
    val playbackCursor: TtsSpokenRange?,
    val spokenBatches: Int,
    val staleCallbacksDropped: Int,
    val navigationRequests: Int,
    val highlightOnlyEvents: Int,
    val deferredReveals: Int,
    val waitingForChapterId: String?,
    val finished: Boolean,
    val currentUtteranceId: String?,
)

/** Chapter text available to the follow session (title + body, chapter-relative offsets). */
data class TtsFollowChapter(val id: String, val title: String, val text: String)

/** The viewport boundary used for "visible → highlight only, invisible → unified navigation". */
interface TtsFollowViewport {
    fun isVisible(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean
    fun reveal(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean
}

/** Replaceable playback engine; utterance ids carry session/content version/batch/emission. */
interface TtsFollowEngine {
    val name: String
    fun speak(utteranceId: String, text: String): Boolean
    fun stop()
}

/**
 * T02 follow/manual-browse session. Speech instructions carry session id, content version, batch
 * id and a per-emission counter; only the exact live utterance of a PLAYING session may advance
 * playback. Pausing, replaying or switching engines invalidates older emissions. Each spoken
 * batch goes to the viewport only when invisible ("reveal"), otherwise it is highlight-only.
 * Manual browsing stays outside this class: it never mutates the playback cursor, and
 * [returnToPlayback] asks the unified viewport to reveal the cursor again.
 */
class TtsFollowSession(
    val sessionId: Long,
    val contentVersion: Long,
    chapters: List<TtsFollowChapter>,
    readyChapterIds: Set<String>,
    sealed: Boolean,
    private val viewport: TtsFollowViewport,
    engine: TtsFollowEngine,
    private val maxBatchChars: Int = 120,
) {
    private val chapters = chapters.toList()
    private val ready = readyChapterIds.toMutableSet()
    private var sealed = sealed
    private var engine = engine

    private var status = TtsFollowStatus.IDLE
    private var currentChapterIndex = 0
    private var currentBatch: TtsSpokenRange? = null
    private var activeSpeech: ChapterSpeech? = null
    private var playbackCursor: TtsSpokenRange? = null
    private var waitingForChapterId: String? = null
    private var finished = false
    private var nextBatchId = 1L
    private var emission = 0L
    private var currentToken: String? = null
    private var spokenBatches = 0
    private var staleCallbacksDropped = 0
    private var navigationRequests = 0
    private var highlightOnlyEvents = 0
    private var deferredReveals = 0

    init {
        require(this.chapters.isNotEmpty()) { "at least one chapter required" }
        require(sessionId >= 0L && contentVersion >= 0L) { "session/content version must be non-negative" }
        require(maxBatchChars >= 1) { "maxBatchChars must be positive" }
        require(readyChapterIds.all { id -> this.chapters.any { it.id == id } }) { "ready ids must be chapters" }
    }

    /** Begin (or restart) speech at the first batch ending after [sourceStart] in a ready chapter. */
    fun start(chapterId: String, sourceStart: Long = 0L): Boolean {
        val idx = chapters.indexOfFirst { it.id == chapterId }
        if (idx < 0 || chapterId !in ready) return false
        engine.stop()
        currentToken = null
        currentChapterIndex = idx
        waitingForChapterId = null
        finished = false
        status = TtsFollowStatus.PLAYING
        activeSpeech = ChapterSpeech(idx)
        var batch = activeSpeech?.next()
        while (batch != null && batch.sourceEndExclusive <= sourceStart) batch = activeSpeech?.next()
        if (batch == null) {
            advanceAfterChapterEnd()
            return true
        }
        currentBatch = batch
        speakCurrent()
        return true
    }

    /** A start notification is accepted only for the exact live utterance; it never advances. */
    fun onUtteranceStarted(utteranceId: String?): Boolean = accept(utteranceId)

    /**
     * Done notification: only the exact live utterance of a PLAYING session advances playback.
     * Stale, duplicated, paused, old-chapter or old-version callbacks are dropped.
     */
    fun onUtteranceDone(utteranceId: String?): Boolean {
        if (!accept(utteranceId)) return false
        currentToken = null
        val next = activeSpeech?.next()
        if (next != null) {
            currentBatch = next
            speakCurrent()
            return true
        }
        advanceAfterChapterEnd()
        return true
    }

    /** Pause: invalidate the in-flight utterance so its late callback cannot move the viewport. */
    fun pause() {
        if (status != TtsFollowStatus.PLAYING) return
        status = TtsFollowStatus.PAUSED
        currentToken = null
        engine.stop()
    }

    /** Resume: re-speak the current batch with a new emission; pre-pause tokens stay stale. */
    fun resume() {
        if (status != TtsFollowStatus.PAUSED) return
        if (currentBatch == null) return
        status = TtsFollowStatus.PLAYING
        speakCurrent()
    }

    /** Replay the current batch from its start with a fresh emission. */
    fun replay() {
        val batch = currentBatch ?: return
        if (status != TtsFollowStatus.PLAYING && status != TtsFollowStatus.PAUSED) return
        engine.stop()
        status = TtsFollowStatus.PLAYING
        currentBatch = batch
        speakCurrent()
    }

    /** Swap the playback engine; old-engine callbacks become stale, playback cursor is kept. */
    fun switchEngine(engine: TtsFollowEngine) {
        if (engine === this.engine) return
        this.engine.stop()
        this.engine = engine
        currentToken = null
        if (status == TtsFollowStatus.PLAYING) {
            val batch = currentBatch
            if (batch != null) {
                currentBatch = batch
                speakCurrent()
            }
        }
    }

    /** A newly ready chapter prefix arrives (importing). Resume only when waiting for it. */
    fun onChapterAvailable(chapterId: String) {
        if (chapters.none { it.id == chapterId }) return
        ready += chapterId
        if (status != TtsFollowStatus.WAITING_FOR_PREFIX) return
        val waiting = waitingForChapterId
        if (waiting != null) {
            if (waiting == chapterId) {
                startChapterSpeech(chapters.indexOfFirst { it.id == chapterId })
            }
        } else {
            // Waiting at the end of an unsealed book: a later prefix may continue it.
            advanceAfterChapterEnd()
        }
    }

    /** Sealing only finishes the book if playback is already waiting at its real end. */
    fun sealBook() {
        sealed = true
        if (status != TtsFollowStatus.WAITING_FOR_PREFIX) return
        val waiting = waitingForChapterId
        if (waiting == null) {
            status = TtsFollowStatus.FINISHED
            finished = true
        } else if (waiting in ready) {
            startChapterSpeech(chapters.indexOfFirst { it.id == waiting })
        }
    }

    /** Return to the spoken sentence after manual browsing without changing the playback cursor. */
    fun returnToPlayback(): Boolean {
        val batch = playbackCursor ?: return false
        return viewport.reveal(batch.chapterId, batch.sourceStart, batch.sourceEndExclusive)
    }

    fun snapshot(): TtsFollowSnapshot = TtsFollowSnapshot(
        status = status,
        playbackCursor = playbackCursor,
        spokenBatches = spokenBatches,
        staleCallbacksDropped = staleCallbacksDropped,
        navigationRequests = navigationRequests,
        highlightOnlyEvents = highlightOnlyEvents,
        deferredReveals = deferredReveals,
        waitingForChapterId = waitingForChapterId,
        finished = finished,
        currentUtteranceId = currentToken,
    )

    private fun accept(utteranceId: String?): Boolean {
        if (status != TtsFollowStatus.PLAYING || utteranceId == null || !isCurrent(utteranceId)) {
            staleCallbacksDropped++
            return false
        }
        return true
    }

    private fun isCurrent(id: String): Boolean {
        if (id != currentToken) return false
        val parts = id.split(':')
        if (parts.size != 5 || parts[0] != "shuli") return false
        val s = parts[1].toLongOrNull() ?: return false
        val v = parts[2].toLongOrNull() ?: return false
        val b = parts[3].toLongOrNull() ?: return false
        val e = parts[4].toLongOrNull() ?: return false
        return s == sessionId && v == contentVersion && b == currentBatch?.batchId && e == emission
    }

    private fun speakCurrent() {
        val batch = currentBatch ?: return
        playbackCursor = batch
        emission++
        val token = "shuli:$sessionId:$contentVersion:${batch.batchId}:$emission"
        currentToken = token
        spokenBatches++
        show(batch)
        engine.speak(token, batch.text)
    }

    private fun show(batch: TtsSpokenRange) {
        if (viewport.isVisible(batch.chapterId, batch.sourceStart, batch.sourceEndExclusive)) {
            highlightOnlyEvents++
        } else {
            navigationRequests++
            if (!viewport.reveal(batch.chapterId, batch.sourceStart, batch.sourceEndExclusive)) {
                deferredReveals++
            }
        }
    }

    private fun startChapterSpeech(index: Int) {
        currentChapterIndex = index
        waitingForChapterId = null
        activeSpeech = ChapterSpeech(index)
        val first = activeSpeech?.next()
        if (first == null) {
            advanceAfterChapterEnd()
            return
        }
        currentBatch = first
        status = TtsFollowStatus.PLAYING
        speakCurrent()
    }

    /** Cross-chapter: wait for the immediate next chapter's prefix, never skip or finish early. */
    private fun advanceAfterChapterEnd() {
        currentToken = null
        var idx = currentChapterIndex + 1
        while (true) {
            if (idx >= chapters.size) {
                waitingForChapterId = null
                if (sealed) {
                    status = TtsFollowStatus.FINISHED
                    finished = true
                } else {
                    status = TtsFollowStatus.WAITING_FOR_PREFIX
                }
                return
            }
            val chapter = chapters[idx]
            if (chapter.id !in ready) {
                currentChapterIndex = idx
                waitingForChapterId = chapter.id
                status = TtsFollowStatus.WAITING_FOR_PREFIX
                return
            }
            currentChapterIndex = idx
            activeSpeech = ChapterSpeech(idx)
            val first = activeSpeech?.next()
            if (first != null) {
                waitingForChapterId = null
                currentBatch = first
                status = TtsFollowStatus.PLAYING
                speakCurrent()
                return
            }
            idx++
        }
    }

    /**
     * Bounded per-chapter batch producer: feeds at most 4096 chars per step into T01's
     * [SentenceCursor] and keeps only batches that are not spoken yet. No full-chapter batch list
     * is retained; moving forward discards consumed batches.
     */
    private inner class ChapterSpeech(private val index: Int) {
        private val chapter = chapters[index]
        private var cursor: SentenceCursor? = null
        private var pos = 0
        private var exhausted = false
        private val pending = ArrayDeque<TtsSpokenRange>()

        fun next(): TtsSpokenRange? {
            if (cursor == null) {
                cursor = SentenceCursor(maxChars = maxBatchChars, startSourceOffset = 0L) { batch ->
                    pending.addLast(
                        TtsSpokenRange(
                            chapterId = chapter.id,
                            chapterOrder = index,
                            sourceStart = batch.sourceStart,
                            sourceEndExclusive = batch.sourceEndExclusive,
                            text = batch.text,
                            batchId = nextBatchId++,
                        ),
                    )
                }
            }
            while (pending.isEmpty() && !exhausted) {
                if (pos < chapter.text.length) {
                    val end = minOf(chapter.text.length, pos + 4096)
                    cursor!!.append(chapter.text.substring(pos, end))
                    pos = end
                } else {
                    cursor!!.finish()
                    exhausted = true
                }
            }
            return pending.removeFirstOrNull()
        }
    }
}
