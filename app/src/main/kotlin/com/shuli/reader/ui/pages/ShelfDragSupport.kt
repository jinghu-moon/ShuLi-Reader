package com.shuli.reader.ui.pages

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/**
 * 参考 Reorderable-main 的三段式触感反馈（起始 / 换位或入组 / 落位），
 * 并在不支持新常量的机型上安全回退。
 */
internal enum class ShelfHapticType {
    START,
    MOVE,
    GROUP,
    END,
}

internal interface ShelfHaptics {
    fun perform(type: ShelfHapticType)
}

@Composable
internal fun rememberShelfHaptics(): ShelfHaptics {
    val view = LocalView.current
    return remember(view) {
        object : ShelfHaptics {
            override fun perform(type: ShelfHapticType) {
                val constant = when (type) {
                    ShelfHapticType.START -> HapticFeedbackConstantsCompat.GESTURE_START
                    ShelfHapticType.MOVE -> HapticFeedbackConstantsCompat.SEGMENT_FREQUENT_TICK
                    ShelfHapticType.GROUP -> HapticFeedbackConstantsCompat.LONG_PRESS
                    ShelfHapticType.END -> HapticFeedbackConstantsCompat.GESTURE_END
                }
                ViewCompat.performHapticFeedback(view, constant)
            }
        }
    }
}

/**
 * 统一的「短按打开 / 静止长按弹菜单 / 长按拖动排序或成组」手势修饰符，
 * 与 LazyVerticalGrid 纵向滚动零冲突，且精确记录相对封面中心的抓取偏移避免起拖跳变。
 */
@Composable
internal fun Modifier.shelfLongPressDrag(
    key: Any,
    enabled: Boolean,
    dragThresholdPx: Float,
    originProvider: () -> Offset,
    widthPxProvider: () -> Int,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (rootPos: Offset, grabOffsetFromCoverCenter: Offset, widthPx: Int) -> Unit,
    onDragMove: (rootPos: Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
): Modifier {
    val latestOrigin by rememberUpdatedState(originProvider)
    val latestWidth by rememberUpdatedState(widthPxProvider)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnLongPress by rememberUpdatedState(onLongPress)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragMove by rememberUpdatedState(onDragMove)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val latestOnDragCancel by rememberUpdatedState(onDragCancel)

    if (!enabled) return this

    return this.pointerInput(key, enabled) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val touchSlop = viewConfiguration.touchSlop
            var releasedEarly = false
            var movedToScroll = false
            val timedOut = withTimeoutOrNull(300L.coerceAtMost(viewConfiguration.longPressTimeoutMillis)) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) {
                        releasedEarly = true
                        break
                    }
                    if ((change.position - down.position).getDistance() > touchSlop) {
                        movedToScroll = true
                        break
                    }
                }
                true
            } == null

            if (movedToScroll) return@awaitEachGesture
            if (releasedEarly) {
                latestOnTap()
                return@awaitEachGesture
            }
            if (!timedOut) return@awaitEachGesture

            val width = latestWidth()
            val coverCenterLocal = Offset(width * 0.5f, width * (4f / 3f) * 0.5f)
            val grabOffset = down.position - coverCenterLocal
            var startedDrag = false
            var canceled = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    canceled = startedDrag
                    break
                }
                if (!change.pressed) {
                    change.consume()
                    break
                }
                val delta = (change.position - down.position).getDistance()
                val rootPos = latestOrigin() + change.position
                if (!startedDrag && delta > dragThresholdPx) {
                    startedDrag = true
                    change.consume()
                    latestOnDragStart(rootPos, grabOffset, width)
                } else if (startedDrag) {
                    change.consume()
                    latestOnDragMove(rootPos)
                }
            }
            when {
                canceled -> latestOnDragCancel()
                startedDrag -> latestOnDragEnd()
                else -> latestOnLongPress()
            }
        }
    }
}
