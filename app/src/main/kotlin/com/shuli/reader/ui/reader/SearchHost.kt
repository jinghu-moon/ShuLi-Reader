package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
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
import com.shuli.reader.data.CopyVisible
import com.shuli.reader.data.HideSource
import com.shuli.reader.data.RangeKind
import com.shuli.reader.data.ReplaceSource

/** Q02 device-host state (search range is explicit; results bind the current snapshot version). */
class ProjectionSearchHostState(
    val initialDoc: SearchDocument,
    val editedDoc: SearchDocument,
    val pageDoc: SearchDocument,
) {
    var doc by mutableStateOf(initialDoc)
        private set
    var result by mutableStateOf<ProjectionSearchResult?>(null)
        private set
    var highlights by mutableStateOf(emptyList<PageSearchHighlight>())
        private set
    var stale by mutableStateOf(false)
        private set
    var lastQuery by mutableStateOf("")
        private set

    fun search(query: String, scope: SearchScope) {
        lastQuery = query
        val r = ProjectionSearch.search(doc, query, scope)
        result = r
        highlights = r.items.flatMap { ProjectionSearch.highlightsByPage(doc, it) }
        stale = false
    }

    fun editDocument() {
        stale = result?.isStale(editedDoc.snapshotKey) ?: false
        doc = editedDoc
        highlights = emptyList()
    }

    fun requery() {
        if (lastQuery.isNotEmpty()) search(lastQuery, result?.scope ?: SearchScope.DISPLAY)
    }

    fun searchPages() {
        val q = "89AB"
        lastQuery = q
        val r = ProjectionSearch.search(pageDoc, q, SearchScope.DISPLAY)
        result = r
        highlights = r.items.flatMap { ProjectionSearch.highlightsByPage(pageDoc, it) }
        stale = false
    }
}

@Composable
fun ProjectionSearchHost(state: ProjectionSearchHostState, modifier: Modifier = Modifier) {
    val ink = Color(0xFF1F1F1F)
    val paper = Color(0xFFFFFFFF)
    val r = state.result
    Column(modifier.fillMaxSize().background(paper).padding(12.dp)) {
        BasicText(
            text = "Q02 SEARCH scope=${r?.scope?.label ?: "未搜索"} label=${r?.scope?.name ?: "-"} " +
                "version=${state.doc.snapshotKey} resultVersion=${r?.snapshotKey ?: "-"} " +
                "results=${r?.count ?: 0} truncated=${r?.truncated ?: false} stale=${state.stale} " +
                "query=${state.lastQuery} highlights=${state.highlights.size}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("q02-status"),
        )
        Row(Modifier.fillMaxWidth()) {
            SearchAction("搜索显示目标", "q02-display-target") { state.search("目标", SearchScope.DISPLAY) }
            SearchAction("搜索原文目标", "q02-source-target") { state.search("目标", SearchScope.SOURCE) }
            SearchAction("搜索原文隐藏", "q02-source-hidden") { state.search("□", SearchScope.SOURCE) }
        }
        Row(Modifier.fillMaxWidth()) {
            SearchAction("搜索显示隐藏", "q02-display-hidden") { state.search("□", SearchScope.DISPLAY) }
            SearchAction("编辑文档", "q02-edit") { state.editDocument() }
            SearchAction("重新搜索", "q02-requery") { state.requery() }
            SearchAction("跨页高亮", "q02-pages") { state.searchPages() }
        }
        if (r != null) {
            BasicText(
                text = "范围：${r.scope.label}（${r.scope.name}）；快照 ${r.snapshotKey}；结果 ${r.count} 条",
                style = TextStyle(fontSize = 13.sp, color = ink),
                modifier = Modifier.testTag("q02-scope"),
            )
            for ((i, item) in r.items.withIndex()) {
                BasicText(
                    text = "结果$i：原文[${item.sourceStart},${item.sourceEndExclusive}) 显示[${item.displayRange.start},${item.displayRange.endExclusive}) " +
                        "匹配=${item.matchText} 摘要=${item.summaryBefore}⟦${item.matchText}⟧${item.summaryAfter} " +
                        "隐藏=${item.hiddenSourceChars} 警告=${item.warning ?: "无"}",
                    style = TextStyle(fontSize = 12.sp, color = ink),
                    modifier = Modifier.testTag("q02-result-$i"),
                )
            }
            if (state.highlights.isNotEmpty()) {
                BasicText(
                    text = state.highlights.joinToString(" | ") {
                        "页${it.pageId}[${it.startInPage},${it.endInPageExclusive})/源[${it.sourceRange.start},${it.sourceRange.endExclusive})"
                    },
                    style = TextStyle(fontSize = 12.sp, color = ink),
                    modifier = Modifier.testTag("q02-highlights"),
                )
            }
        }
        if (state.stale) {
            BasicText(
                text = "文档版本已变化：旧结果已失效，请重新搜索",
                style = TextStyle(fontSize = 12.sp, color = ink),
                modifier = Modifier.testTag("q02-stale"),
            )
        }
    }
}

@Composable
private fun SearchAction(label: String, tag: String, onClick: () -> Unit) {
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

/** Builds the Q02 device documents (hidden indent, edited version, page-spanning match). */
object ProjectionSearchHostFixtures {
    fun documents(): Triple<SearchDocument, SearchDocument, SearchDocument> {
        val source = "□□甲乙丙丁目标戊"
        val doc = SearchDocument.mapped(
            "device-v1",
            source,
            listOf(HideSource(0, 2, RangeKind.HiddenIndent), CopyVisible(2, source.length - 2)),
            listOf(SearchPageRange("p0", 0, 6), SearchPageRange("p1", 6, source.length.toLong())),
        )
        val edited = SearchDocument.mapped(
            "device-v2",
            "□□甲乙丙丁目标戊改",
            listOf(CopyVisible(0, 2), HideSource(2, 2, RangeKind.HiddenIndent), CopyVisible(4, 6)),
        )
        val pageSource = "0123456789ABCDEFGHIJ"
        val pageDoc = SearchDocument.mapped(
            "device-v3", pageSource, listOf(CopyVisible(0, pageSource.length)),
            listOf(SearchPageRange("pg0", 0, 10), SearchPageRange("pg1", 10, 20)),
        )
        return Triple(doc, edited, pageDoc)
    }
}
