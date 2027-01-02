package com.shuli.reader.ui.reader

import com.shuli.reader.data.PageMode
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.TapZoneAction
import com.shuli.reader.data.TapZoneMode
import kotlin.math.abs

/**
 * V02 page-transition model.
 *
 * The seven effects keep their own progress/visual parameters. Page snapshots are frozen at the
 * moment a gesture starts/commits; animations may only ever consume those frozen snapshots. One
 * gesture, key press or tap commits at most one page turn, and a committed turn advances exactly
 * one page. [PageTurnSession] remains the single owner of the relative-turn token; this controller
 * wraps it with frozen pages, effect policy, drag preview, commits and statistics.
 */

internal enum class PageTransitionEffect(val label: String) {
    COVER("覆盖"),
    SLIDE("平移"),
    UP_DOWN("上下"),
    STACK("叠层"),
    FADE("淡化"),
    SIMULATION("仿真"),
    NONE("无动画");

    companion object {
        fun fromPageMode(mode: PageMode): PageTransitionEffect? = when (mode) {
            PageMode.CoverHorizontal -> COVER
            PageMode.SlideHorizontal -> SLIDE
            PageMode.SlideVertical -> UP_DOWN
            PageMode.StackCard -> STACK
            PageMode.Crossfade -> FADE
            PageMode.PaperCurl -> SIMULATION
            PageMode.Instant -> NONE
            PageMode.ScrollVertical -> null
        }
    }
}

internal enum class PageTransitionSource { TAP, VOLUME_KEY, BACK_EDGE, DRAG, PENDING, PROGRAMMATIC }

internal enum class PageTransitionDegradeReason(val label: String) {
    ANIMATIONS_DISABLED("动画已关闭"),
    REDUCE_MOTION("减少动态效果"),
    E_INK("墨水屏降级"),
    LOW_END_SIMULATION("弱机简化仿真"),
    LOW_END_SHADOWS("弱机简化阴影"),
}

internal data class PageTransitionPolicy(
    val effect: PageTransitionEffect = PageTransitionEffect.COVER,
    val reduceMotion: Boolean = false,
    val eInk: Boolean = false,
    val lowEndDevice: Boolean = false,
    val animationsEnabled: Boolean = true,
    val pageTurnSpeed: PageTurnSpeed = PageTurnSpeed.Medium,
    val animationDurationOverrideMs: Int? = null,
    val volumeKeys: Boolean = true,
    val volumeInverted: Boolean = false,
    val tapToPage: Boolean = true,
    val tapZoneMode: TapZoneMode = TapZoneMode.Standard,
    val customTapZones: String = ReaderSettings.DEFAULT_CUSTOM_TAP_ZONES,
    val backEdgeTurnsPage: Boolean = true,
)

internal data class ResolvedTransition(
    val requested: PageTransitionEffect,
    val effect: PageTransitionEffect,
    val animationsEnabled: Boolean,
    val simplifiedShadows: Boolean,
    val eInkFlash: Boolean,
    val reasons: List<PageTransitionDegradeReason>,
) {
    val downgraded: Boolean get() = reasons.isNotEmpty()
}

internal data class PageTransitionId(
    val chapterIndex: Int,
    val pageIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
)

/** Immutable page snapshot. Freeze once; never re-layout a frozen page while it animates. */
internal data class FrozenPage(
    val id: PageTransitionId,
    val title: String,
    val lines: List<String>,
    val layoutVersion: Int = 0,
    val snapshotId: Long = 0L,
) {
    fun isReadable(): Boolean = lines.isNotEmpty()
}

internal data class PageTransitionBoundaries(
    val atBookStart: Boolean = false,
    val atBookEnd: Boolean = false,
)

internal data class PageTransitionBind(
    val current: FrozenPage?,
    val previous: FrozenPage? = null,
    val next: FrozenPage? = null,
    val layoutVersion: Int = 0,
    val boundaries: PageTransitionBoundaries = PageTransitionBoundaries(),
)

/** Three frozen pages of one gesture/animation. */
internal data class TurnPages(
    val from: FrozenPage,
    val previous: FrozenPage?,
    val next: FrozenPage?,
) {
    fun target(direction: PageTurnDirection): FrozenPage? = when (direction) {
        PageTurnDirection.Next -> next
        PageTurnDirection.Previous -> previous
    }
}

internal data class ActiveTurn(
    val tokenId: Long,
    val direction: PageTurnDirection,
    val requestedEffect: PageTransitionEffect,
    val resolved: ResolvedTransition,
    val pages: TurnPages,
    val target: FrozenPage,
    val startFraction: Float,
    val isFling: Boolean,
    val durationMs: Int,
    val source: PageTransitionSource,
    val snapshotId: Long,
)

internal data class PageTransitionFrame(
    val effect: PageTransitionEffect,
    val requestedEffect: PageTransitionEffect,
    val simplifiedShadows: Boolean,
    val eInkFlash: Boolean,
    val pages: TurnPages,
    val target: FrozenPage?,
    val direction: PageTurnDirection,
    /** Signed visual progress: negative moves forward (Next), positive moves backward (Previous). */
    val fraction: Float,
) {
    val progress: Float get() = abs(fraction).coerceIn(0f, 1f)
}

internal data class DragPreview(
    val pages: TurnPages,
    val requestedEffect: PageTransitionEffect,
    val resolved: ResolvedTransition,
    val rawFraction: Float,
    val fraction: Float,
    val target: FrozenPage?,
)

internal data class PageTransitionCommit(
    val sequence: Long,
    val tokenId: Long,
    val direction: PageTurnDirection,
    val from: PageTransitionId,
    val target: PageTransitionId,
    val requestedEffect: PageTransitionEffect,
    val effect: PageTransitionEffect,
    val source: PageTransitionSource,
    val startFraction: Float,
    val downgraded: Boolean,
)

internal sealed interface PageTransitionOutcome {
    data class Started(val turn: ActiveTurn) : PageTransitionOutcome
    data class Committed(val commit: PageTransitionCommit) : PageTransitionOutcome
    data class Waiting(val direction: PageTurnDirection) : PageTransitionOutcome
    data object Queued : PageTransitionOutcome
    data class AtEdge(val direction: PageTurnDirection) : PageTransitionOutcome
    data class Cancelled(
        val fromFraction: Float,
        val pages: TurnPages,
        val resolved: ResolvedTransition,
    ) : PageTransitionOutcome

    data object Menu : PageTransitionOutcome
    data object Ignored : PageTransitionOutcome
}

internal sealed interface PageTransitionBackResult {
    data class Turn(val outcome: PageTransitionOutcome) : PageTransitionBackResult
    data object Exit : PageTransitionBackResult
}

internal enum class PageTransitionInterruptReason {
    NEW_GESTURE,
    BACKGROUND,
    ABSOLUTE_JUMP,
    LAYOUT_CHANGED,
    POLICY_CHANGED,
    REDUCE_MOTION,
}

internal data class PageTransitionStats(
    val commits: Int = 0,
    val immediateCommits: Int = 0,
    val completedAnimations: Int = 0,
    val duplicateCommitsRejected: Int = 0,
    val staleAnimationCallbacksIgnored: Int = 0,
    val staleAnimationFramesIgnored: Int = 0,
    val cancels: Int = 0,
    val interrupts: Int = 0,
    val waitingRequests: Int = 0,
    val queuedRequests: Int = 0,
    val atEdgeRequests: Int = 0,
    val staleBindingsIgnored: Int = 0,
    val bindingsIgnoredWhileBusy: Int = 0,
    val pendingDropped: Int = 0,
    val blankFrames: Int = 0,
    val animationFrames: Int = 0,
    val animationMs: Long = 0L,
    val unreadableNeighborsRejected: Int = 0,
    val menuRequests: Int = 0,
    val backTurns: Int = 0,
    val backExits: Int = 0,
    val downgrades: Map<PageTransitionDegradeReason, Int> = emptyMap(),
    val downgradesByEffect: Map<PageTransitionEffect, Int> = emptyMap(),
)

/**
 * Unified V02 transition session. A request (tap, key, back edge, drag release, pending turn)
 * either queues at most one follow-up, waits for a missing readable neighbor, reports a book
 * edge, commits immediately (NONE / reduced motion / e-ink), or starts one animation whose
 * pages are frozen here. Only [finishAnimation] on the still-active turn (or the final drag
 * settle) can commit; late, duplicate or cancelled callbacks are rejected and counted.
 */
internal class PageTransitionController(initialPolicy: PageTransitionPolicy = PageTransitionPolicy()) {

    private data class DragState(
        val pages: TurnPages,
        val resolved: ResolvedTransition,
        val rawFraction: Float,
        val fraction: Float,
    )

    private data class CancelState(
        val pages: TurnPages,
        val resolved: ResolvedTransition,
        val fromFraction: Float,
    )

    private val session = PageTurnSession()
    private var layoutVersion = 0
    private var bound: PageTransitionBind? = null
    private var active: ActiveTurn? = null
    private var activeSessionToken: PageTurnToken? = null
    private var activeFraction = 0f
    private var drag: DragState? = null
    private var cancel: CancelState? = null
    private var snapshotIds = 0L
    private var sequence = 0L
    private var firstFrameNanos = 0L
    private var lastFrameNanos = 0L
    private val historyList = mutableListOf<PageTransitionCommit>()
    private var _stats = PageTransitionStats()

    var policy: PageTransitionPolicy = initialPolicy
        private set

    val stats: PageTransitionStats get() = _stats
    var committedPage: FrozenPage? = null
        private set
    val activeTurn: ActiveTurn? get() = active
    val dragPreview: DragPreview? get() = drag?.toPreview()
    val history: List<PageTransitionCommit> get() = historyList.toList()
    val pendingDirection: PageTurnDirection? get() = session.pendingDirection
    val currentLayoutVersion: Int get() = layoutVersion
    val isAnimating: Boolean get() = active != null
    val isDragging: Boolean get() = drag != null
    val isSettlingCancel: Boolean get() = cancel != null

    fun resolve(requested: PageTransitionEffect = policy.effect): ResolvedTransition {
        val reasons = LinkedHashSet<PageTransitionDegradeReason>()
        var animations = policy.animationsEnabled
        var flash = policy.eInk
        if (!policy.animationsEnabled) reasons += PageTransitionDegradeReason.ANIMATIONS_DISABLED
        if (policy.reduceMotion) {
            reasons += PageTransitionDegradeReason.REDUCE_MOTION
            animations = false
        }
        if (policy.eInk && requested != PageTransitionEffect.NONE) {
            reasons += PageTransitionDegradeReason.E_INK
            animations = false
        }
        var effect = requested
        if (animations && policy.lowEndDevice) {
            if (effect == PageTransitionEffect.SIMULATION) {
                reasons += PageTransitionDegradeReason.LOW_END_SIMULATION
                effect = PageTransitionEffect.FADE
            }
            if (effect != PageTransitionEffect.NONE) {
                reasons += PageTransitionDegradeReason.LOW_END_SHADOWS
            }
        }
        if (!animations) {
            effect = PageTransitionEffect.NONE
            flash = policy.eInk
        }
        return ResolvedTransition(
            requested = requested,
            effect = effect,
            animationsEnabled = animations && effect != PageTransitionEffect.NONE,
            simplifiedShadows = PageTransitionDegradeReason.LOW_END_SHADOWS in reasons,
            eInkFlash = flash,
            reasons = reasons.toList(),
        )
    }

    /**
     * Applies a new policy. A live change that removes the running animation (reduce motion,
     * e-ink, disabled animations, changed effect) cancels the turn with zero page movement; the
     * next gesture commits once under the new policy. Drags are dropped when motion is reduced.
     */
    fun updatePolicy(next: PageTransitionPolicy) {
        if (next == policy) return
        policy = next
        val running = active
        if (running != null) {
            val resolved = resolve(running.requestedEffect)
            if (!resolved.animationsEnabled || resolved.effect != running.resolved.effect) {
                interrupt(PageTransitionInterruptReason.POLICY_CHANGED)
                return
            }
        }
        if (next.reduceMotion && (drag != null || cancel != null)) {
            interrupt(PageTransitionInterruptReason.REDUCE_MOTION)
        }
    }

    /**
     * Supplies the frozen pages currently ready around the visible page. A bind for a stale
     * layout version or a different current page is ignored; binds arriving while an animation,
     * drag or cancel settle is in flight are ignored so the frozen frames cannot change. A bind
     * for a newer layout version cancels the old turn (zero movement) and adopts the new layout.
     */
    fun onPagesBound(bind: PageTransitionBind): PageTransitionOutcome? {
        if (bind.layoutVersion < layoutVersion) {
            _stats = _stats.copy(staleBindingsIgnored = _stats.staleBindingsIgnored + 1)
            return null
        }
        if (bind.layoutVersion > layoutVersion) {
            if (active != null || drag != null || cancel != null || session.pendingDirection != null) {
                interrupt(PageTransitionInterruptReason.LAYOUT_CHANGED)
            } else {
                session.onAbsoluteJump()
            }
            layoutVersion = bind.layoutVersion
            bound = null
            session.onAbsoluteJump()
        }
        val incoming = bind.current
        if (incoming == null) {
            // No readable page yet: this frame cannot be drawn from a snapshot.
            if (committedPage == null) {
                _stats = _stats.copy(blankFrames = _stats.blankFrames + 1)
            }
            return null
        }
        if (incoming.layoutVersion != layoutVersion) {
            _stats = _stats.copy(staleBindingsIgnored = _stats.staleBindingsIgnored + 1)
            return null
        }
        val committed = committedPage
        if (bound == null) {
            // Initial load, after an absolute jump or after a layout change: adopt the supplied page.
            if (committed == null || committed.id != incoming.id || committed.layoutVersion != incoming.layoutVersion) {
                committedPage = incoming
            }
            acceptBind(bind, committedPage!!)
            return resumePendingInternal()
        }
        if (committed == null || incoming.id != committed.id) {
            // A late bind from an older page must never overwrite the committed page.
            _stats = _stats.copy(staleBindingsIgnored = _stats.staleBindingsIgnored + 1)
            return null
        }
        if (active != null || drag != null || cancel != null) {
            _stats = _stats.copy(bindingsIgnoredWhileBusy = _stats.bindingsIgnoredWhileBusy + 1)
            return null
        }
        // Keep the already-frozen committed page object; only the neighbors/boundaries refresh.
        acceptBind(bind, committed)
        return resumePendingInternal()
    }

    private fun acceptBind(bind: PageTransitionBind, current: FrozenPage) {
        val rawNeighbors = listOfNotNull(bind.previous, bind.next)
        val previous = bind.previous?.takeIf { it.layoutVersion == layoutVersion && it.id != current.id && it.isReadable() }
        val next = bind.next?.takeIf { it.layoutVersion == layoutVersion && it.id != current.id && it.isReadable() }
        val rejected = rawNeighbors.count { neighbor ->
            neighbor.layoutVersion != layoutVersion || !neighbor.isReadable() || neighbor.id == current.id
        }
        if (rejected > 0) {
            _stats = _stats.copy(unreadableNeighborsRejected = _stats.unreadableNeighborsRejected + rejected)
        }
        bound = PageTransitionBind(
            current = current,
            previous = previous,
            next = next,
            layoutVersion = layoutVersion,
            boundaries = bind.boundaries,
        )
        session.bind(current.id.toTurnId(), previous?.id?.toTurnId(), next?.id?.toTurnId())
    }

    private fun resumePendingInternal(): PageTransitionOutcome? {
        if (active != null || drag != null || cancel != null) return null
        val direction = session.pendingDirection ?: return null
        val b = bound ?: return null
        val atEdge = when (direction) {
            PageTurnDirection.Previous -> b.boundaries.atBookStart
            PageTurnDirection.Next -> b.boundaries.atBookEnd
        }
        if (atEdge) {
            session.interruptForTouch()
            _stats = _stats.copy(
                pendingDropped = _stats.pendingDropped + 1,
                atEdgeRequests = _stats.atEdgeRequests + 1,
            )
            return PageTransitionOutcome.AtEdge(direction)
        }
        val start = session.resumePending() ?: return null
        if (start !is PageTurnStart.Started) return null
        return startTurn(start.token, fromFraction = 0f, isFling = false, source = PageTransitionSource.PENDING, frozenPages = null)
    }

    fun resumePending(): PageTransitionOutcome? = resumePendingInternal()

    fun request(
        direction: PageTurnDirection,
        source: PageTransitionSource = PageTransitionSource.PROGRAMMATIC,
    ): PageTransitionOutcome {
        if (active != null) {
            // At most one follow-up direction is remembered by PageTurnSession.
            return when (val start = session.request(direction)) {
                is PageTurnStart.Started -> startTurn(start.token, 0f, false, source, null)
                is PageTurnStart.Waiting -> {
                    _stats = _stats.copy(waitingRequests = _stats.waitingRequests + 1)
                    PageTransitionOutcome.Waiting(direction)
                }
                PageTurnStart.Queued -> {
                    _stats = _stats.copy(queuedRequests = _stats.queuedRequests + 1)
                    PageTransitionOutcome.Queued
                }
            }
        }
        if (drag != null || cancel != null) {
            // A fresh key/tap during a drag or its settle-back gesture owns the next commit.
            interrupt(PageTransitionInterruptReason.NEW_GESTURE)
        }
        val b = bound ?: return PageTransitionOutcome.Ignored
        val atEdge = when (direction) {
            PageTurnDirection.Previous -> b.boundaries.atBookStart
            PageTurnDirection.Next -> b.boundaries.atBookEnd
        }
        if (atEdge) {
            _stats = _stats.copy(atEdgeRequests = _stats.atEdgeRequests + 1)
            return PageTransitionOutcome.AtEdge(direction)
        }
        return when (val start = session.request(direction)) {
            is PageTurnStart.Started -> startTurn(start.token, 0f, false, source, null)
            is PageTurnStart.Waiting -> {
                _stats = _stats.copy(waitingRequests = _stats.waitingRequests + 1)
                PageTransitionOutcome.Waiting(direction)
            }
            PageTurnStart.Queued -> {
                _stats = _stats.copy(queuedRequests = _stats.queuedRequests + 1)
                PageTransitionOutcome.Queued
            }
        }
    }

    private fun startTurn(
        token: PageTurnToken,
        fromFraction: Float,
        isFling: Boolean,
        source: PageTransitionSource,
        frozenPages: TurnPages?,
    ): PageTransitionOutcome {
        val b = bound ?: return PageTransitionOutcome.Ignored
        val current = b.current ?: return PageTransitionOutcome.Ignored
        val pages = frozenPages ?: TurnPages(current, b.previous, b.next)
        val target = pages.target(token.direction)
        if (target == null || target.id.toTurnId() != token.target) {
            // The frozen pages no longer match the token's target: drop the token safely.
            session.interruptForTouch()
            return PageTransitionOutcome.Ignored
        }
        val requested = policy.effect
        val resolved = resolve(requested)
        val goal = token.direction.step.toFloat()
        val remaining = abs(goal - fromFraction).coerceIn(0f, 1f)
        val duration = if (!resolved.animationsEnabled) {
            0
        } else {
            policy.animationDurationOverrideMs?.coerceAtLeast(1)
                ?: settleDurationMs(remainingFraction = remaining, isFling = isFling, speed = policy.pageTurnSpeed)
        }
        recordDowngrade(requested, resolved)
        val turn = ActiveTurn(
            tokenId = token.id,
            direction = token.direction,
            requestedEffect = requested,
            resolved = resolved,
            pages = pages,
            target = target,
            startFraction = fromFraction,
            isFling = isFling,
            durationMs = duration,
            source = source,
            snapshotId = ++snapshotIds,
        )
        active = turn
        activeSessionToken = token
        if (!resolved.animationsEnabled) {
            activeFraction = goal
            val commit = completeActive(turn)
            return if (commit != null) PageTransitionOutcome.Committed(commit) else PageTransitionOutcome.Ignored
        }
        activeFraction = fromFraction
        firstFrameNanos = 0L
        lastFrameNanos = 0L
        return PageTransitionOutcome.Started(turn)
    }

    private fun recordDowngrade(requested: PageTransitionEffect, resolved: ResolvedTransition) {
        if (!resolved.downgraded) return
        val byReason = _stats.downgrades.toMutableMap()
        resolved.reasons.forEach { reason -> byReason[reason] = (byReason[reason] ?: 0) + 1 }
        val byEffect = _stats.downgradesByEffect.toMutableMap()
        byEffect[requested] = (byEffect[requested] ?: 0) + 1
        _stats = _stats.copy(downgrades = byReason, downgradesByEffect = byEffect)
    }

    /**
     * The only commit path for a turn. The session token must still be the active one and the
     * turn must still be the controller's active turn; anything else returns null and is counted
     * as a rejected duplicate/stale callback without touching the committed page.
     */
    private fun completeActive(turn: ActiveTurn): PageTransitionCommit? {
        if (active !== turn) {
            _stats = _stats.copy(duplicateCommitsRejected = _stats.duplicateCommitsRejected + 1)
            return null
        }
        val token = activeSessionToken
        val sessionCommit = if (token != null) session.finish(token) else null
        if (sessionCommit == null) {
            active = null
            activeSessionToken = null
            activeFraction = 0f
            _stats = _stats.copy(
                duplicateCommitsRejected = _stats.duplicateCommitsRejected + 1,
                staleAnimationCallbacksIgnored = _stats.staleAnimationCallbacksIgnored + 1,
            )
            return null
        }
        val animated = turn.resolved.animationsEnabled
        val frameSpanMs = if (firstFrameNanos > 0L && lastFrameNanos >= firstFrameNanos) {
            (lastFrameNanos - firstFrameNanos) / 1_000_000L
        } else {
            0L
        }
        active = null
        activeSessionToken = null
        activeFraction = 0f
        firstFrameNanos = 0L
        lastFrameNanos = 0L
        drag = null
        cancel = null
        committedPage = turn.target
        val previousAfter = if (turn.direction == PageTurnDirection.Next) turn.pages.from else null
        val nextAfter = if (turn.direction == PageTurnDirection.Next) null else turn.pages.from
        bound = PageTransitionBind(
            current = turn.target,
            previous = previousAfter,
            next = nextAfter,
            layoutVersion = layoutVersion,
            boundaries = PageTransitionBoundaries(),
        )
        sequence += 1
        val record = PageTransitionCommit(
            sequence = sequence,
            tokenId = turn.tokenId,
            direction = turn.direction,
            from = turn.pages.from.id,
            target = turn.target.id,
            requestedEffect = turn.requestedEffect,
            effect = turn.resolved.effect,
            source = turn.source,
            startFraction = turn.startFraction,
            downgraded = turn.resolved.downgraded,
        )
        historyList += record
        _stats = _stats.copy(
            commits = _stats.commits + 1,
            immediateCommits = _stats.immediateCommits + if (animated) 0 else 1,
            completedAnimations = _stats.completedAnimations + if (animated) 1 else 0,
            animationMs = _stats.animationMs + if (animated) frameSpanMs else 0L,
        )
        return record
    }

    fun tap(xFraction: Float, yFraction: Float, verticalAxis: Boolean = false): PageTransitionOutcome {
        if (!policy.tapToPage) {
            _stats = _stats.copy(menuRequests = _stats.menuRequests + 1)
            return PageTransitionOutcome.Menu
        }
        val xf = xFraction.coerceIn(0f, 0.9999f)
        val yf = yFraction.coerceIn(0f, 0.9999f)
        val action = if (verticalAxis) {
            // Vertical page modes use top/middle/bottom hot zones (transpose the 3x3 grid).
            ReaderSettings.resolveTapZoneAction(policy.tapZoneMode, policy.customTapZones, yf, xf)
        } else {
            ReaderSettings.resolveTapZoneAction(policy.tapZoneMode, policy.customTapZones, xf, yf)
        }
        return when (action) {
            TapZoneAction.Next -> request(PageTurnDirection.Next, PageTransitionSource.TAP)
            TapZoneAction.Prev -> request(PageTurnDirection.Previous, PageTransitionSource.TAP)
            TapZoneAction.Menu -> {
                _stats = _stats.copy(menuRequests = _stats.menuRequests + 1)
                PageTransitionOutcome.Menu
            }
            TapZoneAction.None -> PageTransitionOutcome.Ignored
        }
    }

    /** VolumeDown turns forward by default; volumeInverted swaps the keys. */
    fun volumeKey(keyUp: Boolean): PageTransitionOutcome {
        if (!policy.volumeKeys) return PageTransitionOutcome.Ignored
        val forward = if (policy.volumeInverted) keyUp else !keyUp
        return request(
            if (forward) PageTurnDirection.Next else PageTurnDirection.Previous,
            PageTransitionSource.VOLUME_KEY,
        )
    }

    /**
     * System back edge/back key: on any page after the book start it becomes exactly one
     * previous-page turn (or a single pending previous turn while that page is not ready);
     * at the book start, with back-edge turning disabled, or before a page exists it exits.
     */
    fun back(): PageTransitionBackResult {
        val b = bound
        if (!policy.backEdgeTurnsPage || b == null || committedPage == null || b.boundaries.atBookStart) {
            _stats = _stats.copy(backExits = _stats.backExits + 1)
            return PageTransitionBackResult.Exit
        }
        _stats = _stats.copy(backTurns = _stats.backTurns + 1)
        val outcome = request(PageTurnDirection.Previous, PageTransitionSource.BACK_EDGE)
        return if (outcome is PageTransitionOutcome.AtEdge) {
            PageTransitionBackResult.Exit
        } else {
            PageTransitionBackResult.Turn(outcome)
        }
    }

    /**
     * A drag is a new touch: any running animation/pending direction is cancelled (zero movement)
     * and the current/neighbor pages are frozen for the whole drag preview. Returns false when
     * no page is bound yet.
     */
    fun beginDrag(): Boolean {
        val b = bound ?: return false
        val current = b.current ?: return false
        if (active != null || drag != null || cancel != null || session.pendingDirection != null) {
            interrupt(PageTransitionInterruptReason.NEW_GESTURE)
        }
        session.beginDrag()
        drag = DragState(
            pages = TurnPages(current, b.previous, b.next),
            resolved = resolve(),
            rawFraction = 0f,
            fraction = 0f,
        )
        return true
    }

    /**
     * Moves the preview. With a target in that direction the raw fraction is clamped to [-1, 1];
     * at a book edge [rubberBandFraction] bounds the pull (<= 0.1401) so slow edge drags never
     * cross the settle distance threshold and never commit.
     */
    fun dragTo(rawFraction: Float): DragPreview? {
        val d = drag ?: return null
        val raw = rawFraction.coerceIn(-1.5f, 1.5f)
        val target = d.pages.target(if (raw < 0f) PageTurnDirection.Next else PageTurnDirection.Previous)
        val fraction = if (raw != 0f && target != null) raw.coerceIn(-1f, 1f) else rubberBandFraction(raw)
        drag = d.copy(rawFraction = raw, fraction = fraction)
        session.dragTo(fraction)
        return drag!!.toPreview()
    }

    /**
     * Settles the drag exactly once. [PageTurnSession.endDrag] uses the final fraction and the
     * velocity, so dragging past half and reversing under the threshold cancels with zero
     * movement; releasing over the threshold (or with a matching fast fling) starts exactly one
     * turn from these frozen pages, beginning at the released fraction.
     */
    fun endDrag(velocityPxPerSec: Float, flingThresholdPxPerSec: Float): PageTransitionOutcome {
        val d = drag ?: return PageTransitionOutcome.Ignored
        val previewFraction = d.fraction
        val start = session.endDrag(velocityPxPerSec, flingThresholdPxPerSec)
        drag = null
        if (start is PageTurnStart.Started) {
            val isFling = when (start.token.direction) {
                PageTurnDirection.Next -> velocityPxPerSec < -flingThresholdPxPerSec
                PageTurnDirection.Previous -> velocityPxPerSec > flingThresholdPxPerSec
            }
            return startTurn(
                token = start.token,
                fromFraction = previewFraction,
                isFling = isFling,
                source = PageTransitionSource.DRAG,
                frozenPages = d.pages,
            )
        }
        if (abs(previewFraction) > 0.0001f) {
            cancel = CancelState(d.pages, d.resolved, previewFraction)
            _stats = _stats.copy(cancels = _stats.cancels + 1)
            return PageTransitionOutcome.Cancelled(previewFraction, d.pages, d.resolved)
        }
        return PageTransitionOutcome.Ignored
    }

    /** Pointer cancellation (system stole the gesture): drop the preview, no pending, no commit. */
    fun cancelDrag() {
        val d = drag
        drag = null
        session.cancelDrag()
        if (d != null) {
            val moved = abs(d.fraction) > 0.0001f || cancel != null
            _stats = _stats.copy(
                interrupts = _stats.interrupts + 1,
                cancels = _stats.cancels + if (moved) 1 else 0,
            )
        }
    }

    /** Host calls this after the settle-back animation reached zero. */
    fun finishCancelAnimation() {
        cancel = null
    }

    /** Records one rendered animation frame and updates the active turn's visual fraction. */
    fun onAnimationFrame(
        turnId: Long,
        fraction: Float,
        frameTimeNanos: Long? = null,
        readablePageAvailable: Boolean = true,
    ) {
        val turn = active
        if (turn == null || turn.tokenId != turnId) {
            _stats = _stats.copy(staleAnimationFramesIgnored = _stats.staleAnimationFramesIgnored + 1)
            return
        }
        activeFraction = fraction
        var next = _stats.copy(animationFrames = _stats.animationFrames + 1)
        if (!readablePageAvailable) next = next.copy(blankFrames = next.blankFrames + 1)
        if (frameTimeNanos != null) {
            if (firstFrameNanos == 0L) firstFrameNanos = frameTimeNanos
            lastFrameNanos = frameTimeNanos
        }
        _stats = next
    }

    /**
     * Finishes the active animation. Returns the one commit when [turnId] is still the active
     * turn; a late/duplicate/cancelled callback returns null and is counted.
     */
    fun finishAnimation(turnId: Long): PageTransitionCommit? {
        val turn = active
        if (turn == null || turn.tokenId != turnId) {
            _stats = _stats.copy(
                staleAnimationCallbacksIgnored = _stats.staleAnimationCallbacksIgnored + 1,
                duplicateCommitsRejected = _stats.duplicateCommitsRejected + 1,
            )
            return null
        }
        return completeActive(turn)
    }

    /** A new touch, background, policy change or relayout cancels mid-animation with zero movement. */
    fun interrupt(reason: PageTransitionInterruptReason = PageTransitionInterruptReason.NEW_GESTURE) {
        val hadActive = active != null || session.activeToken != null
        val hadPending = session.pendingDirection != null
        val hadDrag = drag != null || cancel != null
        val dragMoved = drag?.let { abs(it.fraction) > 0.0001f } == true || cancel != null
        if (!hadActive && !hadPending && !hadDrag) return
        active = null
        activeSessionToken = null
        activeFraction = 0f
        drag = null
        cancel = null
        firstFrameNanos = 0L
        lastFrameNanos = 0L
        session.interruptForTouch()
        _stats = _stats.copy(
            interrupts = _stats.interrupts + 1,
            cancels = _stats.cancels + if (hadActive || dragMoved) 1 else 0,
            pendingDropped = _stats.pendingDropped + if (hadPending) 1 else 0,
        )
    }

    fun onBackground() {
        interrupt(PageTransitionInterruptReason.BACKGROUND)
    }

    /**
     * Absolute navigation owns the viewport. Every pending/relative turn is dropped; the old
     * frozen page stays visible until the next bind supplies the new target page (never counted
     * as a relative turn or a history entry).
     */
    fun onAbsoluteJump() {
        interrupt(PageTransitionInterruptReason.ABSOLUTE_JUMP)
        bound = null
        session.onAbsoluteJump()
    }

    /** Frame for the active animation at [fraction]; null when no animation is active. */
    fun frameForActive(fraction: Float): PageTransitionFrame? = active?.let { frameFor(it, fraction) }

    /** Frame for the drag preview (or its settle-back), consuming the frozen drag pages. */
    fun frameForDrag(): PageTransitionFrame? = drag?.let { previewFrame(it.pages, it.resolved, it.fraction) }

    /** The single frame the host should draw right now (animation > drag > settle-back > none). */
    fun currentFrame(): PageTransitionFrame? {
        active?.let { return frameFor(it, activeFraction) }
        drag?.let { return previewFrame(it.pages, it.resolved, it.fraction) }
        cancel?.let { return previewFrame(it.pages, it.resolved, it.fromFraction) }
        return null
    }

    fun frameForPages(pages: TurnPages, resolved: ResolvedTransition, fraction: Float): PageTransitionFrame =
        previewFrame(pages, resolved, fraction)

    private fun frameFor(turn: ActiveTurn, fraction: Float): PageTransitionFrame {
        val signed = when (turn.direction) {
            PageTurnDirection.Next -> -abs(fraction).coerceIn(0f, 1f)
            PageTurnDirection.Previous -> abs(fraction).coerceIn(0f, 1f)
        }
        return PageTransitionFrame(
            effect = turn.resolved.effect,
            requestedEffect = turn.requestedEffect,
            simplifiedShadows = turn.resolved.simplifiedShadows,
            eInkFlash = turn.resolved.eInkFlash,
            pages = turn.pages,
            target = turn.target,
            direction = turn.direction,
            fraction = signed,
        )
    }

    private fun previewFrame(pages: TurnPages, resolved: ResolvedTransition, fraction: Float): PageTransitionFrame {
        val clamped = fraction.coerceIn(-1f, 1f)
        val direction = if (clamped < 0f) PageTurnDirection.Next else PageTurnDirection.Previous
        return PageTransitionFrame(
            effect = resolved.effect,
            requestedEffect = resolved.requested,
            simplifiedShadows = resolved.simplifiedShadows,
            eInkFlash = resolved.eInkFlash,
            pages = pages,
            target = if (clamped < 0f) pages.next else if (clamped > 0f) pages.previous else null,
            direction = direction,
            fraction = clamped,
        )
    }

    private fun DragState.toPreview(): DragPreview = DragPreview(
        pages = pages,
        requestedEffect = resolved.requested,
        resolved = resolved,
        rawFraction = rawFraction,
        fraction = fraction,
        target = when {
            fraction < 0f -> pages.next
            fraction > 0f -> pages.previous
            else -> null
        },
    )

    private fun PageTransitionId.toTurnId(): PageTurnId = PageTurnId(
        chapterIndex = chapterIndex,
        pageIndex = pageIndex,
        startOffset = startOffset,
        endOffset = endOffset,
    )
}
