package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.ReaderBackground
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.PageMetrics

/** V06 device-host state: owns the unified session and republishes after each journey step. */
class NewReaderHostState(
    initial: NewReaderSession,
    val shelf: V06ShelfStore,
    private val chapters: List<V06Chapter>,
    private val textRevision: String,
    private val bodyConfig: LayoutConfig,
    private val titleConfig: LayoutConfig,
    private val metrics: GlyphMetrics,
    private val titleMetrics: GlyphMetrics,
    private val pageMetrics: PageMetrics,
    private val bookmarkedChapterId: String?,
) {
    var session by mutableStateOf(initial)
        private set
    var revision by mutableIntStateOf(0)
        private set

    fun publish() {
        revision++
    }

    fun next() {
        session.nextPage()
        publish()
    }

    fun previous() {
        session.previousPage()
        publish()
    }

    fun sealImport() {
        session.sealImport()
        publish()
    }

    fun changeRule(newStructureRevision: String = "st-device-2") {
        session.changeSegmentationRule(newStructureRevision, chapters)
        publish()
    }

    fun switchScroll() {
        session.changeLayout(session.currentLayoutKey() + "-scroll", V06ViewMode.SCROLL)
        session.setViewportHeightPx(240f)
        publish()
    }

    fun switchPaged() {
        session.changeLayout(session.currentLayoutKey() + "-paged", V06ViewMode.PAGED)
        publish()
    }

    fun reopenFromShelf() {
        session.closeToShelf()
        session = NewReaderSession.reopenFromShelf(
            shelf = shelf,
            bookId = "v06-device-book",
            chapters = chapters,
            textRevision = textRevision,
            structureRevision = session.currentStructureRevision(),
            layoutKey = session.currentLayoutKey(),
            viewMode = session.currentViewMode(),
            bodyConfig = bodyConfig,
            titleConfig = titleConfig,
            metrics = metrics,
            titleMetrics = titleMetrics,
            pageMetrics = pageMetrics,
            bookmarkedChapterId = bookmarkedChapterId,
        )
        publish()
    }
}

@Composable
fun NewReaderHost(
    state: NewReaderHostState,
    modifier: Modifier = Modifier,
) {
    val session = state.session
    val footer = session.currentFooter()
    val page = session.currentPage()
    val toc = session.tocController()
    val ink = Color(ReaderBackground.PaperWhite.inkArgb)
    val paper = Color(ReaderBackground.PaperWhite.paperArgb)
    Column(
        modifier
            .fillMaxSize()
            .background(paper)
            .safeDrawingPadding()
            .padding(12.dp),
    ) {
        BasicText(
            text = "V06 NEW READER chapter=${session.currentChapterId()} page=${page?.pageIndex?.plus(1) ?: "-"}/" +
                "${page?.pageCount ?: "-"} anchor=${session.currentAnchorUtf16()} layout=${session.currentLayoutKey()} " +
                "mode=${session.currentViewMode()} importing=${session.isImporting()} exact=${footer.exact} " +
                "total=${footer.totalPages ?: "?"} stale=${session.staleCountResultsIgnored} " +
                "toc=${toc.entries.size} selected=${toc.selectedChapterId ?: "-"} revision=${state.revision}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("v06-status"),
        )
        BasicText(
            text = session.currentChapterTitle(),
            style = TextStyle(fontSize = 22.sp, color = ink),
            modifier = Modifier.testTag("v06-title"),
        )
        BasicText(
            text = if (page != null) {
                "正文范围 [${page.startUtf16},${page.endUtf16})；原文锚点 ${session.currentAnchorUtf16()}；" +
                    "仅新读端会话提供；目录/规则/版式/跨章导航与计页迟到隔离共用同一锚点。"
            } else {
                "滚动模式：原文锚点 ${session.currentAnchorUtf16()}；行组窗口由 ContinuousScrollSession 提供。"
            },
            style = TextStyle(fontSize = 16.sp, color = ink),
            modifier = Modifier.testTag("v06-body"),
        )
        Row(Modifier.fillMaxWidth()) {
            HostAction("下一页", "v06-next") { state.next() }
            HostAction("上一页", "v06-prev") { state.previous() }
            HostAction("封存导入", "v06-seal") { state.sealImport() }
        }
        Row(Modifier.fillMaxWidth()) {
            HostAction("改规则", "v06-rule") { state.changeRule() }
            HostAction("切滚动", "v06-scroll") { state.switchScroll() }
            HostAction("切分页", "v06-paged") { state.switchPaged() }
        }
        Row(Modifier.fillMaxWidth()) {
            HostAction("回书架重开", "v06-reopen") { state.reopenFromShelf() }
        }
    }
}

@Composable
private fun HostAction(label: String, tag: String, onClick: () -> Unit) {
    BasicText(
        text = label,
        style = TextStyle(fontSize = 14.sp),
        modifier = Modifier
            .testTag(tag)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick)
            .padding(8.dp),
    )
}
