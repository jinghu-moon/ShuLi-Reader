package com.shuli.reader.ui.reader

/** T04 auto-read modes: paged waits for a visible commit; scroll accumulates frame-time displacement. */
enum class AutoReadMode { PAGED, SCROLL }

enum class AutoReadState {
    IDLE,
    RUNNING,
    WAITING_COMMIT,
    WAITING_FOR_END,
    PAUSED_BY_USER,
    PAUSED_BY_SPEECH,
    PAUSED_BY_INTERACTION,
    FINISHED,
}

enum class AutoReadPauseReason { MENU, DRAG, SELECTION, SETTINGS, BACKGROUND }

enum class AutoReadEnd { NONE, END_UNSEALED, END_SEALED }

/** The only viewport boundary auto-read may drive (one driver at a time, N02/N03 shared gate). */
interface AutoReadViewport {
    fun atEnd(): AutoReadEnd
    /** Queue one forward page turn; false means it could not start. */
    fun requestPageTurn(seq: Long): Boolean
    /** Apply a scroll delta (positive forward) and return how many pixels were consumed. */
    fun scrollBy(seq: Long, deltaPx: Float): Float
}

data class AutoReadSnapshot(
    val state: AutoReadState,
    val mode: AutoReadMode,
    val speed: Float,
    val innerState: AutoReadState,
    val outstandingTurn: Long?,
    val totalTurns: Int,
    val totalScrolledPx: Float,
    val turnRequests: Int,
    val scrollRequests: Int,
    val lateCallbacksIgnored: Int,
    val frames: Int,
)

/**
 * T04 auto-read clock. One driver at a time:
 * - PAGED: the countdown starts on the first running frame and restarts exactly at each accepted
 *   visible page commit (`onPageCommitted`); while a turn waits for slow prefetch no additional
 *   turn is requested; speed scales the interval. At an unsealed end the clock waits for content
 *   without looping, at a sealed end it finishes.
 * - SCROLL: displacement is derived from frame time (`min(gap, maxFrameGapMs)`), accumulated in
 *   fractional pixels and emitted in whole pixels, so 60 Hz and 120 Hz agree within a pixel and a
 *   long stall cannot jump pages; speed scales next-frame displacement.
 * - The user pause, speech following and any active interaction (menu/drag/selection/settings/
 *   background) pause the clock, cancel a pending paged turn and invalidate its late commit;
 *   releasing them re-times from a fresh frame (or fresh commit), never from stale time.
 */
class AutoReadClockSession(
    private val viewport: AutoReadViewport,
    val pageIntervalMs: Long = 8_000L,
    val scrollPxPerSecond: Float = 60f,
    initialMode: AutoReadMode = AutoReadMode.PAGED,
    val maxFrameGapMs: Long = 100L,
) {
    init {
        require(pageIntervalMs > 0L) { "pageIntervalMs must be positive" }
        require(scrollPxPerSecond > 0f) { "scrollPxPerSecond must be positive" }
        require(maxFrameGapMs > 0L) { "maxFrameGapMs must be positive" }
    }

    private var mode = initialMode
    private var inner = AutoReadState.IDLE
    private var userPaused = false
    private var speechActive = false
    private val interactions = LinkedHashSet<AutoReadPauseReason>()
    private var speed = 1f
    private var seq = 0L
    private var outstandingTurn: Long? = null
    private var countdownStart: Long? = null
    private var lastFrameMs: Long? = null
    private var residualPx = 0f
    private var totalTurns = 0
    private var totalScrolledPx = 0f
    private var turnRequests = 0
    private var scrollRequests = 0
    private var lateCallbacksIgnored = 0
    private var frames = 0

    private fun displayState(): AutoReadState = when (inner) {
        AutoReadState.IDLE, AutoReadState.FINISHED -> inner
        else -> when {
            userPaused -> AutoReadState.PAUSED_BY_USER
            speechActive -> AutoReadState.PAUSED_BY_SPEECH
            interactions.isNotEmpty() -> AutoReadState.PAUSED_BY_INTERACTION
            else -> inner
        }
    }

    fun start() {
        if (inner == AutoReadState.IDLE || inner == AutoReadState.FINISHED) {
            inner = AutoReadState.RUNNING
        }
        userPaused = false
        resetTiming()
    }

    /** Explicit user pause; dominates late commits, interactions and speech changes. */
    fun pause() {
        if (inner == AutoReadState.IDLE || inner == AutoReadState.FINISHED) return
        userPaused = true
        cancelPendingTurn()
        resetTiming()
    }

    fun resume() {
        if (!userPaused) return
        userPaused = false
        resetTiming()
    }

    fun beginInteraction(reason: AutoReadPauseReason) {
        if (inner == AutoReadState.IDLE || inner == AutoReadState.FINISHED) return
        if (interactions.add(reason)) {
            cancelPendingTurn()
            resetTiming()
        }
    }

    fun endInteraction(reason: AutoReadPauseReason) {
        if (interactions.remove(reason) && interactions.isEmpty()) resetTiming()
    }

    /** Speech following and auto-read are mutually exclusive viewport drivers. */
    fun setSpeechActive(active: Boolean) {
        if (speechActive == active) return
        speechActive = active
        if (active) cancelPendingTurn()
        resetTiming()
    }

    fun setSpeed(factor: Float) {
        speed = factor.coerceIn(0.5f, 2.5f)
    }

    fun setMode(mode: AutoReadMode) {
        if (this.mode == mode) return
        this.mode = mode
        cancelPendingTurn()
        resetTiming()
    }

    /** Drive the clock from a frame callback timestamp (milliseconds, monotonic). */
    fun onFrame(nowMs: Long) {
        frames++
        if (displayState() != AutoReadState.RUNNING) return
        when (mode) {
            AutoReadMode.PAGED -> pagedFrame(nowMs)
            AutoReadMode.SCROLL -> scrollFrame(nowMs)
        }
    }

    /**
     * Accept the visible commit of the currently outstanding auto turn. Anything else
     * (stale sequence, duplicate, commit during pause/interaction/speech) is ignored.
     */
    fun onPageCommitted(seq: Long, atMs: Long): Boolean {
        if (inner != AutoReadState.WAITING_COMMIT || outstandingTurn != seq ||
            userPaused || speechActive || interactions.isNotEmpty()
        ) {
            lateCallbacksIgnored++
            return false
        }
        outstandingTurn = null
        inner = AutoReadState.RUNNING
        totalTurns++
        countdownStart = atMs
        return true
    }

    /** New content arrived (prefix / seal) while waiting at an unsealed end. */
    fun onContentAvailable() {
        if (inner != AutoReadState.WAITING_FOR_END) return
        inner = AutoReadState.RUNNING
        outstandingTurn = null
        resetTiming()
    }

    fun snapshot(): AutoReadSnapshot = AutoReadSnapshot(
        state = displayState(),
        mode = mode,
        speed = speed,
        innerState = inner,
        outstandingTurn = outstandingTurn,
        totalTurns = totalTurns,
        totalScrolledPx = totalScrolledPx,
        turnRequests = turnRequests,
        scrollRequests = scrollRequests,
        lateCallbacksIgnored = lateCallbacksIgnored,
        frames = frames,
    )

    private fun pagedFrame(nowMs: Long) {
        val start = countdownStart
        if (start == null) {
            countdownStart = nowMs
            return
        }
        val elapsed = nowMs - start
        if (elapsed <= 0L) return
        if (elapsed.toDouble() * speed.toDouble() < pageIntervalMs.toDouble()) return
        when (viewport.atEnd()) {
            AutoReadEnd.END_SEALED -> {
                inner = AutoReadState.FINISHED
                outstandingTurn = null
                return
            }
            AutoReadEnd.END_UNSEALED -> {
                inner = AutoReadState.WAITING_FOR_END
                outstandingTurn = null
                return
            }
            AutoReadEnd.NONE -> Unit
        }
        val id = ++seq
        outstandingTurn = id
        inner = AutoReadState.WAITING_COMMIT
        turnRequests++
        if (!viewport.requestPageTurn(id)) {
            // The viewport could not start the turn; retry after a fresh interval.
            outstandingTurn = null
            inner = AutoReadState.RUNNING
            countdownStart = nowMs
        }
    }

    private fun scrollFrame(nowMs: Long) {
        val last = lastFrameMs
        lastFrameMs = nowMs
        if (last == null) return
        val gap = nowMs - last
        if (gap <= 0L) return
        val dt = minOf(gap, maxFrameGapMs)
        residualPx += dt.toFloat() * scrollPxPerSecond * speed / 1000f
        val whole = residualPx.toInt()
        if (whole <= 0) return
        val id = ++seq
        scrollRequests++
        val asked = whole.toFloat()
        val consumed = viewport.scrollBy(id, asked).coerceIn(0f, asked)
        totalScrolledPx += consumed
        residualPx -= consumed
        if (consumed < asked) {
            when (viewport.atEnd()) {
                AutoReadEnd.END_SEALED -> inner = AutoReadState.FINISHED
                AutoReadEnd.END_UNSEALED -> inner = AutoReadState.WAITING_FOR_END
                AutoReadEnd.NONE -> Unit
            }
        }
    }

    private fun cancelPendingTurn() {
        if (outstandingTurn != null) {
            outstandingTurn = null
            if (inner == AutoReadState.WAITING_COMMIT) inner = AutoReadState.RUNNING
        }
    }

    private fun resetTiming() {
        countdownStart = null
        lastFrameMs = null
        residualPx = 0f
    }
}
