package com.shuli.reader.ui.reader

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import reader.layout.TextLineRenderer
import reader.layout.lineBaseline
import top.yukonga.miuix.kmp.basic.TextButton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Immutable Compose-facing snapshot of one scroll publication. [groups] are frozen group
 * descriptors; only the groups inside the viewport window carry [ScrollLineGroup.displayLines].
 */
data class ContinuousScrollSnapshot(
    val token: Long = 0L,
    val groups: List<ScrollLineGroup> = emptyList(),
    val anchorGroupIndex: Int = 0,
    val anchorOffsetInGroupPx: Float = 0f,
    val anchor: ScrollAnchor? = null,
)

/**
 * V03 main-thread bridge. The session itself never touches Android/Compose state; the host (or a
 * test) calls [publish] on the main thread after a session operation and Compose reads [snapshot].
 */
class ContinuousScrollHostState(initial: ContinuousScrollSnapshot = ContinuousScrollSnapshot()) {
    var snapshot by mutableStateOf(initial)
        private set

    private var token: Long = initial.token

    fun publish(session: ContinuousScrollSession) {
        val anchor = session.anchor
        val index = session.anchorGroupIndex().coerceAtLeast(0)
        snapshot = ContinuousScrollSnapshot(
            token = ++token,
            groups = session.groups.toList(),
            anchorGroupIndex = index,
            anchorOffsetInGroupPx = session.anchorOffsetInGroupPx(),
            anchor = anchor,
        )
    }

    /** Stores a caller-built snapshot (used when a session is replaced on reopen). */
    fun set(snapshot: ContinuousScrollSnapshot) {
        token = snapshot.token
        this.snapshot = snapshot
    }
}

/**
 * V03 evidence host: a real Compose LazyColumn of finite line groups.
 *
 * - each LazyColumn item is one [ScrollLineGroup] keyed by its stable source key (not by list
 *   index); the paragraph gap and each line box come from the frozen group geometry;
 * - each item draws only its own at-most-`groupSize` frozen [ScrollLineGroup.displayLines] on a
 *   group-sized Canvas (never one Canvas over a whole paragraph and never layout in composition);
 * - user gestures flow back through [ContinuousScrollSession.syncViewport]; session operations
 *   (prepend / append discovery / reopen / layout change / chapter navigation) flow into Compose
 *   through [ContinuousScrollHostState] and the LazyColumn is re-anchored by stable key;
 * - chapter navigation (上一章 / 下一章 / 目录 / 页眉页脚) stays available below the list.
 *
 * This is an isolated evidence host, not yet wired into the production `ReaderScreen` /
 * `ReaderVerticalView` (V06 integrates the new reader).
 */
@Composable
fun ContinuousScrollHost(
    session: ContinuousScrollSession,
    state: ContinuousScrollHostState,
    bodyPaint: Paint,
    titlePaint: Paint,
    renderer: TextLineRenderer,
    onNavigate: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val initial = state.snapshot
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initial.anchorGroupIndex.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = initial.anchorOffsetInGroupPx.roundToInt().coerceAtLeast(0),
    )
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(session) {
        state.publish(session)
    }

    // Programmatic anchor: after append/prepend/reopen/jump the LazyColumn is moved to the
    // session's stable anchor group and in-group offset. If Compose already kept the anchor
    // (its keyed items survive a prepend) this is a no-op and never interrupts a fling.
    LaunchedEffect(state.snapshot.token) {
        val snap = state.snapshot
        if (snap.groups.isEmpty()) return@LaunchedEffect
        val targetIndex = snap.anchorGroupIndex.coerceIn(0, snap.groups.lastIndex)
        val targetOffset = snap.anchorOffsetInGroupPx.roundToInt().coerceAtLeast(0)
        val alreadyThere = listState.firstVisibleItemIndex == targetIndex &&
            abs(listState.firstVisibleItemScrollOffset - targetOffset) <= 1
        if (!alreadyThere) {
            syncing = true
            try {
                listState.scrollToItem(targetIndex, targetOffset)
                withFrameNanos { }
            } finally {
                // A newer snapshot token can cancel this effect mid-way; never leave the
                // gesture collector disabled after cancellation.
                syncing = false
            }
        }
    }

    // User scroll (gesture/fling) -> session anchor. The session discovers/materialises only the
    // groups around the new viewport and the stable anchor is recomputed from the group keys.
    LaunchedEffect(session) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.layoutInfo.totalItemsCount,
            )
        }.distinctUntilChanged().collect { (index, offset, count) ->
            // A fractional anchor restored by the session is rounded to an Int pixel offset by
            // LazyListState. That emission is the list agreeing with the anchor, not a user
            // scroll, so it must not quantise the session's in-line offset.
            val expectedOffset = session.anchorOffsetInGroupPx().roundToInt()
            val alreadyInSync = index == session.anchorGroupIndex() && offset == expectedOffset
            if (!syncing && !alreadyInSync && count > 0 && session.groups.isNotEmpty() &&
                index in session.groups.indices
            ) {
                session.syncViewport(index, offset.toFloat())
                state.publish(session)
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewportHeight = constraints.maxHeight.toFloat()
            LaunchedEffect(viewportHeight) {
                if (viewportHeight > 0f) {
                    session.setViewportHeight(viewportHeight)
                    session.refreshWindow()
                    state.publish(session)
                }
            }
            val snap = state.snapshot
            if (snap.groups.isEmpty()) {
                Box(Modifier.fillMaxSize().testTag("continuous-scroll-empty"))
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("continuous-scroll-list"),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    itemsIndexed(snap.groups, key = { _, group -> group.stableKey }) { _, group ->
                        val lines = group.displayLines
                        val heightDp = with(density) { group.heightPx.toDp() }
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(heightDp)
                                .testTag("scroll-group-${group.key.chapterOrder}-${group.key.firstLineSourceStart}"),
                        ) {
                            if (lines == null) return@Canvas
                            val paint = if (group.key.isTitle) titlePaint else bodyPaint
                            paint.color = if (group.key.isTitle) 0xFF1A1A1A.toInt() else 0xFF222222.toInt()
                            val fm = paint.fontMetrics
                            drawIntoCanvas { canvas ->
                                val native = canvas.nativeCanvas
                                for (i in lines.indices) {
                                    val textTop = group.lineTextTopInGroup(i)
                                    renderer.draw(
                                        native,
                                        lines[i],
                                        0f,
                                        lineBaseline(textTop, group.lineHeightPx, fm),
                                        paint,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // Test/observation overlay: the LazyColumn's real first visible group index and
            // in-group pixel offset (never used as the reading anchor).
            BasicText(
                text = "${listState.firstVisibleItemIndex}:${listState.firstVisibleItemScrollOffset}",
                modifier = Modifier.align(Alignment.TopEnd).testTag("continuous-scroll-position"),
                style = TextStyle(fontSize = 10.sp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("continuous-scroll-nav"),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavButton("上一章", "continuous-scroll-prev") {
                session.jumpToChapter((session.anchor?.chapterOrder ?: 0) - 1)
                state.publish(session)
                onNavigate("PREVIOUS_CHAPTER")
            }
            NavButton("目录", "continuous-scroll-toc") {
                onNavigate("TOC")
            }
            NavButton("下一章", "continuous-scroll-next") {
                session.jumpToChapter((session.anchor?.chapterOrder ?: 0) + 1)
                state.publish(session)
                onNavigate("NEXT_CHAPTER")
            }
            NavButton("页眉页脚", "continuous-scroll-chrome") {
                onNavigate("CHROME")
            }
            NavButton("预插行组", "continuous-scroll-prepend") {
                session.prependPreviousParagraph()
                state.publish(session)
                onNavigate("PREPEND")
            }
        }
    }
}

@Composable
private fun NavButton(text: String, tag: String, onClick: () -> Unit) {
    TextButton(
        text = text,
        onClick = onClick,
        modifier = Modifier.testTag(tag),
    )
}
