package com.shuli.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.SourceProjectionMap

/**
 * Q04 device host state: owns one [ReaderSelectionSession], the currently laid-out pages and the
 * visible page, exposes copy/share/correction results as text and drives page/scroll commits
 * through the session's unified edge protocol.
 */
class SelectionHostState(
    val documentKey: String,
    val source: String,
    val map: SourceProjectionMap?,
    initialPages: List<SelectionPage>,
    visiblePageId: String,
    initialMode: SelectionMode = SelectionMode.PAGED,
    val maxInlineCopyChars: Int = 8_000,
) {
    var session = ReaderSelectionSession(documentKey, source, map, initialMode, maxInlineCopyChars)
        private set
    var pages: List<SelectionPage> = initialPages
        private set
    var visiblePage: SelectionPage = initialPages.first { it.pageId == visiblePageId }
        private set
    var mode: SelectionMode = initialMode
        private set
    var snapshot by mutableStateOf(session.snapshot())
        private set
    var renderTick by mutableStateOf(0L)
        private set
    var lastCopy by mutableStateOf("")
        private set
    var lastAction by mutableStateOf("")
        private set

    init {
        session.setPages(initialPages, visiblePageId)
        refresh()
    }

    fun refresh() {
        snapshot = session.snapshot()
        renderTick++
    }

    /** Replace the session with a fresh one over the same document (e.g. a different inline limit). */
    fun reset(maxInline: Int) {
        session = ReaderSelectionSession(documentKey, source, map, mode, maxInline)
        session.setPages(pages, visiblePage.pageId)
        lastCopy = ""
        lastAction = ""
        refresh()
    }

    fun begin(x: Float, y: Float) {
        session.beginAt(visiblePage, x, y)
        refresh()
    }

    fun drag(x: Float, y: Float) {
        session.moveFocusHandle(visiblePage, x, y)
        refresh()
    }

    fun endDrag() {
        session.endDrag()
        refresh()
    }

    fun commitNext() {
        val idx = pages.indexOfFirst { it.pageId == visiblePage.pageId }
        if (idx < 0 || idx + 1 >= pages.size) return
        visiblePage = pages[idx + 1]
        session.onPageCommitted(visiblePage, SelectionEdgeDirection.NEXT)
        refresh()
    }

    fun commitPrevious() {
        val idx = pages.indexOfFirst { it.pageId == visiblePage.pageId }
        if (idx <= 0) return
        visiblePage = pages[idx - 1]
        session.onPageCommitted(visiblePage, SelectionEdgeDirection.PREVIOUS)
        refresh()
    }

    fun copyDisplay() {
        lastCopy = describe(session.copy(SelectionCopyMode.DISPLAY))
        refresh()
    }

    fun copySource() {
        lastCopy = describe(session.copy(SelectionCopyMode.SOURCE))
        refresh()
    }

    fun shareDisplay() {
        lastAction = describeAction(session.shareRequest(SelectionCopyMode.DISPLAY))
        refresh()
    }

    fun correctSource() {
        lastAction = describeAction(session.correctionRequest(SelectionCopyMode.SOURCE))
        refresh()
    }

    fun rotate(newPages: List<SelectionPage>, newVisiblePageId: String) {
        pages = newPages
        visiblePage = newPages.first { it.pageId == newVisiblePageId }
        session.onLayoutChanged(newPages, newVisiblePageId)
        refresh()
    }

    fun background() {
        session.onBackground()
        refresh()
    }

    fun foreground() {
        session.onForeground()
        refresh()
    }

    fun cancel() {
        session.cancel()
        refresh()
    }

    fun scrollMode() {
        mode = SelectionMode.SCROLL
        session.setMode(SelectionMode.SCROLL)
        refresh()
    }

    fun pagedMode() {
        mode = SelectionMode.PAGED
        session.setMode(SelectionMode.PAGED)
        refresh()
    }

    private fun describe(result: SelectionCopyResult): String = when (result) {
        is SelectionCopyResult.Text -> "TEXT:${result.text}"
        is SelectionCopyResult.TooLarge ->
            "TOOLARGE:${result.chars}:${result.sourceStart}:${result.sourceEndExclusive}"
        SelectionCopyResult.Empty -> "EMPTY"
    }

    private fun describeAction(action: SelectionActionRequest?): String =
        if (action == null) "NONE"
        else "${action.action}:${action.requiresExport}:${action.text ?: "-"}:${action.sourceStart}:${action.sourceEndExclusive}"
}

/** Q04 device host rendering selection state and exposing copy/share/correction/edge controls. */
@Composable
fun SelectionHost(state: SelectionHostState, modifier: Modifier = Modifier) {
    val s = state.snapshot
    state.renderTick
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "Q04 active=${s.active} range=${s.sourceStart ?: "-"}..${s.sourceEndExclusive ?: "-"} " +
                "anchor=${s.anchorSource ?: "-"} focus=${s.focusSource ?: "-"} mode=${s.mode} " +
                "handles=${s.handles.size} visible=${s.handlesVisible} dragging=${s.dragging} " +
                "pending=${s.pendingEdge?.let { "${it.mode}:${it.direction}#${it.seq}" } ?: "-"} " +
                "pageTurns=${s.pageTurnRequests} scrolls=${s.scrollRequests} ignored=${s.ignoredCommits} " +
                "lenSource=${s.selectionLengthSource} lenDisplay=${s.selectionLengthDisplay}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("q04-status"),
        )
        BasicText(
            text = "COPY ${state.lastCopy}",
            style = TextStyle(fontSize = 11.sp, color = ink),
            modifier = Modifier.testTag("q04-copy"),
        )
        BasicText(
            text = "ACTION ${state.lastAction}",
            style = TextStyle(fontSize = 11.sp, color = ink),
            modifier = Modifier.testTag("q04-action"),
        )
        Row(Modifier.fillMaxWidth()) {
            SelectionAction("复制显示", "q04-copy-display") { state.copyDisplay() }
            SelectionAction("复制原文", "q04-copy-source") { state.copySource() }
            SelectionAction("分享", "q04-share") { state.shareDisplay() }
            SelectionAction("纠错", "q04-correct") { state.correctSource() }
        }
        Row(Modifier.fillMaxWidth()) {
            SelectionAction("下一页提交", "q04-commit-next") { state.commitNext() }
            SelectionAction("上一页提交", "q04-commit-prev") { state.commitPrevious() }
            SelectionAction("后台", "q04-background") { state.background() }
            SelectionAction("前台", "q04-foreground") { state.foreground() }
            SelectionAction("取消", "q04-cancel") { state.cancel() }
        }
        Row(Modifier.fillMaxWidth()) {
            SelectionAction("滚动模式", "q04-scroll") { state.scrollMode() }
            SelectionAction("分页模式", "q04-paged") { state.pagedMode() }
        }
    }
}

@Composable
private fun SelectionAction(label: String, tag: String, onClick: () -> Unit) {
    BasicText(
        text = label,
        style = TextStyle(fontSize = 12.sp),
        modifier = Modifier
            .testTag(tag)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick)
            .padding(6.dp),
    )
}
