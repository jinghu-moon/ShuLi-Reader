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
import com.shuli.reader.data.ShelfSessionBinding
import reader.layout.StringWindowSearchSource
import reader.layout.WindowSearchSource

/** Q03 device/in-memory catalog: committed chapter ranges + bounded counting window sources. */
class InMemorySearchCatalog : SearchChapterCatalog {
    private val chaptersByRevision = HashMap<String, List<SearchChapterRef>>()
    private val sources = HashMap<String, StringWindowSearchSource>()

    private fun key(bookId: String, revisionId: String, chapterId: String) = "$bookId|$revisionId|$chapterId"

    fun addBook(ref: SearchBookRef, chapters: List<Pair<String, String>>) {
        var cursor = 0L
        val list = chapters.mapIndexed { i, (id, text) ->
            val chapter = SearchChapterRef(
                bookId = ref.bookId,
                bookTitle = ref.title,
                revisionId = ref.revisionId,
                chapterId = id,
                title = "${ref.title}第${i + 1}章",
                startUtf16 = cursor,
                endExclusive = cursor + text.length,
            )
            sources[key(ref.bookId, ref.revisionId, id)] = StringWindowSearchSource(text)
            cursor += text.length + 1
            chapter
        }
        chaptersByRevision["${ref.bookId}|${ref.revisionId}"] = list
    }

    override fun chapters(book: SearchBookRef): List<SearchChapterRef> =
        chaptersByRevision["${book.bookId}|${book.revisionId}"] ?: emptyList()

    override fun source(chapter: SearchChapterRef): WindowSearchSource =
        sources[key(chapter.bookId, chapter.revisionId, chapter.chapterId)]
            ?: error("missing source ${chapter.bookId}/${chapter.revisionId}/${chapter.chapterId}")

    fun readCalls(bookId: String, revisionId: String, chapterId: String): Int =
        sources[key(bookId, revisionId, chapterId)]?.readCalls ?: 0

    fun totalReads(): Int = sources.values.sumOf { it.readCalls }
}

/**
 * Q03 host state over an S06 shelf binding: starting a new search replaces the current stream,
 * stepping drives one source window at a time, and shelf lock/hide changes flow through the
 * production [ShelfSearchAccessGate].
 */
class SearchStreamHostState(
    val shelf: ShelfSessionBinding,
    val catalog: InMemorySearchCatalog,
) {
    var openBookId: String? = null
    var openRevisionId: String? = null
    var currentChapterId: String? = "big"
    val gate: ShelfSearchAccessGate = ShelfSearchAccessGate(shelf, { openBookId }, { openRevisionId })

    var stream: SearchResultStream? = null
        private set
    var snapshot by mutableStateOf<SearchStreamSnapshot?>(null)
        private set
    var renderTick by mutableStateOf(0L)
        private set
    private var nextSearchId = 0L

    fun openBook(bookId: String, revisionId: String) {
        openBookId = bookId
        openRevisionId = revisionId
    }

    fun startChapter(
        chapterId: String,
        query: String = "目标",
        windowChars: Int = 4096,
        maxResults: Int = 50,
        batchSize: Int = 4,
    ) {
        currentChapterId = chapterId
        newStream(SearchScopeQ03.CHAPTER, query, chapterId, windowChars, maxResults, batchSize)
    }

    fun startBook(query: String = "目标", windowChars: Int = 4096, maxResults: Int = 50, batchSize: Int = 4) {
        newStream(SearchScopeQ03.BOOK, query, null, windowChars, maxResults, batchSize)
    }

    fun startLibrary(query: String = "目标", windowChars: Int = 65536, maxResults: Int = 50, batchSize: Int = 4) {
        newStream(SearchScopeQ03.LIBRARY, query, null, windowChars, maxResults, batchSize)
    }

    private fun newStream(
        scope: SearchScopeQ03,
        query: String,
        chapterId: String?,
        windowChars: Int,
        maxResults: Int,
        batchSize: Int,
    ) {
        stream = SearchResultStream(
            searchId = ++nextSearchId,
            scope = scope,
            query = query,
            gate = gate,
            catalog = catalog,
            currentBookId = openBookId,
            currentRevisionId = openRevisionId,
            currentChapterId = chapterId,
            windowChars = windowChars,
            maxResults = maxResults,
            batchSize = batchSize,
        )
        refresh()
    }

    fun advance(windows: Int) {
        stream?.advance(windows)
        refresh()
    }

    fun cancel() {
        stream?.cancel()
        refresh()
    }

    fun lock() {
        shelf.setLocked(true)
        refresh()
    }

    fun unlock() {
        shelf.setLocked(false)
        refresh()
    }

    fun hide(group: String) {
        shelf.setHiddenGroups(setOf(group))
        refresh()
    }

    fun showAll() {
        shelf.setHiddenGroups(emptySet())
        refresh()
    }

    fun switchBook(bookId: String, revisionId: String) {
        openBook(bookId, revisionId)
        refresh()
    }

    fun refresh() {
        snapshot = stream?.snapshot()
        renderTick++
    }
}

/** Q03 device host: explicit scope, live progress, hit list and cancel/lock/hide controls. */
@Composable
fun SearchStreamHost(state: SearchStreamHostState, modifier: Modifier = Modifier) {
    val s = state.snapshot
    state.renderTick // subscribe to viewport/catalog-only refreshes
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "Q03 stage=${s?.stage ?: "-"} scope=${s?.scope?.name ?: "-"} " +
                "chars=${s?.progress?.charsScanned ?: 0L} total=${s?.progress?.totalChars ?: 0L} " +
                "windows=${s?.progress?.windows ?: 0} hits=${s?.hits?.size ?: 0} pending=${s?.pendingHits ?: 0} " +
                "reads=${state.catalog.totalReads()} invalid=${s?.invalidReason ?: "-"} " +
                "cancelled=${s?.cancelled ?: false} complete=${s?.complete ?: false} " +
                "truncated=${s?.truncated ?: false} late=${s?.lateAdvancesBlocked ?: 0}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("q03-status"),
        )
        BasicText(
            text = "HITS " + (s?.hits?.joinToString(" | ") {
                "${it.bookId}/${it.chapterId}@${it.startUtf16}..${it.endExclusive}(${it.revisionId})#${it.ordinal}"
            } ?: ""),
            style = TextStyle(fontSize = 11.sp, color = ink),
            modifier = Modifier.testTag("q03-hits"),
        )
        Row(Modifier.fillMaxWidth()) {
            StreamAction("搜索当前章", "q03-start-chapter") { state.startChapter(state.currentChapterId ?: "big") }
            StreamAction("搜索全书", "q03-start-book") { state.startBook() }
            StreamAction("跨书搜索", "q03-start-library") { state.startLibrary() }
        }
        Row(Modifier.fillMaxWidth()) {
            StreamAction("扫描一窗", "q03-step") { state.advance(1) }
            StreamAction("扫描全部", "q03-step-all") { state.advance(100_000) }
            StreamAction("取消搜索", "q03-cancel") { state.cancel() }
        }
        Row(Modifier.fillMaxWidth()) {
            StreamAction("锁定书架", "q03-lock") { state.lock() }
            StreamAction("隐藏私密组", "q03-hide") { state.hide("private") }
        }
    }
}

@Composable
private fun StreamAction(label: String, tag: String, onClick: () -> Unit) {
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
