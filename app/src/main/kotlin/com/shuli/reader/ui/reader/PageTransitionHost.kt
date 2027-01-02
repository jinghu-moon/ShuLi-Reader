package com.shuli.reader.ui.reader

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * V02 independent Android/Compose host (same approach as V01's [ReaderFirstFrameHost]): the device
 * test mounts it into the exported ComponentActivity, renders seven effects from frozen page
 * snapshots, and drives real taps, drags, volume keys, back and lifecycle changes.
 *
 * The host owns no reading logic. [PageTransitionController] is the only place a turn commits;
 * this file only supplies frozen snapshots from [source], drives frame progress into the
 * controller and draws whatever frozen pages [PageTransitionController.currentFrame] reports.
 */
internal fun interface PageTransitionPageSource {
    /** Non-blocking: returns the frozen snapshots that are ready right now (missing = null). */
    fun load(current: FrozenPage?): PageTransitionBind
}

private class PageTransitionHostJobs {
    var anim: Job? = null
    var cancel: Job? = null
    var flash: Job? = null

    fun cancelTransitions() {
        anim?.cancel()
        anim = null
        cancel?.cancel()
        cancel = null
    }
}

@Composable
internal fun PageTransitionHost(
    controller: PageTransitionController,
    source: PageTransitionPageSource,
    modifier: Modifier = Modifier,
    policy: PageTransitionPolicy = controller.policy,
    verticalAxis: Boolean = policy.effect == PageTransitionEffect.UP_DOWN,
    onExit: () -> Unit = {},
    onMenu: () -> Unit = {},
    isDark: Boolean = false,
    paperColor: Color = if (isDark) Color(0xFF1B1B1D) else Color(0xFFF7F1E3),
    textColor: Color = if (isDark) Color(0xFFE6E1D8) else Color(0xFF1F2329),
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val flingThresholdPxPerSec = with(density) { 550.dp.toPx() }
    val edgeGuardPx = with(density) { 18.dp.toPx() }
    val focusRequester = remember { FocusRequester() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val jobs = remember(controller) { PageTransitionHostJobs() }
    val curlHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) PaperCurlSupport.ShaderHolder() else null
    }
    var committed by remember(controller) { mutableStateOf(controller.committedPage) }
    var frame by remember(controller) { mutableStateOf<PageTransitionFrame?>(null) }
    var menuOpen by remember(controller) { mutableStateOf(false) }
    var notice by remember(controller) { mutableStateOf<String?>(null) }
    var flash by remember(controller) { mutableStateOf(false) }
    var tick by remember(controller) { mutableIntStateOf(0) }
    var rebindTick by remember(controller) { mutableIntStateOf(0) }

    fun localInterrupt(reason: PageTransitionInterruptReason) {
        jobs.cancelTransitions()
        controller.interrupt(reason)
        frame = null
        tick++
    }

    fun afterCommit(commit: PageTransitionCommit?) {
        if (commit == null) {
            committed = controller.committedPage
            tick++
            return
        }
        committed = controller.committedPage
        if (controller.resolve(commit.requestedEffect).eInkFlash) {
            flash = true
            jobs.flash?.cancel()
            jobs.flash = scope.launch {
                delay(45)
                flash = false
                tick++
            }
        }
        tick++
    }

    fun launchTurn(turn: ActiveTurn) {
        jobs.cancelTransitions()
        menuOpen = false
        notice = null
        val startFraction = turn.startFraction
        val goal = turn.direction.step.toFloat()
        val duration = turn.durationMs.coerceAtLeast(1)
        frame = controller.frameForActive(startFraction)
        tick++
        jobs.anim = scope.launch {
            val startNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val elapsedMs = ((now - startNanos) / 1_000_000L).coerceAtLeast(0L)
                val t = (elapsedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                val easing = if (turn.isFling || abs(startFraction) > 0.02f) PageTurnDragEasing else PageTurnEasing
                val fraction = startFraction + (goal - startFraction) * easing.transform(t)
                controller.onAnimationFrame(turn.tokenId, fraction, now, readablePageAvailable = true)
                frame = controller.frameForActive(fraction)
                tick++
                if (t >= 1f) break
            }
            val commit = controller.finishAnimation(turn.tokenId)
            jobs.anim = null
            frame = null
            if (commit != null) afterCommit(commit) else {
                committed = controller.committedPage
                tick++
                rebindTick++
            }
        }
    }

    fun launchCancel(outcome: PageTransitionOutcome.Cancelled) {
        jobs.cancel?.cancel()
        jobs.cancel = null
        val from = outcome.fromFraction
        val pages = outcome.pages
        val resolved = outcome.resolved
        frame = controller.frameForPages(pages, resolved, from)
        tick++
        if (abs(from) < 0.0001f) {
            controller.finishCancelAnimation()
            frame = null
            tick++
            return
        }
        val duration = settleDurationMs(
            remainingFraction = abs(from),
            isFling = false,
            speed = controller.policy.pageTurnSpeed,
        ).coerceAtLeast(1)
        jobs.cancel = scope.launch {
            val startNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val elapsedMs = ((now - startNanos) / 1_000_000L).coerceAtLeast(0L)
                val t = (elapsedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                val fraction = from * (1f - PageTurnDragEasing.transform(t))
                frame = controller.frameForPages(pages, resolved, fraction)
                tick++
                if (t >= 1f) break
            }
            controller.finishCancelAnimation()
            jobs.cancel = null
            frame = null
            tick++
            rebindTick++
        }
    }

    fun applyOutcome(outcome: PageTransitionOutcome?) {
        when (outcome) {
            null -> Unit
            is PageTransitionOutcome.Started -> launchTurn(outcome.turn)
            is PageTransitionOutcome.Committed -> {
                menuOpen = false
                afterCommit(outcome.commit)
            }
            is PageTransitionOutcome.Cancelled -> launchCancel(outcome)
            is PageTransitionOutcome.Waiting -> {
                notice = "正在准备邻页…"
                tick++
            }
            is PageTransitionOutcome.AtEdge -> {
                notice = if (outcome.direction == PageTurnDirection.Next) "已到书尾" else "已到书首"
                tick++
            }
            is PageTransitionOutcome.Menu -> {
                menuOpen = !menuOpen
                notice = null
                onMenu()
                tick++
            }
            PageTransitionOutcome.Queued, PageTransitionOutcome.Ignored -> tick++
        }
    }

    SideEffect { controller.updatePolicy(policy) }

    LaunchedEffect(controller) {
        runCatching { focusRequester.requestFocus() }
    }

    DisposableEffect(controller, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                // Backgrounding mid-animation cancels with zero page movement (late callbacks fail).
                localInterrupt(PageTransitionInterruptReason.BACKGROUND)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            jobs.cancelTransitions()
            jobs.flash?.cancel()
            controller.interrupt(PageTransitionInterruptReason.NEW_GESTURE)
        }
    }

    // Loads frozen snapshots off the main thread. While a neighbor is not ready, poll until the
    // source provides it (bounded to ~60 s) or its boundary says there is none. A load whose
    // visible page changed meanwhile is dropped, so a late neighbor can never overwrite the page.
    LaunchedEffect(controller, committed, policy, rebindTick) {
        var polls = 0
        while (isActive && polls < 1500) {
            val currentAtLoad = controller.committedPage
            val bind = withContext(Dispatchers.IO) { source.load(currentAtLoad) }
            if (controller.committedPage !== currentAtLoad) break
            val outcome = controller.onPagesBound(bind)
            if (outcome != null) applyOutcome(outcome)
            val nowCommitted = controller.committedPage
            if (nowCommitted !== committed) {
                committed = nowCommitted
                tick++
                break
            }
            tick++
            if (outcome is PageTransitionOutcome.Started ||
                outcome is PageTransitionOutcome.Committed ||
                outcome is PageTransitionOutcome.Cancelled ||
                outcome is PageTransitionOutcome.AtEdge
            ) {
                break
            }
            val missing = (bind.previous == null && !bind.boundaries.atBookStart) ||
                (bind.next == null && !bind.boundaries.atBookEnd)
            if (!missing) break
            delay(40)
            polls++
        }
    }

    BackHandler(enabled = true) {
        when (val result = controller.back()) {
            is PageTransitionBackResult.Turn -> applyOutcome(result.outcome)
            PageTransitionBackResult.Exit -> onExit()
        }
        tick++
    }

    val statusTick = tick
    val committedNow = committed
    val frameNow = frame

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("page-transition-surface")
            .background(paperColor)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                val key = event.key
                if (!policy.volumeKeys || (key != Key.VolumeUp && key != Key.VolumeDown)) {
                    false
                } else {
                    if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                        applyOutcome(controller.volumeKey(keyUp = key == Key.VolumeUp))
                    }
                    true
                }
            }
            .pointerInput(controller, policy, verticalAxis) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    applyOutcome(controller.tap(offset.x / w, offset.y / h, verticalAxis))
                }
            }
            .pointerInput(controller, policy, verticalAxis, edgeGuardPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // The system back edge stays reserved for the back gesture.
                    if (!verticalAxis && down.position.x < edgeGuardPx) return@awaitEachGesture
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var totalPrimary = 0f
                    var totalCross = 0f
                    var dragging = false
                    var axisRejected = false
                    val slop = viewConfiguration.touchSlop
                    val finished = drag(down.id) { change ->
                        val pc = change.positionChange()
                        val dPrimary = if (verticalAxis) pc.y else pc.x
                        val dCross = if (verticalAxis) pc.x else pc.y
                        totalPrimary += dPrimary
                        totalCross += dCross
                        if (!dragging) {
                            val primaryAbs = abs(totalPrimary)
                            val crossAbs = abs(totalCross)
                            if (crossAbs > slop && primaryAbs <= crossAbs * 1.15f) {
                                axisRejected = true
                                return@drag
                            }
                            if (primaryAbs > slop) {
                                dragging = true
                                // A real drag is a new touch: it cancels the running animation/pending
                                // direction before freezing the pages for this gesture.
                                localInterrupt(PageTransitionInterruptReason.NEW_GESTURE)
                                if (controller.beginDrag()) {
                                    change.consume()
                                } else {
                                    dragging = false
                                    return@drag
                                }
                            }
                        }
                        if (dragging) {
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val span = (if (verticalAxis) size.height else size.width).toFloat().coerceAtLeast(1f)
                            controller.dragTo(totalPrimary / span)
                            frame = controller.frameForDrag()
                            tick++
                        }
                    }
                    if (!dragging || axisRejected) return@awaitEachGesture
                    val velocity = tracker.calculateVelocity()
                    val axisVelocity = if (verticalAxis) velocity.y else velocity.x
                    if (finished) {
                        val outcome = controller.endDrag(axisVelocity, flingThresholdPxPerSec)
                        applyOutcome(outcome)
                        if (outcome !is PageTransitionOutcome.Started && outcome !is PageTransitionOutcome.Cancelled) {
                            frame = null
                            tick++
                        }
                    } else {
                        controller.cancelDrag()
                        frame = null
                        tick++
                    }
                }
            },
    ) {
        val currentFrame = frameNow
        if (currentFrame != null) {
            TransitionLayers(
                frame = currentFrame,
                curlHolder = curlHolder,
                isDark = isDark,
                paperColor = paperColor,
                textColor = textColor,
            )
        } else if (committedNow != null) {
            FrozenPageContent(
                page = committedNow,
                textColor = textColor,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("page-transition-current")
                    .semantics {
                        contentDescription = "frozen=${committedNow.snapshotId} " +
                            "page=${committedNow.id.chapterIndex}:${committedNow.id.pageIndex} " +
                            "source=[${committedNow.id.startOffset},${committedNow.id.endOffset})"
                    },
            )
        } else {
            Box(Modifier.fillMaxSize().testTag("page-transition-blank"), contentAlignment = Alignment.Center) {
                BasicText("正在准备页面…", style = TextStyle(fontSize = 16.sp, color = textColor))
            }
        }

        if (flash) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background((if (isDark) Color.White else Color.Black).copy(alpha = 0.16f)),
            )
        }

        val resolved = controller.resolve()
        val stats = controller.stats
        val activeNow = controller.activeTurn
        val shown = activeNow?.pages?.from ?: controller.dragPreview?.pages?.from ?: committedNow
        val status = buildString {
            append("effect=${resolved.requested.name} effective=${resolved.effect.name}")
            append(" reduced=${if (resolved.downgraded) resolved.reasons.joinToString("+") { it.name } else "none"}")
            append(" page=${shown?.id?.chapterIndex ?: -1}:${shown?.id?.pageIndex ?: -1}")
            append(" source=[${shown?.id?.startOffset ?: -1},${shown?.id?.endOffset ?: -1})")
            append(" frozen=${shown?.snapshotId ?: -1L}")
            append(" commits=${stats.commits}")
            append(" immediate=${stats.immediateCommits}")
            append(" animations=${stats.completedAnimations}")
            append(" frames=${stats.animationFrames}")
            append(" duplicate=${stats.duplicateCommitsRejected}")
            append(" cancels=${stats.cancels}")
            append(" blankFrames=${stats.blankFrames}")
            append(" pending=${controller.pendingDirection?.name ?: "-"}")
            append(" busy=${activeNow != null || controller.dragPreview != null}")
            append(" history=")
            append(controller.history.takeLast(6).joinToString(",") { "${it.sequence}:${it.source.name}:${it.effect.name}:${it.target.pageIndex}" })
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxSize(),
        ) {
            Box(Modifier.weight(1f))
            BasicText(
                text = status,
                style = TextStyle(fontSize = 9.sp, lineHeight = 12.sp, color = textColor.copy(alpha = 0.72f)),
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .testTag("page-transition-status")
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .background(paperColor.copy(alpha = 0.85f)),
            )
            notice?.let {
                BasicText(
                    text = it,
                    style = TextStyle(fontSize = 12.sp, color = textColor),
                    modifier = Modifier.testTag("page-transition-edge-notice").padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (menuOpen) {
                BasicText(
                    text = "菜单已打开",
                    style = TextStyle(fontSize = 12.sp, color = textColor),
                    modifier = Modifier.testTag("page-transition-menu").padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun TransitionLayers(
    frame: PageTransitionFrame,
    curlHolder: PaperCurlSupport.ShaderHolder?,
    isDark: Boolean,
    paperColor: Color,
    textColor: Color,
) {
    val p = frame.progress
    val from = frame.pages.from
    val target = frame.target
    val shadows = !frame.simplifiedShadows
    val maxShadowAlpha = if (isDark) 0.42f else 0.16f
    val maxDimAlpha = if (isDark) 0.28f else 0.11f
    val darkOverlay = Color.Black.copy(alpha = 1f)

    when (frame.effect) {
        PageTransitionEffect.COVER -> {
            if (target != null && frame.direction == PageTurnDirection.Next) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val s = 0.97f + 0.03f * p
                        scaleX = s
                        scaleY = s
                        translationX = size.width * 0.06f * (1f - p)
                    },
                ) { PageLayer(target, textColor, "page-transition-layer-to") }
                if (shadows) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { alpha = maxDimAlpha * (1f - p) }
                            .background(darkOverlay),
                    )
                }
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = frame.fraction * size.width }) {
                    PageLayer(from, textColor, "page-transition-layer-from")
                }
                if (shadows) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            translationX = (1f + frame.fraction) * size.width
                            alpha = maxShadowAlpha * (1f - p * 0.30f) * 0.28f
                        }.background(darkOverlay),
                    )
                }
            } else if (target != null) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val s = 1f - 0.03f * p
                        scaleX = s
                        scaleY = s
                        translationX = size.width * 0.06f * p
                    },
                ) { PageLayer(from, textColor, "page-transition-layer-from") }
                if (shadows) {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = maxDimAlpha * p }.background(darkOverlay))
                }
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = (frame.fraction - 1f) * size.width }) {
                    PageLayer(target, textColor, "page-transition-layer-to")
                }
                if (shadows) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            translationX = frame.fraction * size.width
                            alpha = maxShadowAlpha * (1f - (1f - p) * 0.25f) * 0.28f
                        }.background(darkOverlay),
                    )
                }
            } else {
                PageLayer(from, textColor, "page-transition-layer-from")
            }
        }

        PageTransitionEffect.SLIDE, PageTransitionEffect.UP_DOWN -> {
            val vertical = frame.effect == PageTransitionEffect.UP_DOWN
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    if (vertical) translationY = frame.fraction * size.height else translationX = frame.fraction * size.width
                },
            ) { PageLayer(from, textColor, "page-transition-layer-from") }
            if (target != null) {
                val next = frame.direction == PageTurnDirection.Next
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val offset = if (next) 1f + frame.fraction else frame.fraction - 1f
                        if (vertical) translationY = offset * size.height else translationX = offset * size.width
                    },
                ) { PageLayer(target, textColor, "page-transition-layer-to") }
            }
        }

        PageTransitionEffect.STACK -> {
            val cardShape = RoundedCornerShape(14.dp)
            if (target != null && frame.direction == PageTurnDirection.Next) {
                Box(Modifier.fillMaxSize()) { PageLayer(target, textColor, "page-transition-layer-to") }
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val s = 1f - 0.045f * p
                        scaleX = s
                        scaleY = s
                        translationX = frame.fraction * size.width
                        if (shadows) shadowElevation = 24f * (1f - p * 0.4f)
                        shape = cardShape
                        clip = true
                    },
                ) { PageLayer(from, textColor, "page-transition-layer-from") }
                if (shadows) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { alpha = maxDimAlpha * 0.65f * p }.background(darkOverlay),
                    )
                }
            } else if (target != null) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val s = 0.955f + 0.045f * (1f - p)
                        scaleX = s
                        scaleY = s
                    },
                ) { PageLayer(from, textColor, "page-transition-layer-from") }
                if (shadows) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { alpha = maxDimAlpha * 0.65f * p }.background(darkOverlay),
                    )
                }
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        translationX = (frame.fraction - 1f) * size.width
                        if (shadows) shadowElevation = 24f * (0.6f + 0.4f * p)
                        shape = cardShape
                        clip = true
                    },
                ) { PageLayer(target, textColor, "page-transition-layer-to") }
            } else {
                PageLayer(from, textColor, "page-transition-layer-from")
            }
        }

        PageTransitionEffect.FADE -> {
            if (target != null && frame.direction == PageTurnDirection.Next) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = p }) { PageLayer(target, textColor, "page-transition-layer-to") }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - p }) { PageLayer(from, textColor, "page-transition-layer-from") }
            } else if (target != null) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - p }) { PageLayer(from, textColor, "page-transition-layer-from") }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = p }) { PageLayer(target, textColor, "page-transition-layer-to") }
            } else {
                PageLayer(from, textColor, "page-transition-layer-from")
            }
        }

        PageTransitionEffect.SIMULATION -> {
            if (target != null) {
                Box(Modifier.fillMaxSize()) { PageLayer(target, textColor, "page-transition-layer-to") }
                val useShader = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    curlHolder != null && p > 0.0005f
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        if (useShader) {
                            // Real GPU page-curl shader from the existing PaperCurlSupport.
                            renderEffect = curlHolder?.buildEffect(
                                widthPx = size.width,
                                heightPx = size.height,
                                progress = p,
                                touchYFraction = 0.72f,
                                paperColor = paperColor,
                                isDark = isDark,
                            )
                        } else {
                            translationX = frame.fraction * size.width
                            alpha = 1f - p * 0.15f
                        }
                    },
                ) { PageLayer(from, textColor, "page-transition-layer-from") }
            } else {
                PageLayer(from, textColor, "page-transition-layer-from")
            }
        }

        PageTransitionEffect.NONE -> PageLayer(from, textColor, "page-transition-layer-from")
    }
}

@Composable
private fun PageLayer(page: FrozenPage, textColor: Color, tag: String) {
    Box(Modifier.fillMaxSize().testTag(tag)) {
        FrozenPageContent(page = page, textColor = textColor)
    }
}

@Composable
private fun FrozenPageContent(
    page: FrozenPage,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 76.dp),
    ) {
        if (page.title.isNotBlank()) {
            BasicText(
                text = page.title,
                style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = textColor),
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        page.lines.forEach { line ->
            BasicText(
                text = line,
                style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp, color = textColor),
            )
        }
    }
}
