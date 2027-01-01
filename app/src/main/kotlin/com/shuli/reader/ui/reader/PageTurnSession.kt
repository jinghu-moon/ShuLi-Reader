package com.shuli.reader.ui.reader

/**
 * N03: session-level owner of relative page turns.
 *
 * The UI freezes the committed page and its two neighbors and drives the animation; only this
 * session decides whether a turn starts, waits for a missing neighbor, cancels, or commits.
 * Absolute jumps go through [onAbsoluteJump] and drop every pending relative turn.
 */
internal data class PageTurnId(
    val chapterIndex: Int,
    val pageIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
)

internal enum class PageTurnDirection(val step: Int) {
    Previous(1),
    Next(-1);

    companion object {
        fun fromStep(step: Int): PageTurnDirection? = entries.firstOrNull { it.step == step }
    }
}

internal data class PageTurnToken(
    val id: Long,
    val direction: PageTurnDirection,
    val from: PageTurnId,
    val target: PageTurnId,
)

internal data class PageTurnCommit(
    val tokenId: Long,
    val direction: PageTurnDirection,
    val from: PageTurnId,
    val target: PageTurnId,
)

internal sealed interface PageTurnStart {
    /** A frozen target is available; the UI may animate toward it. */
    data class Started(val token: PageTurnToken) : PageTurnStart

    /** No neighbor yet; the committed page stays visible and this one direction waits. */
    data class Waiting(val direction: PageTurnDirection) : PageTurnStart

    /** A turn is already in flight; at most one follow-up direction is remembered. */
    data object Queued : PageTurnStart
}

internal class PageTurnSession {
    private data class Neighbors(
        val current: PageTurnId,
        val previous: PageTurnId?,
        val next: PageTurnId?,
    )

    private var neighbors: Neighbors? = null
    private var active: PageTurnToken? = null
    private var pending: PageTurnDirection? = null
    private var dragging = false
    private var dragFraction: Float = 0f
    private var nextTokenId = 0L
    private val commitLog = mutableListOf<PageTurnCommit>()

    val current: PageTurnId? get() = neighbors?.current
    val activeToken: PageTurnToken? get() = active
    val pendingDirection: PageTurnDirection? get() = pending
    val commits: List<PageTurnCommit> get() = commitLog.toList()

    /**
     * UI calls this whenever the committed page/neighbor state changes. While a turn is in
     * flight its frozen snapshot is kept; the post-commit bind replaces it once [finish] ran.
     */
    fun bind(current: PageTurnId?, previous: PageTurnId?, next: PageTurnId?) {
        if (active != null) return
        neighbors = current?.let { Neighbors(it, previous, next) }
    }

    fun request(direction: PageTurnDirection): PageTurnStart {
        active?.let {
            pending = direction
            return PageTurnStart.Queued
        }
        val state = neighbors
        val target = state?.let { targetFor(it, direction) }
        if (state == null || target == null) {
            pending = direction
            return PageTurnStart.Waiting(direction)
        }
        return start(direction, state.current, target)
    }

    /**
     * Starts the remembered follow-up direction after the current page/neighbors changed.
     * Returns null when nothing is pending, a turn is already active, or the neighbor is still
     * unavailable (in which case the pending direction is kept).
     */
    fun resumePending(): PageTurnStart? {
        if (active != null) return null
        val direction = pending ?: return null
        val state = neighbors ?: return null
        val target = targetFor(state, direction) ?: return null
        return start(direction, state.current, target)
    }

    /**
     * Commits at most once per started token. A token that was cancelled, interrupted or
     * already finished returns null and leaves the committed page untouched.
     */
    fun finish(token: PageTurnToken): PageTurnCommit? {
        if (active !== token) return null
        active = null
        val commit = PageTurnCommit(token.id, token.direction, token.from, token.target)
        commitLog += commit
        neighbors = when (token.direction) {
            PageTurnDirection.Next -> Neighbors(
                current = token.target,
                previous = token.from,
                next = null,
            )
            PageTurnDirection.Previous -> Neighbors(
                current = token.target,
                previous = null,
                next = token.from,
            )
        }
        return commit
    }

    fun beginDrag() {
        active = null
        pending = null
        dragging = true
        dragFraction = 0f
    }

    fun dragTo(fraction: Float) {
        if (dragging) dragFraction = fraction
    }

    /**
     * Settles a drag exactly once. Below the threshold (including a reversal after crossing
     * half) returns null: the UI animates back and the committed page never moves. A drag at
     * the edge of the book never creates a pending turn.
     */
    fun endDrag(velocityPxPerSec: Float, flingThresholdPxPerSec: Float): PageTurnStart? {
        if (!dragging) return null
        dragging = false
        val fraction = dragFraction
        dragFraction = 0f
        val step = settleDirection(fraction, velocityPxPerSec, flingThresholdPxPerSec)
        val direction = PageTurnDirection.fromStep(step) ?: return null
        val state = neighbors ?: return null
        if (targetFor(state, direction) == null) return null
        return request(direction)
    }

    fun cancelDrag() {
        dragging = false
        dragFraction = 0f
    }

    /** A new touch grabs the screen: any in-flight turn or pending direction is dropped. */
    fun interruptForTouch() {
        active = null
        pending = null
        cancelDrag()
    }

    /** Going to the background cancels mid-animation and produces zero page movement. */
    fun onBackground() {
        interruptForTouch()
    }

    /** Absolute navigation owns the viewport; relative turns and memories are discarded. */
    fun onAbsoluteJump() {
        interruptForTouch()
        neighbors = null
    }

    private fun targetFor(state: Neighbors, direction: PageTurnDirection): PageTurnId? =
        when (direction) {
            PageTurnDirection.Previous -> state.previous
            PageTurnDirection.Next -> state.next
        }

    private fun start(
        direction: PageTurnDirection,
        from: PageTurnId,
        target: PageTurnId,
    ): PageTurnStart.Started {
        val token = PageTurnToken(++nextTokenId, direction, from, target)
        active = token
        pending = null
        return PageTurnStart.Started(token)
    }
}
