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

/**
 * Q05 device host state over a [BookmarkSession]: tracks the visible page/first-line context,
 * all/visible/filtered bookmark lists, the last add/delete result and the last jump resolution.
 */
class BookmarkHostState(
    val bookId: String,
    val revisionId: String,
    val text: String,
    val repository: BookmarkRepository,
    chapters: List<BookmarkChapter>,
    initialContext: BookmarkVisibleContext,
    idPrefix: String = "bm-",
) {
    private var idCounter = 0
    val session = BookmarkSession(
        bookId = bookId,
        initialRevisionId = revisionId,
        repository = repository,
        initialText = text,
        initialChapters = chapters,
        nowMillis = { 1_000L },
        idFactory = { "$idPrefix${++idCounter}" },
    )
    var context by mutableStateOf(initialContext)
        private set
    var allItems by mutableStateOf(emptyList<BookmarkItem>())
        private set
    var visibleItems by mutableStateOf(emptyList<BookmarkItem>())
        private set
    var shownItems by mutableStateOf(emptyList<BookmarkItem>())
        private set
    var lastResult by mutableStateOf("")
        private set
    var lastJump by mutableStateOf("")
        private set
    var renderTick by mutableStateOf(0L)
        private set
    private var filter: BookmarkFilter = BookmarkFilter.All
    private var pendingSelection: BookmarkSelection? = null

    init {
        refresh()
    }

    fun refresh() {
        allItems = session.items(BookmarkFilter.All, context)
        visibleItems = session.items(BookmarkFilter.Visible, context)
        shownItems = session.items(filter, context)
        renderTick++
    }

    fun setPendingSelection(start: Long?, endExclusive: Long?) {
        pendingSelection = if (start == null || endExclusive == null) null else BookmarkSelection(start, endExclusive)
        refresh()
    }

    fun addFromFirstLine() {
        lastResult = describe(session.add(null, context))
        refresh()
    }

    fun addFromSelection(start: Long, endExclusive: Long, label: String) {
        pendingSelection = BookmarkSelection(start, endExclusive)
        lastResult = describe(session.add(pendingSelection, context, label))
        refresh()
    }

    fun addPending(label: String) {
        lastResult = describe(session.add(pendingSelection, context, label))
        refresh()
    }

    fun addFromSnippet(snippet: String, label: String = "摘录") {
        lastResult = describe(session.addFromSnippet(snippet, label))
        refresh()
    }

    fun confirmSnippet(snippet: String, offset: Long, label: String = "摘录") {
        lastResult = describe(session.confirmSnippet(snippet, offset, label))
        refresh()
    }

    fun delete(bookmarkId: String) {
        lastResult = "DELETE:$bookmarkId:${session.delete(bookmarkId)}"
        refresh()
    }

    fun deleteFirstVisible() {
        val id = visibleItems.firstOrNull()?.bookmarkId ?: return
        delete(id)
    }

    fun showAll() {
        filter = BookmarkFilter.All
        refresh()
    }

    fun showVisible() {
        filter = BookmarkFilter.Visible
        refresh()
    }

    fun filterText(query: String) {
        filter = BookmarkFilter.Text(query)
        refresh()
    }

    fun relayout(newContext: BookmarkVisibleContext) {
        context = newContext
        refresh()
    }

    fun rechapter(chapters: List<BookmarkChapter>) {
        session.onRechaptered(chapters)
        refresh()
    }

    fun jump(bookmarkId: String, mode: BookmarkViewMode = BookmarkViewMode.PAGED) {
        lastJump = describeJump(session.resolveJump(bookmarkId, mode))
        refresh()
    }

    fun confirmJump(bookmarkId: String, mode: BookmarkViewMode = BookmarkViewMode.PAGED) {
        lastJump = describeJump(session.resolveJump(bookmarkId, mode, confirmed = true))
        refresh()
    }

    fun jumpFirst(mode: BookmarkViewMode) {
        val id = visibleItems.firstOrNull()?.bookmarkId ?: shownItems.firstOrNull()?.bookmarkId ?: return
        jump(id, mode)
    }

    fun changeRevision(newRevisionId: String, newText: String) {
        session.onRevisionChanged(newRevisionId, newText)
        refresh()
    }

    private fun describe(result: BookmarkAddResult): String = when (result) {
        is BookmarkAddResult.Added ->
            "ADDED:${result.bookmarkId}:${result.sourceOffset}:${result.label}:${result.fromSelection}"
        is BookmarkAddResult.Existing -> "EXISTING:${result.bookmarkId}:${result.sourceOffset}"
        is BookmarkAddResult.NeedsVerification -> "VERIFY:${result.candidates}"
        is BookmarkAddResult.NotFound -> "NOTFOUND:${result.snippet}"
        BookmarkAddResult.Invalid -> "INVALID"
    }

    private fun describeJump(result: BookmarkJumpResult): String = when (result) {
        is BookmarkJumpResult.Jump ->
            "JUMP:${result.sourceOffset}:${result.chapterId}:${result.revisionId}:${result.viewMode}:${result.chapterTitle}"
        is BookmarkJumpResult.NeedsVerification -> "VERIFY:${result.reason}:${result.message}"
        BookmarkJumpResult.Missing -> "MISSING"
    }
}

/** Q05 device host: state, item list, add/delete/filter/jump controls. */
@Composable
fun BookmarkHost(state: BookmarkHostState, modifier: Modifier = Modifier) {
    state.renderTick
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "Q05 all=${state.allItems.size} visible=${state.visibleItems.size} shown=${state.shownItems.size} " +
                "lit=${state.allItems.count { it.lit }} page=[${state.context.pageSourceStart},${state.context.pageSourceEndExclusive}) " +
                "firstLine=${state.context.firstLineSourceStart} revision=${state.session.activeRevisionId} " +
                "result=${state.lastResult} jump=${state.lastJump}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("q05-status"),
        )
        BasicText(
            text = "ITEMS " + state.shownItems.joinToString(" | ") {
                "${it.bookmarkId}@${it.utf16}:${it.label}:lit=${it.lit}"
            },
            style = TextStyle(fontSize = 11.sp, color = ink),
            modifier = Modifier.testTag("q05-items"),
        )
        Row(Modifier.fillMaxWidth()) {
            BookmarkAction("首行书签", "q05-add-first") { state.addFromFirstLine() }
            BookmarkAction("选区书签", "q05-add-pending") { state.addPending("选区") }
            BookmarkAction("清除选区", "q05-clear-selection") { state.setPendingSelection(null, null) }
            BookmarkAction("全部", "q05-show-all") { state.showAll() }
            BookmarkAction("仅可见", "q05-show-visible") { state.showVisible() }
        }
        Row(Modifier.fillMaxWidth()) {
            BookmarkAction("删除首个可见", "q05-delete-first") { state.deleteFirstVisible() }
            BookmarkAction("分页跳转", "q05-jump-paged") { state.jumpFirst(BookmarkViewMode.PAGED) }
            BookmarkAction("滚动跳转", "q05-jump-scroll") { state.jumpFirst(BookmarkViewMode.SCROLL) }
        }
    }
}

@Composable
private fun BookmarkAction(label: String, tag: String, onClick: () -> Unit) {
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
