package com.shuli.reader.ui.reader

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * V01 Android/Compose host for the first interactive frame.
 *
 * It is an independent host (not yet wired into the legacy v2 `ReaderScreen`): the device test
 * drives it with a real Android font/Paint, the P03 [reader.layout.PageWindowCache] and the
 * L04/L05 line stream, then verifies the readable frame and its clickable actions on a device.
 *
 * The host owns no reading logic. It renders [state], confirms a drawn Ready frame through
 * [ReaderFirstFrameController.onFirstFrameCommitted] (so prefetch/directory/counting/write-back
 * only start afterwards) and forwards clicks. `onAction` never blocks; it is the caller's job to
 * open the directory/settings sheet or handle the body tap.
 */
@Composable
fun ReaderFirstFrameHost(
    controller: ReaderFirstFrameController,
    state: State<FirstFrameState>,
    modifier: Modifier = Modifier,
    onAction: (FirstFrameAction) -> Unit = {},
) {
    val current = state.value

    // Starting only submits three worker tasks; it never reads or lays out on the main thread.
    LaunchedEffect(controller) { controller.start() }

    // Committed and drawn before this frame callback resumes: only now may background work start.
    if (current is FirstFrameState.Ready) {
        LaunchedEffect(controller, current.page) {
            withFrameNanos { frameTimeNanos ->
                controller.onFirstFrameCommitted(frameTimeNanos)
            }
        }
    }

    Box(modifier.fillMaxSize().padding(16.dp)) {
        when (current) {
            is FirstFrameState.Loading -> LoadingFrame(current)
            is FirstFrameState.Failed -> FailedFrame(current, controller, onAction)
            is FirstFrameState.EndOfBook -> EndOfBookFrame(current)
            is FirstFrameState.Ready -> ReadyFrame(current, controller, onAction)
        }
    }
}

@Composable
private fun LoadingFrame(state: FirstFrameState.Loading) {
    val progress = state.progress
    Column(Modifier.fillMaxSize().testTag("reader-first-frame-loading")) {
        BasicText(
            text = "正在载入正文…",
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
        )
        Box(Modifier.height(12.dp))
        BasicText(
            text = "根：${stepLabel(progress.root)} · 字体：${stepLabel(progress.font)} · " +
                "尺寸：${stepLabel(progress.geometry)} · 当前页：${stepLabel(progress.targetPage)}",
            style = TextStyle(fontSize = 14.sp),
        )
        state.importStatus?.let { status ->
            Box(Modifier.height(8.dp))
            BasicText(
                text = "已识别 ${status.confirmedTitles} 章 · 已读 ${status.readableCodeUnits} 字 · " +
                    if (status.sealed) "正文已完整" else "目录识别中",
                style = TextStyle(fontSize = 14.sp),
            )
        }
        state.message?.let { message ->
            Box(Modifier.height(8.dp))
            BasicText(text = message, style = TextStyle(fontSize = 14.sp))
        }
        if (state.waitingForMoreText) {
            Box(Modifier.height(8.dp))
            BasicText(
                text = "正在等待后续正文，尚未到达书尾。",
                style = TextStyle(fontSize = 14.sp),
            )
        }
    }
}

@Composable
private fun FailedFrame(
    state: FirstFrameState.Failed,
    controller: ReaderFirstFrameController,
    onAction: (FirstFrameAction) -> Unit,
) {
    Column(Modifier.fillMaxSize().testTag("reader-first-frame-failed")) {
        BasicText(
            text = if (state.retryable) "打开失败，可以重试" else "打开失败",
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
        )
        Box(Modifier.height(8.dp))
        BasicText(text = state.message, style = TextStyle(fontSize = 14.sp))
        Box(Modifier.height(12.dp))
        if (state.retryable) {
            FirstFrameActionButton(
                action = FirstFrameAction.RETRY,
                modifier = Modifier.testTag("reader-first-frame-action-RETRY"),
            ) {
                onAction(FirstFrameAction.RETRY)
                controller.retry()
            }
        }
    }
}

@Composable
private fun EndOfBookFrame(state: FirstFrameState.EndOfBook) {
    Column(Modifier.fillMaxSize().testTag("reader-first-frame-end")) {
        BasicText(
            text = if (state.emptyBook) "这本书没有可读正文" else "已经读到书尾",
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
        )
        Box(Modifier.height(8.dp))
        BasicText(text = state.message, style = TextStyle(fontSize = 14.sp))
    }
}

@Composable
private fun ReadyFrame(
    state: FirstFrameState.Ready,
    controller: ReaderFirstFrameController,
    onAction: (FirstFrameAction) -> Unit,
) {
    val page = state.page
    Column(Modifier.fillMaxSize().testTag("reader-first-frame-ready")) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .testTag("reader-first-frame-body")
                .semantics(mergeDescendants = true) { contentDescription = "正文" }
                .clickable(role = Role.Button, onClickLabel = "操作正文") {
                    onAction(FirstFrameAction.BODY)
                }
                .padding(vertical = 4.dp),
        ) {
            page.lines.forEach { line ->
                BasicText(
                    text = line.text,
                    style = TextStyle(
                        fontSize = if (line.isTitle) 22.sp else 18.sp,
                        lineHeight = if (line.isTitle) 32.sp else 28.sp,
                        fontWeight = if (line.isTitle) FontWeight.Bold else FontWeight.Normal,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                )
            }
        }
        Box(Modifier.height(8.dp))
        BasicText(
            text = "第 ${page.chapterOrder + 1} 章 · 第 ${page.pageIndex + 1} 页 · " +
                "源 [${page.sourceStart}, ${page.sourceEnd})",
            style = TextStyle(fontSize = 12.sp),
            modifier = Modifier.testTag("reader-first-frame-status"),
        )
        Box(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.actions.filter { it != FirstFrameAction.BODY }.forEach { action ->
                FirstFrameActionButton(
                    action = action,
                    modifier = Modifier.testTag("reader-first-frame-action-${action.name}"),
                ) {
                    onAction(action)
                    when (action) {
                        FirstFrameAction.NEXT_PAGE -> controller.nextPage()
                        FirstFrameAction.PREVIOUS_PAGE -> controller.previousPage()
                        FirstFrameAction.RETRY -> controller.retry()
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun FirstFrameActionButton(
    action: FirstFrameAction,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clickable(role = Role.Button, onClickLabel = action.label, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicText(
            text = action.label,
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
        )
    }
}

private fun stepLabel(step: FirstFrameStep): String = when (step) {
    FirstFrameStep.PENDING -> "待开始"
    FirstFrameStep.RUNNING -> "准备中"
    FirstFrameStep.DONE -> "就绪"
    FirstFrameStep.FAILED -> "失败"
}

/**
 * Compose-friendly state bridge: the controller notifies from worker threads, the holder posts
 * every state to the main thread before it becomes a snapshot state read by the host.
 */
class FirstFrameStateHolder(
    initial: FirstFrameState = FirstFrameState.Loading(message = "正在准备阅读…"),
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = mutableStateOf(initial)

    val state: State<FirstFrameState> get() = _state

    val listener: (FirstFrameState) -> Unit = { next ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            _state.value = next
        } else {
            mainHandler.post { _state.value = next }
        }
    }
}
