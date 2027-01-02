package com.shuli.reader.ui.reader

import com.shuli.reader.data.PageMode
import com.shuli.reader.data.PageTurnSpeed
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * V02 JVM/P contract (`everyTransitionCommitsOnce`).
 *
 * Runs the same scenario matrix against all seven effects: 覆盖/平移/上下/叠层/淡化/仿真/无动画.
 * A gesture, key or tap commits at most one page; animations consume frozen snapshots only; rapid
 * taps collapse; reverse drags cancel with zero movement; interruptions and late neighbor
 * arrivals never move the page; book edges never turn; reduce-motion/e-ink/low-end degrade
 * predictably; blank frames and duplicate commits are counted.
 */
class PageTransitionSessionTest {

    private val failures = mutableListOf<String>()

    private companion object {
        const val LAYOUT = 7
        const val FLING = 1000f
    }

    private fun scenario(name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            failures += "[$name] ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun ensure(condition: Boolean, message: () -> String) {
        if (!condition) throw AssertionError(message())
    }

    private fun page(
        index: Int,
        layout: Int = LAYOUT,
        chapter: Int = 0,
        text: String = "第${index}页正文",
    ) = FrozenPage(
        id = PageTransitionId(chapter, index, index * 100, index * 100 + 100),
        title = "第 ${index + 1} 页",
        lines = listOf("$text-甲", "$text-乙"),
        layoutVersion = layout,
        snapshotId = index.toLong(),
    )

    private fun bindOf(
        current: FrozenPage?,
        previous: FrozenPage? = null,
        next: FrozenPage? = null,
        layout: Int = LAYOUT,
        atStart: Boolean = false,
        atEnd: Boolean = false,
    ) = PageTransitionBind(current, previous, next, layout, PageTransitionBoundaries(atStart, atEnd))

    private fun controller(
        effect: PageTransitionEffect,
        reduceMotion: Boolean = false,
        eInk: Boolean = false,
        lowEnd: Boolean = false,
        animationsEnabled: Boolean = true,
        speed: PageTurnSpeed = PageTurnSpeed.Medium,
        durationOverride: Int? = null,
        volumeKeys: Boolean = true,
        volumeInverted: Boolean = false,
        tapToPage: Boolean = true,
        backEdgeTurnsPage: Boolean = true,
    ) = PageTransitionController(
        PageTransitionPolicy(
            effect = effect,
            reduceMotion = reduceMotion,
            eInk = eInk,
            lowEndDevice = lowEnd,
            animationsEnabled = animationsEnabled,
            pageTurnSpeed = speed,
            animationDurationOverrideMs = durationOverride,
            volumeKeys = volumeKeys,
            volumeInverted = volumeInverted,
            tapToPage = tapToPage,
            backEdgeTurnsPage = backEdgeTurnsPage,
        ),
    )

    private fun started(outcome: PageTransitionOutcome?, effect: PageTransitionEffect): ActiveTurn {
        ensure(outcome is PageTransitionOutcome.Started) {
            "$effect expected an animated turn, got $outcome"
        }
        return (outcome as PageTransitionOutcome.Started).turn
    }

    private fun drive(
        controller: PageTransitionController,
        turn: ActiveTurn,
        frames: Int = 4,
        readable: Boolean = true,
    ): PageTransitionCommit? {
        val goal = turn.direction.step.toFloat()
        for (i in 1..frames) {
            val t = i / frames.toFloat()
            controller.onAnimationFrame(
                turnId = turn.tokenId,
                fraction = turn.startFraction + (goal - turn.startFraction) * t,
                frameTimeNanos = 1_000_000_000L + i * 16_000_000L,
                readablePageAvailable = readable,
            )
        }
        return controller.finishAnimation(turn.tokenId)
    }

    /** Consumes a turn outcome: animated turns are driven to completion, NONE must commit now. */
    private fun settle(
        controller: PageTransitionController,
        outcome: PageTransitionOutcome?,
        effect: PageTransitionEffect,
    ): PageTransitionCommit {
        return when (outcome) {
            is PageTransitionOutcome.Committed -> {
                ensure(effect == PageTransitionEffect.NONE) { "$effect must animate, but committed immediately" }
                outcome.commit
            }
            is PageTransitionOutcome.Started -> {
                ensure(effect != PageTransitionEffect.NONE && outcome.turn.resolved.animationsEnabled) {
                    "$effect should have committed immediately, got $outcome"
                }
                drive(controller, outcome.turn)
                    ?: throw AssertionError("$effect animation did not commit")
            }
            else -> throw AssertionError("$effect expected a committed turn, got $outcome")
        }
    }

    @Test
    fun everyTransitionCommitsOnce() {
        for (effect in PageTransitionEffect.entries) {
            scenario("$effect normal tap") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                ensure(c.onPagesBound(bindOf(p1, p0, p2)) == null) { "initial bind must not turn" }
                ensure(c.committedPage === p1) { "initial bind is the visible page, got ${c.committedPage}" }
                val outcome = c.tap(0.86f, 0.5f)
                if (effect == PageTransitionEffect.NONE) {
                    ensure(outcome is PageTransitionOutcome.Committed) { "NONE tap must commit now, got $outcome" }
                    ensure(c.committedPage === p2) { "NONE tap must show the next page" }
                    ensure(c.stats.animationFrames == 0) { "NONE must not animate, frames=${c.stats.animationFrames}" }
                } else {
                    ensure(c.stats.commits == 0) { "tap must not commit before its animation finishes" }
                    val turn = started(outcome, effect)
                    ensure(turn.requestedEffect == effect && turn.resolved.effect == effect) {
                        "turn must keep effect $effect: requested=${turn.requestedEffect} resolved=${turn.resolved.effect}"
                    }
                    ensure(turn.pages.from === p1 && turn.target === p2) {
                        "turn must freeze current+target; got from=${turn.pages.from.id} target=${turn.target.id}"
                    }
                    ensure(turn.durationMs > 0) { "animated turn needs a positive duration" }
                    // A late neighbor/current bind during the animation must not touch the frozen turn.
                    val lateCurrent = page(1, text = "被替换的当前页")
                    val lateNext = page(2, text = "迟到的邻页")
                    c.onPagesBound(bindOf(lateCurrent, p0, lateNext))
                    ensure(turn.pages.from === p1 && turn.target === p2) {
                        "late bind mutated the frozen animation pages"
                    }
                    ensure(c.activeTurn === turn) { "late bind must not replace the active turn" }
                    ensure(c.committedPage === p1) { "late bind must not move the visible page while animating" }
                    ensure(c.stats.bindingsIgnoredWhileBusy >= 1) {
                        "bind during animation must be ignored, stats=${c.stats.bindingsIgnoredWhileBusy}"
                    }
                    val commit = drive(c, turn)
                    ensure(commit != null) { "animation end must commit exactly once" }
                    ensure(commit!!.from == p1.id && commit.target == p2.id) { "commit must be p1 -> p2" }
                    ensure(c.stats.animationFrames == 4) { "expected 4 animation frames, got ${c.stats.animationFrames}" }
                }
                ensure(c.stats.commits == 1 && c.history.size == 1) {
                    "one tap must commit exactly once, commits=${c.stats.commits} history=${c.history.size}"
                }
                ensure(c.history.single().target == p2.id && c.history.single().source == PageTransitionSource.TAP) {
                    "history must record exactly the tapped page: ${c.history.single()}"
                }
                ensure(c.committedPage === p2) { "committed page must be the frozen target p2" }
                ensure(c.stats.blankFrames == 0) { "normal turn must not draw blank frames, got ${c.stats.blankFrames}" }
                ensure(c.stats.duplicateCommitsRejected == 0) { "no duplicate commit may be attempted in a normal turn" }
            }

            scenario("$effect rapid double and triple taps") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                val p3 = page(3)
                c.onPagesBound(bindOf(p0, null, p1))
                val first = c.tap(0.86f, 0.5f)
                if (effect == PageTransitionEffect.NONE) {
                    ensure(first is PageTransitionOutcome.Committed) { "first NONE tap must commit" }
                    c.onPagesBound(bindOf(p1, p0, p2))
                    val second = c.tap(0.86f, 0.5f)
                    ensure(second is PageTransitionOutcome.Committed) { "second NONE tap must commit" }
                    c.onPagesBound(bindOf(p2, p1, p3))
                    val third = c.tap(0.86f, 0.5f)
                    ensure(third is PageTransitionOutcome.Committed) { "third NONE tap must commit" }
                    ensure(c.stats.commits == 3 && c.history.map { it.target } == listOf(p1.id, p2.id, p3.id)) {
                        "three NONE taps must commit three consecutive pages exactly once: ${c.history.map { it.target }}"
                    }
                    ensure(c.finishAnimation(999L) == null && c.stats.commits == 3) {
                        "a stale animation callback after NONE must not commit again"
                    }
                } else {
                    val turn1 = started(first, effect)
                    val second = c.tap(0.86f, 0.5f)
                    val third = c.tap(0.86f, 0.5f)
                    ensure(second is PageTransitionOutcome.Queued) { "second tap during animation must queue, got $second" }
                    ensure(third is PageTransitionOutcome.Queued) { "third tap during animation must collapse, got $third" }
                    ensure(c.pendingDirection == PageTurnDirection.Next) {
                        "rapid taps must keep at most one pending direction, got ${c.pendingDirection}"
                    }
                    ensure(c.stats.commits == 0 && c.committedPage === p0) {
                        "queued taps must not commit before the animation finishes"
                    }
                    ensure(c.stats.queuedRequests == 2) { "both extra taps must be counted as queued" }
                    val commit1 = drive(c, turn1)
                    ensure(commit1?.target == p1.id && c.committedPage === p1) { "first animation commits p1" }
                    ensure(c.stats.commits == 1) { "only the first animation may commit once" }
                    // Re-binding the committed page supplies the next neighbor and auto-resumes the
                    // single pending direction (the host relies on this).
                    val resumed = c.onPagesBound(bindOf(p1, p0, p2))
                    val turn2 = started(resumed, effect)
                    ensure(turn2.target === p2) { "the single pending direction must move one page to p2" }
                    ensure(c.pendingDirection == null) { "pending direction is consumed exactly once" }
                    val commit2 = drive(c, turn2)
                    ensure(commit2?.target == p2.id && c.committedPage === p2) { "second animation commits p2" }
                    ensure(c.stats.commits == 2 && c.history.map { it.target } == listOf(p1.id, p2.id)) {
                        "three rapid taps must advance at most two pages in order: ${c.history.map { it.target }}"
                    }
                    ensure(c.resumePending() == null) { "two collapsed taps cannot queue a third page" }
                    ensure(c.finishAnimation(turn2.tokenId) == null && c.finishAnimation(turn1.tokenId) == null) {
                        "late/duplicate animation callbacks must be rejected"
                    }
                    ensure(c.stats.commits == 2) { "duplicate callbacks must not commit again" }
                    ensure(c.stats.duplicateCommitsRejected >= 2 && c.stats.staleAnimationCallbacksIgnored >= 2) {
                        "duplicate callbacks must be counted: dup=${c.stats.duplicateCommitsRejected} stale=${c.stats.staleAnimationCallbacksIgnored}"
                    }
                }
            }

            scenario("$effect reverse drag past half cancels") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                ensure(c.beginDrag()) { "drag must start on a bound page" }
                val forward = c.dragTo(-0.65f)
                ensure(forward != null && forward.target === p2 && forward.fraction < -0.5f) {
                    "drag preview must use the frozen next page at fraction ${forward?.fraction}"
                }
                ensure(c.stats.commits == 0 && c.committedPage === p1) { "drag in progress must not commit" }
                val reversed = c.dragTo(-0.12f)
                ensure(reversed != null) { "reverse drag must produce a preview" }
                ensure(c.pendingDirection == null) { "dragging past half must not create a pending turn" }
                val outcome = c.endDrag(velocityPxPerSec = 0f, flingThresholdPxPerSec = FLING)
                ensure(outcome is PageTransitionOutcome.Cancelled) {
                    "slow release after reversing under half must cancel, got $outcome"
                }
                ensure(abs((outcome as PageTransitionOutcome.Cancelled).fromFraction - -0.12f) < 0.001f) {
                    "cancel must start from the final reversed fraction, got ${outcome.fromFraction}"
                }
                ensure(c.stats.commits == 0 && c.committedPage === p1) {
                    "reversed drag must leave the page untouched, commits=${c.stats.commits}"
                }
                ensure(c.stats.cancels == 1) { "reverse-drag cancellation must be counted once, got ${c.stats.cancels}" }
                c.finishCancelAnimation()
                ensure(c.currentFrame() == null) { "after the settle-back animation the frame is idle" }
            }

            scenario("$effect drag past half releases once") {
                val c = controller(effect, speed = PageTurnSpeed.Slow, durationOverride = 400)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                c.beginDrag()
                val preview = c.dragTo(-0.7f)
                ensure(preview != null && preview.target === p2) { "drag preview must target the frozen next page" }
                ensure(c.stats.commits == 0) { "drag must not commit before release" }
                val outcome = c.endDrag(velocityPxPerSec = 0f, flingThresholdPxPerSec = FLING)
                if (effect == PageTransitionEffect.NONE) {
                    ensure(outcome is PageTransitionOutcome.Committed) { "NONE drag release must commit now, got $outcome" }
                    ensure(c.stats.commits == 1 && c.committedPage === p2) { "NONE drag commits exactly one page" }
                } else {
                    val turn = started(outcome, effect)
                    ensure(turn.source == PageTransitionSource.DRAG) { "drag commit must be attributed to DRAG" }
                    ensure(abs(turn.startFraction - -0.7f) < 0.001f) { "animation must start from the drag fraction" }
                    ensure(turn.target === p2 && turn.pages.from === p1) { "drag turn must freeze p1 -> p2" }
                    ensure(turn.durationMs == 400) { "explicit motion duration must be honoured, got ${turn.durationMs}" }
                    val commit = drive(c, turn)
                    ensure(commit != null && commit.target == p2.id) { "drag animation must commit p2 once" }
                }
                ensure(c.stats.commits == 1 && c.history.size == 1) { "one drag release commits exactly once" }
                ensure(c.history.single().source == PageTransitionSource.DRAG) { "history must record DRAG" }
            }

            scenario("$effect fast fling and wrong-way fling") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                // Small forward drag with a fast forward fling commits.
                c.beginDrag()
                c.dragTo(-0.08f)
                val fling = c.endDrag(velocityPxPerSec = -1500f, flingThresholdPxPerSec = FLING)
                settle(c, fling, effect)
                ensure(c.stats.commits == 1 && c.committedPage === p2) { "forward fling must commit one page" }
                // Small forward drag with an opposite fast fling must cancel, not turn.
                c.onPagesBound(bindOf(p1, p0, p2))
                c.beginDrag()
                c.dragTo(-0.10f)
                val wrongWay = c.endDrag(velocityPxPerSec = 1500f, flingThresholdPxPerSec = FLING)
                ensure(wrongWay is PageTransitionOutcome.Cancelled) {
                    "wrong-way fling must cancel under the distance threshold, got $wrongWay"
                }
                ensure(c.stats.commits == 1 && c.committedPage === p2) { "wrong-way fling must not move back" }
                c.finishCancelAnimation()
            }

            scenario("$effect interrupt mid animation") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p0, null, p1))
                if (effect == PageTransitionEffect.NONE) {
                    c.tap(0.86f, 0.5f)
                    c.onPagesBound(bindOf(p1, p0, p2))
                    c.beginDrag()
                    c.dragTo(-0.4f)
                    c.interrupt(PageTransitionInterruptReason.NEW_GESTURE)
                    ensure(c.committedPage === p1 && c.stats.commits == 1) {
                        "interrupting a NONE drag must keep the committed page without another commit"
                    }
                    ensure(c.stats.cancels == 1) { "interrupted moved drag must count one cancel" }
                } else {
                    val first = c.tap(0.86f, 0.5f)
                    val turn = started(first, effect)
                    ensure(c.tap(0.86f, 0.5f) is PageTransitionOutcome.Queued) { "second tap queues" }
                    ensure(c.pendingDirection == PageTurnDirection.Next) { "pending direction is remembered" }
                    c.onAnimationFrame(turn.tokenId, -0.4f, 1_100_000_000L)
                    c.onBackground()
                    ensure(c.activeTurn == null) { "background must cancel the active animation" }
                    ensure(c.pendingDirection == null) { "background must drop the pending direction" }
                    ensure(c.committedPage === p0 && c.stats.commits == 0) {
                        "background mid-animation must produce zero movement, commits=${c.stats.commits}"
                    }
                    ensure(c.stats.cancels == 1 && c.stats.interrupts == 1) {
                        "mid-animation cancel must be counted once: cancels=${c.stats.cancels} interrupts=${c.stats.interrupts}"
                    }
                    ensure(c.stats.pendingDropped == 1) { "the queued direction must be dropped on background" }
                    val late = c.finishAnimation(turn.tokenId)
                    ensure(late == null) { "late animation callback must be rejected" }
                    ensure(c.stats.commits == 0 && c.committedPage === p0) { "late callback must not move the page" }
                    ensure(c.stats.staleAnimationCallbacksIgnored >= 1 && c.stats.duplicateCommitsRejected >= 1) {
                        "late callback must be counted as stale/duplicate"
                    }
                    // New touch drops an active turn too.
                    c.onPagesBound(bindOf(p0, null, p1))
                    val again = started(c.tap(0.86f, 0.5f), effect)
                    c.interrupt(PageTransitionInterruptReason.NEW_GESTURE)
                    ensure(c.activeTurn == null && c.stats.commits == 0 && c.committedPage === p0) {
                        "a new touch must cancel the turn with zero movement"
                    }
                    ensure(c.finishAnimation(again.tokenId) == null && c.stats.commits == 0) {
                        "cancelled animation cannot commit through its late callback"
                    }
                    ensure(c.resumePending() == null) { "a cancelled turn leaves nothing pending" }
                }
            }

            scenario("$effect late neighbor and one pending") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                c.onPagesBound(bindOf(p0, null, null))
                val first = c.tap(0.86f, 0.5f)
                ensure(first is PageTransitionOutcome.Waiting) { "missing next must wait, got $first" }
                ensure(c.pendingDirection == PageTurnDirection.Next) { "the waiting direction must be remembered once" }
                val second = c.tap(0.86f, 0.5f)
                ensure(second is PageTransitionOutcome.Waiting) { "repeated tap while waiting must still wait, got $second" }
                ensure(c.pendingDirection == PageTurnDirection.Next && c.stats.waitingRequests == 2) {
                    "only one pending direction may be remembered, waitCount=${c.stats.waitingRequests}"
                }
                ensure(c.committedPage === p0 && c.stats.commits == 0) { "waiting must keep the current page" }
                // An unreadable/empty neighbor is not ready yet and must never become a blank animation target.
                c.onPagesBound(bindOf(p0, null, FrozenPage(p1.id, "空页", emptyList(), LAYOUT, 1L)))
                ensure(c.pendingDirection == PageTurnDirection.Next) { "empty neighbor must keep waiting" }
                ensure(c.committedPage === p0 && c.stats.commits == 0) { "empty neighbor must not move the page" }
                ensure(c.stats.unreadableNeighborsRejected >= 1) { "unreadable neighbor must be rejected and counted" }
                ensure(c.resumePending() == null) { "unreadable neighbor cannot start a turn" }
                // The readable neighbor finally arrives: one pending turn starts and commits one page.
                val ready = c.onPagesBound(bindOf(p0, null, p1))
                if (effect == PageTransitionEffect.NONE) {
                    ensure(ready is PageTransitionOutcome.Committed) { "NONE pending must commit on arrival, got $ready" }
                } else {
                    val turn = started(ready, effect)
                    ensure(turn.pages.from === p0 && turn.target === p1) { "pending turn must freeze p0 -> p1" }
                    ensure(turn.source == PageTransitionSource.PENDING) { "pending turn must be attributed to PENDING" }
                    val commit = drive(c, turn)
                    ensure(commit?.target == p1.id) { "late neighbor turn must commit p1 once" }
                }
                ensure(c.stats.commits == 1 && c.committedPage === p1) { "late neighbor must advance exactly one page" }
                ensure(c.resumePending() == null) { "pending is consumed exactly once" }
                ensure(c.stats.blankFrames == 0) { "waiting/late neighbor must not draw blank frames" }
                // A stale bind carrying the old page after the commit must not overwrite the current page.
                val stale = c.onPagesBound(bindOf(p0, null, p1, atEnd = false))
                ensure(stale == null) { "stale neighbor bind must be ignored, got $stale" }
                ensure(c.committedPage === p1 && c.stats.commits == 1) {
                    "late neighbor bind must not overwrite the current page, current=${c.committedPage?.id}"
                }
                ensure(c.stats.staleBindingsIgnored >= 1) { "stale bind must be counted" }
            }

            scenario("$effect book edges") {
                val c = controller(effect)
                val p0 = page(0)
                c.onPagesBound(bindOf(p0, null, null, atStart = true, atEnd = true))
                val left = c.tap(0.12f, 0.5f)
                ensure(left is PageTransitionOutcome.AtEdge) { "tap previous at book start must be edge, got $left" }
                ensure(c.pendingDirection == null && c.stats.commits == 0 && c.committedPage === p0) {
                    "book start tap must not move or leave pending"
                }
                val right = c.tap(0.88f, 0.5f)
                ensure(right == PageTransitionOutcome.AtEdge(PageTurnDirection.Next)) {
                    "tap next at book end must be edge, got $right"
                }
                ensure(c.stats.atEdgeRequests == 2) { "both edge taps must be counted, got ${c.stats.atEdgeRequests}" }
                ensure(c.stats.commits == 0 && c.committedPage === p0) { "edge taps never commit" }
                ensure(c.beginDrag()) { "edge drag still starts" }
                val preview = c.dragTo(0.9f)
                ensure(preview != null && abs(preview.fraction) <= 0.1401f) {
                    "drag at a book edge must rubber-band, got ${preview?.fraction}"
                }
                val edgeDrag = c.endDrag(velocityPxPerSec = 0f, flingThresholdPxPerSec = FLING)
                ensure(edgeDrag is PageTransitionOutcome.Cancelled || edgeDrag is PageTransitionOutcome.Ignored) {
                    "edge drag must not commit, got $edgeDrag"
                }
                ensure(c.stats.commits == 0 && c.committedPage === p0) { "edge drag leaves zero movement" }
                c.finishCancelAnimation()
                val back = c.back()
                ensure(back is PageTransitionBackResult.Exit) { "back at the book start must exit, got $back" }
                ensure(c.stats.backExits == 1 && c.stats.commits == 0) { "back at book start must not turn" }
            }

            scenario("$effect volume keys and hot zones") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                val p3 = page(3)
                c.onPagesBound(bindOf(p1, p0, p2, atStart = false, atEnd = false))
                // Default: VolumeDown turns forward, VolumeUp turns backward.
                settle(c, c.volumeKey(keyUp = false), effect)
                ensure(c.committedPage === p2 && c.stats.commits == 1) { "VolumeDown must turn forward once" }
                ensure(c.history.single().source == PageTransitionSource.VOLUME_KEY) { "history must record VOLUME_KEY" }
                c.onPagesBound(bindOf(p2, p1, p3))
                settle(c, c.volumeKey(keyUp = true), effect)
                ensure(c.committedPage === p1 && c.stats.commits == 2) { "VolumeUp must turn backward once" }
                // Left hot zone turns backward, right hot zone forward.
                c.onPagesBound(bindOf(p1, p0, p2))
                settle(c, c.tap(0.12f, 0.5f), effect)
                ensure(c.committedPage === p0 && c.stats.commits == 3) { "left hot zone must turn backward once" }
                c.onPagesBound(bindOf(p0, null, p1))
                settle(c, c.tap(0.88f, 0.5f), effect)
                ensure(c.committedPage === p1 && c.stats.commits == 4) { "right hot zone must turn forward once" }
                // Center tap is the menu, not a turn.
                determineMenu(c)
                ensure(c.stats.commits == 4) { "menu tap must not commit" }
                // Inverted volume keys swap directions.
                val inverted = controller(effect, volumeInverted = true)
                inverted.onPagesBound(bindOf(p1, p0, p2))
                settle(inverted, inverted.volumeKey(keyUp = true), effect)
                ensure(inverted.committedPage === p2 && inverted.stats.commits == 1) {
                    "inverted VolumeUp must turn forward once"
                }
                // Disabled volume keys are ignored and do not move.
                val disabled = controller(effect, volumeKeys = false)
                disabled.onPagesBound(bindOf(p1, p0, p2))
                ensure(disabled.volumeKey(keyUp = false) is PageTransitionOutcome.Ignored) { "disabled volume key must be ignored" }
                ensure(disabled.stats.commits == 0 && disabled.committedPage === p1) { "disabled volume key must not move" }
                // Vertical tab zones: top turns back, bottom turns forward.
                val vertical = controller(effect)
                vertical.onPagesBound(bindOf(p1, p0, p2))
                settle(vertical, vertical.tap(0.5f, 0.1f, verticalAxis = true), effect)
                ensure(vertical.committedPage === p0 && vertical.stats.commits == 1) {
                    "vertical top hot zone must turn backward once"
                }
                vertical.onPagesBound(bindOf(p0, null, p1))
                settle(vertical, vertical.tap(0.5f, 0.9f, verticalAxis = true), effect)
                ensure(vertical.committedPage === p1 && vertical.stats.commits == 2) {
                    "vertical bottom hot zone must turn forward once"
                }
                // Tap-to-page disabled: taps only open the menu.
                val noTap = controller(effect, tapToPage = false)
                noTap.onPagesBound(bindOf(p1, p0, p2))
                ensure(noTap.tap(0.88f, 0.5f) == PageTransitionOutcome.Menu) { "tapToPage=false must map taps to menu" }
                ensure(noTap.stats.commits == 0 && noTap.committedPage === p1) { "menu-only taps must not turn" }
            }

            scenario("$effect system back edge turns one page or exits") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                val back = c.back()
                ensure(back is PageTransitionBackResult.Turn) { "back on a later page must turn, got $back" }
                val outcome = (back as PageTransitionBackResult.Turn).outcome
                settle(c, outcome, effect)
                ensure(c.committedPage === p0 && c.stats.commits == 1) { "back edge must turn exactly one page backward" }
                ensure(c.history.single().target == p0.id && c.history.single().source == PageTransitionSource.BACK_EDGE) {
                    "history must record BACK_EDGE -> p0"
                }
                ensure(c.stats.backTurns == 1 && c.stats.backExits == 0) { "back turn must be counted once" }
                // Disabled back-edge turning: back always exits and never moves.
                val off = controller(effect, backEdgeTurnsPage = false)
                off.onPagesBound(bindOf(p1, p0, p2))
                ensure(off.back() is PageTransitionBackResult.Exit) { "disabled back-edge turning must exit" }
                ensure(off.stats.commits == 0 && off.committedPage === p1 && off.stats.backExits == 1) {
                    "exit back must not turn"
                }
            }

            scenario("$effect reduce motion commits immediately once") {
                val c = controller(effect, reduceMotion = true)
                val resolved = c.resolve()
                ensure(!resolved.animationsEnabled && resolved.effect == PageTransitionEffect.NONE) {
                    "reduce motion must disable animation: $resolved"
                }
                ensure(PageTransitionDegradeReason.REDUCE_MOTION in resolved.reasons) { "reduce motion must be recorded: $resolved" }
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                val outcome = c.tap(0.86f, 0.5f)
                ensure(outcome is PageTransitionOutcome.Committed) { "reduce motion tap must commit immediately, got $outcome" }
                ensure(c.committedPage === p2 && c.stats.commits == 1 && c.history.size == 1) {
                    "reduce motion must move exactly one page once"
                }
                ensure(c.stats.animationFrames == 0 && c.stats.blankFrames == 0) {
                    "reduce motion must not animate or blank: frames=${c.stats.animationFrames} blank=${c.stats.blankFrames}"
                }
                ensure(c.stats.downgrades[PageTransitionDegradeReason.REDUCE_MOTION] == 1) {
                    "reduce-motion downgrade must be counted: ${c.stats.downgrades}"
                }
                ensure(c.stats.immediateCommits == 1 && c.stats.completedAnimations == 0) { "immediate commit must be recorded" }
                // Turning reduce motion on mid-animation cancels with zero movement; the next tap commits once.
                val live = controller(effect)
                live.onPagesBound(bindOf(p1, p0, p2))
                val first = live.tap(0.86f, 0.5f)
                if (effect == PageTransitionEffect.NONE) {
                    ensure(first is PageTransitionOutcome.Committed) { "NONE tap must already commit" }
                    val p3 = page(3)
                    live.onPagesBound(bindOf(p2, p1, p3))
                    live.updatePolicy(live.policy.copy(reduceMotion = true))
                    val next = live.tap(0.86f, 0.5f)
                    ensure(next is PageTransitionOutcome.Committed) { "next tap under reduce motion commits immediately" }
                    ensure(live.stats.commits == 2 && live.committedPage === p3) {
                        "committed page must advance once under the live policy"
                    }
                    ensure(live.stats.animationFrames == 0) { "animation frames must stay zero under reduce motion" }
                } else {
                    val turn = started(first, effect)
                    live.updatePolicy(live.policy.copy(reduceMotion = true))
                    ensure(live.activeTurn == null && live.stats.commits == 0 && live.committedPage === p1) {
                        "enabling reduce motion mid-animation must cancel with zero movement"
                    }
                    ensure(live.stats.cancels == 1) { "policy cancellation must be counted" }
                    ensure(live.finishAnimation(turn.tokenId) == null && live.stats.commits == 0) {
                        "the cancelled animation callback must not commit"
                    }
                    live.onPagesBound(bindOf(p1, p0, p2))
                    val next = live.tap(0.86f, 0.5f)
                    ensure(next is PageTransitionOutcome.Committed) { "next tap under reduce motion must commit immediately" }
                    ensure(live.stats.commits == 1 && live.committedPage === p2) { "next tap must commit exactly one page" }
                }
            }

            scenario("$effect e-ink degrades to none with flash") {
                val c = controller(effect, eInk = true)
                val resolved = c.resolve()
                ensure(resolved.effect == PageTransitionEffect.NONE && !resolved.animationsEnabled) {
                    "e-ink must remove animation: $resolved"
                }
                ensure(resolved.eInkFlash) { "e-ink downgrade must request a flash" }
                if (effect != PageTransitionEffect.NONE) {
                    ensure(PageTransitionDegradeReason.E_INK in resolved.reasons) { "e-ink reason must be recorded: $resolved" }
                }
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                val outcome = c.tap(0.86f, 0.5f)
                ensure(outcome is PageTransitionOutcome.Committed) { "e-ink tap must commit immediately, got $outcome" }
                ensure(c.committedPage === p2 && c.stats.commits == 1 && c.stats.animationFrames == 0) {
                    "e-ink must advance exactly one page without animation frames"
                }
                ensure(c.stats.blankFrames == 0) { "e-ink must not draw blank frames" }
                if (effect != PageTransitionEffect.NONE) {
                    ensure(c.stats.downgrades[PageTransitionDegradeReason.E_INK] == 1) { "e-ink downgrade must be counted" }
                }
            }

            scenario("$effect low-end device simplifies simulation and shadows") {
                val c = controller(effect, lowEnd = true)
                val resolved = c.resolve()
                when (effect) {
                    PageTransitionEffect.SIMULATION -> {
                        ensure(resolved.effect == PageTransitionEffect.FADE) { "low-end simulation must fall back to FADE: $resolved" }
                        ensure(PageTransitionDegradeReason.LOW_END_SIMULATION in resolved.reasons) { "simplified simulation must be recorded" }
                        ensure(resolved.simplifiedShadows) { "low-end must simplify shadows too" }
                    }
                    PageTransitionEffect.NONE -> {
                        ensure(resolved.effect == PageTransitionEffect.NONE && !resolved.downgraded) {
                            "NONE needs no low-end downgrade: $resolved"
                        }
                    }
                    else -> {
                        ensure(resolved.effect == effect) { "low-end must keep effect $effect: $resolved" }
                        ensure(resolved.simplifiedShadows) { "low-end must simplify shadows for $effect" }
                        ensure(resolved.animationsEnabled) { "low-end keeps animations unless e-ink/reduce motion" }
                    }
                }
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                val outcome = c.tap(0.86f, 0.5f)
                settle(c, outcome, effect)
                ensure(c.committedPage === p2 && c.stats.commits == 1 && c.stats.blankFrames == 0) {
                    "low-end still commits exactly once per tap"
                }
                if (effect != PageTransitionEffect.NONE) {
                    ensure(c.stats.downgradesByEffect[effect] == 1) { "low-end downgrade must be counted per effect" }
                }
            }

            scenario("$effect blank-frame accounting") {
                val c = controller(effect)
                ensure(c.onPagesBound(PageTransitionBind(null, layoutVersion = LAYOUT)) == null) { "no page yet" }
                ensure(c.stats.blankFrames == 1 && c.committedPage == null) {
                    "an unready frame with no page must be counted as one blank frame, got ${c.stats.blankFrames}"
                }
                val p0 = page(0)
                val p1 = page(1)
                c.onPagesBound(bindOf(p0, null, p1))
                val outcome = c.tap(0.86f, 0.5f)
                settle(c, outcome, effect)
                ensure(c.stats.blankFrames == 1) {
                    "after the first readable page arrives no blank frame may be counted: ${c.stats.blankFrames}"
                }
            }

            scenario("$effect layout change cancels old animation") {
                val c = controller(effect)
                val p0 = page(0)
                val p1 = page(1)
                val p2 = page(2)
                c.onPagesBound(bindOf(p1, p0, p2))
                val first = c.tap(0.86f, 0.5f)
                if (effect == PageTransitionEffect.NONE) {
                    ensure(first is PageTransitionOutcome.Committed) { "NONE tap must commit immediately" }
                    // A late bind from the old layout must be ignored for the new committed page.
                    val staleNext = page(3, layout = LAYOUT, text = "旧排版迟到邻页")
                    c.onPagesBound(bindOf(p2, p1, staleNext, layout = LAYOUT))
                    ensure(c.committedPage === p2) { "old-layout bind must not move the committed page" }
                } else {
                    val turn = started(first, effect)
                    val newLayout = LAYOUT + 1
                    val newCurrent = page(10, layout = newLayout, text = "新排版当前页")
                    val newNext = page(11, layout = newLayout, text = "新排版下页")
                    val result = c.onPagesBound(bindOf(newCurrent, null, newNext, layout = newLayout, atStart = true))
                    ensure(result == null) { "a relayout bind must not auto-turn" }
                    ensure(c.activeTurn == null && c.stats.commits == 0) {
                        "layout change must cancel the old animation with zero commits"
                    }
                    ensure(c.committedPage === newCurrent) { "new layout page becomes the visible page" }
                    ensure(c.finishAnimation(turn.tokenId) == null && c.stats.commits == 0) {
                        "old-layout animation callback must never commit"
                    }
                    ensure(c.stats.cancels == 1) { "layout-change cancel must be counted" }
                    // Late bind from the old layout is stale and must be ignored.
                    val stale = c.onPagesBound(bindOf(p1, p0, p2, layout = LAYOUT))
                    ensure(stale == null && c.committedPage === newCurrent && c.stats.commits == 0) {
                        "old-layout bind must not overwrite the new layout page"
                    }
                    ensure(c.stats.staleBindingsIgnored >= 1) { "stale layout bind must be counted" }
                    // The new layout still turns exactly once.
                    val o = c.tap(0.86f, 0.5f)
                    settle(c, o, effect)
                    ensure(c.committedPage === newNext && c.stats.commits == 1) { "new layout turn commits once" }
                }
            }
        }

        // Effect mapping from the user-facing PageMode (seven modes, scrolling excluded).
        scenario("PageMode mapping") {
            ensure(PageTransitionEffect.fromPageMode(PageMode.CoverHorizontal) == PageTransitionEffect.COVER) { "cover mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.SlideHorizontal) == PageTransitionEffect.SLIDE) { "slide mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.SlideVertical) == PageTransitionEffect.UP_DOWN) { "up/down mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.StackCard) == PageTransitionEffect.STACK) { "stack mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.Crossfade) == PageTransitionEffect.FADE) { "fade mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.PaperCurl) == PageTransitionEffect.SIMULATION) { "simulation mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.Instant) == PageTransitionEffect.NONE) { "none mapping" }
            ensure(PageTransitionEffect.fromPageMode(PageMode.ScrollVertical) == null) { "scroll is not a page transition" }
        }

        // Physics reuse: thresholds/durations come from the existing N03/transition physics.
        scenario("physics reuse") {
            val slow = controller(PageTransitionEffect.SLIDE, speed = PageTurnSpeed.Slow)
            val p0 = page(0)
            val p1 = page(1)
            val p2 = page(2)
            slow.onPagesBound(bindOf(p1, p0, p2))
            val turn = started(slow.tap(0.86f, 0.5f), PageTransitionEffect.SLIDE)
            ensure(turn.durationMs == settleDurationMs(1f, isFling = false, speed = PageTurnSpeed.Slow)) {
                "tap duration must reuse settleDurationMs, got ${turn.durationMs}"
            }
            // settleDirection reuse: at half the drag commits, just under the threshold does not.
            val threshold = controller(PageTransitionEffect.SLIDE)
            threshold.onPagesBound(bindOf(p1, p0, p2))
            threshold.beginDrag()
            threshold.dragTo(-0.15f)
            val under = threshold.endDrag(0f, FLING)
            ensure(under is PageTransitionOutcome.Cancelled) { "0.15 under settle threshold must cancel, got $under" }
            threshold.finishCancelAnimation()
            threshold.beginDrag()
            threshold.dragTo(-0.25f)
            val over = threshold.endDrag(0f, FLING)
            ensure(over is PageTransitionOutcome.Started) { "0.25 over settle threshold must start a turn, got $over" }
        }

        assertTrue(
            "V02 everyTransitionCommitsOnce failed ${failures.size} scenario(s):\n" + failures.joinToString("\n\n"),
            failures.isEmpty(),
        )

    }

    private fun determineMenu(c: PageTransitionController) {
        val outcome = c.tap(0.5f, 0.5f)
        ensure(outcome == PageTransitionOutcome.Menu) { "center tap must open the menu, got $outcome" }
        ensure(c.stats.menuRequests >= 1) { "menu requests must be counted" }
    }
}
