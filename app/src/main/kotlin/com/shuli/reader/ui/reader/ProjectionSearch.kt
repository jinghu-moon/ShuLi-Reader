package com.shuli.reader.ui.reader

import com.shuli.reader.data.CopyVisible
import com.shuli.reader.data.MappingRun
import com.shuli.reader.data.ProjectedRange
import com.shuli.reader.data.RangeKind
import com.shuli.reader.data.SourceProjectionMap
import com.shuli.reader.data.SourceProjectionMapBuilder
import reader.layout.SourceRange
import com.shuli.reader.data.ReplaceSource
import com.shuli.reader.data.MappingOp
import com.shuli.reader.data.HideSource
import com.shuli.reader.data.CollapseBlank
import com.shuli.reader.data.InsertDisplay
import reader.layout.SearchMatch
import reader.layout.StringWindowSearchSource
import reader.layout.WindowSearch

enum class SearchScope(val label: String) {
    DISPLAY("显示文本"),
    SOURCE("原文"),
}

data class SearchPageRange(val pageId: String, val sourceStart: Long, val sourceEndExclusive: Long)

data class SearchDocument(
    val snapshotKey: String,
    val source: String,
    val map: SourceProjectionMap,
    val pageRanges: List<SearchPageRange> = emptyList(),
) {
    val displayText: String get() = map.projectedText

    companion object {
        /** Build a map from ordered ops covering [source] (typically F04/BasicReadingFormatter output). */
        fun mapped(snapshotKey: String, source: String, ops: List<MappingOp>, pages: List<SearchPageRange> = emptyList()): SearchDocument {
            val map = SourceProjectionMapBuilder.build(source, 0L, ops)
            return SearchDocument(snapshotKey, source, map, pages)
        }
    }
}

data class ProjectionSearchItem(
    val scope: SearchScope,
    val snapshotKey: String,
    val query: String,
    val sourceRange: SourceRange,
    val displayRange: ProjectedRange,
    val matchText: String,
    val summaryBefore: String,
    val summaryAfter: String,
    val summary: String,
    val hiddenSourceChars: Int,
    val warning: String?,
) {
    val sourceStart: Long get() = sourceRange.start
    val sourceEndExclusive: Long get() = sourceRange.endExclusive
}

data class PageSearchHighlight(
    val pageId: String,
    val pageSourceStart: Long,
    val pageSourceEndExclusive: Long,
    /** Highlight range inside the page (0-based from pageSourceStart). */
    val startInPage: Int,
    val endInPageExclusive: Int,
    /** Absolute source range of this highlight segment. */
    val sourceRange: SourceRange,
)

data class ProjectionSearchResult(
    val scope: SearchScope,
    val snapshotKey: String,
    val query: String,
    val items: List<ProjectionSearchItem>,
    val truncated: Boolean,
    val maxResults: Int,
) {
    val count: Int get() = items.size
    fun isStale(currentSnapshotKey: String): Boolean = currentSnapshotKey != snapshotKey
    fun hasHiddenMatch(): Boolean = items.any { it.hiddenSourceChars > 0 }
}

/**
 * Q02 display/source search. The same F04 [SourceProjectionMap] resolves the two scopes:
 * DISPLAY (default) searches the projected text and maps every match back to its exact original
 * UTF-16 [SourceRange]; SOURCE searches raw source and reports the source range even where the
 * match is hidden, collapsed or replaced (with hidden-character count and an explicit warning).
 * Results carry the snapshot version; summaries come from separately requested context and are
 * clipped at grapheme boundaries. Matches map deterministically to page highlight segments.
 */
object ProjectionSearch {
    const val DEFAULT_CONTEXT_CHARS = 24

    fun search(
        document: SearchDocument,
        query: CharSequence,
        scope: SearchScope = SearchScope.DISPLAY,
        maxResults: Int = 200,
        contextChars: Int = DEFAULT_CONTEXT_CHARS,
        windowChars: Int = WindowSearch.DEFAULT_WINDOW_CHARS,
        ignoreCase: Boolean = true,
    ): ProjectionSearchResult {
        require(maxResults >= 0 && contextChars >= 0) { "maxResults/contextChars must be non-negative" }
        val text = if (scope == SearchScope.DISPLAY) document.displayText else document.source
        val found = WindowSearch.search(
            StringWindowSearchSource(text), query, 0, text.length,
            windowChars = windowChars, maxResults = maxResults, ignoreCase = ignoreCase,
        )
        val items = ArrayList<ProjectionSearchItem>(found.matches.size)
        for (m in found.matches) {
            items += when (scope) {
                SearchScope.DISPLAY -> displayItem(document, query.toString(), m, contextChars)
                SearchScope.SOURCE -> sourceItem(document, query.toString(), m, contextChars)
            }
        }
        return ProjectionSearchResult(scope, document.snapshotKey, query.toString(), items, found.stats.truncatedByLimit, maxResults)
    }

    private fun displayItem(
        doc: SearchDocument,
        query: String,
        m: SearchMatch,
        contextChars: Int,
    ): ProjectionSearchItem {
        val display = doc.displayText
        val projected = ProjectedRange(m.start, m.endExclusive)
        val source = doc.map.sourceRangeFor(projected)
        val hidden = hiddenSourceCount(doc.map, source)
        val before = clipBeforeGrapheme(display, (m.start - contextChars).coerceAtLeast(0), m.start)
        val after = clipAfterGrapheme(display, m.endExclusive, (m.endExclusive + contextChars).coerceAtMost(display.length))
        return ProjectionSearchItem(
            scope = SearchScope.DISPLAY,
            snapshotKey = doc.snapshotKey,
            query = query,
            sourceRange = source,
            displayRange = projected,
            matchText = display.substring(m.start, m.endExclusive),
            summaryBefore = before,
            summaryAfter = after,
            summary = before + display.substring(m.start, m.endExclusive) + after,
            hiddenSourceChars = hidden,
            warning = warningFor(SearchScope.DISPLAY, hidden),
        )
    }

    private fun sourceItem(
        doc: SearchDocument,
        query: String,
        m: SearchMatch,
        contextChars: Int,
    ): ProjectionSearchItem {
        val source = doc.source
        val range = SourceRange(m.start.toLong(), m.endExclusive.toLong())
        val projected = doc.map.projectedRangeFor(range)
        val hidden = hiddenSourceCount(doc.map, range)
        val before = clipBeforeGrapheme(source, (m.start - contextChars).coerceAtLeast(0), m.start)
        val after = clipAfterGrapheme(source, m.endExclusive, (m.endExclusive + contextChars).coerceAtMost(source.length))
        return ProjectionSearchItem(
            scope = SearchScope.SOURCE,
            snapshotKey = doc.snapshotKey,
            query = query,
            sourceRange = range,
            displayRange = projected,
            matchText = source.substring(m.start, m.endExclusive),
            summaryBefore = before,
            summaryAfter = after,
            summary = before + source.substring(m.start, m.endExclusive) + after,
            hiddenSourceChars = hidden,
            warning = warningFor(SearchScope.SOURCE, hidden),
        )
    }

    private fun warningFor(scope: SearchScope, hidden: Int): String? = when {
        hidden <= 0 -> null
        scope == SearchScope.SOURCE -> "匹配包含隐藏/折叠字符（${hidden} 个）；编辑前请核对隐藏区"
        else -> "显示匹配映射到含隐藏/折叠字符的原文范围（${hidden} 个）"
    }

    private fun hiddenSourceCount(map: SourceProjectionMap, range: SourceRange): Int {
        var count = 0
        for (run in map.runs) {
            if (run.kind != RangeKind.HiddenIndent && run.kind != RangeKind.HiddenControl && run.kind != RangeKind.CollapsedBlank) continue
            val a = maxOf(range.start, run.sourceStart)
            val b = minOf(range.endExclusive, run.sourceEndExclusive)
            if (b > a) count += (b - a).toInt()
        }
        return count
    }

    /** Split a result's source range over page source ownership intervals (adjacent pages share half-open boundaries). */
    fun highlightsByPage(document: SearchDocument, item: ProjectionSearchItem): List<PageSearchHighlight> {
        val out = ArrayList<PageSearchHighlight>()
        for (p in document.pageRanges) {
            val a = maxOf(item.sourceRange.start, p.sourceStart)
            val b = minOf(item.sourceRange.endExclusive, p.sourceEndExclusive)
            if (b > a) {
                out += PageSearchHighlight(
                    pageId = p.pageId,
                    pageSourceStart = p.sourceStart,
                    pageSourceEndExclusive = p.sourceEndExclusive,
                    startInPage = (a - p.sourceStart).toInt(),
                    endInPageExclusive = (b - p.sourceStart).toInt(),
                    sourceRange = SourceRange(a, b),
                )
            }
        }
        return out
    }

    /** Clip [start,end) to grapheme boundaries for a summary slice; never splits surrogate pairs/clusters. */
    fun clipBeforeGrapheme(text: CharSequence, start: Int, end: Int): String {
        var s = start.coerceIn(0, text.length)
        val e = end.coerceIn(s, text.length)
        while (s < e && !isGraphemeBoundary(text, s)) s++
        return text.substring(s, e)
    }

    fun clipAfterGrapheme(text: CharSequence, start: Int, end: Int): String {
        val s = start.coerceIn(0, text.length)
        var e = end.coerceIn(s, text.length)
        while (e > s && !isGraphemeBoundary(text, e)) e--
        return text.substring(s, e)
    }

    private fun isGraphemeBoundary(text: CharSequence, index: Int): Boolean {
        if (index <= 0 || index >= text.length) return true
        if (text[index - 1] in '\uD800'..'\uDBFF' && text[index] in '\uDC00'..'\uDFFF') return false
        val prev = Character.codePointBefore(text, index)
        val cur = Character.codePointAt(text, index)
        if (prev == 0x200D) return false
        if (isExtend(cur)) return false
        if (isRegional(prev) && isRegional(cur)) {
            var count = 0
            var i = index
            while (i > 0) {
                val cp = Character.codePointBefore(text, i)
                if (!isRegional(cp)) break
                count++
                i -= Character.charCount(cp)
            }
            if (count % 2 == 1) return false
        }
        return true
    }

    private fun isExtend(cp: Int): Boolean {
        if (cp == 0x200D || cp == 0x200C) return true
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isRegional(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF
}
