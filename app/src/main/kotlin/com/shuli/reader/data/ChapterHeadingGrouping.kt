package com.shuli.reader.data

import reader.layout.ChapterMatchView
import reader.layout.SourceRange

/**
 * C02 one logical heading occurrence from segmentation. [hasBodyAfter] means effective
 * (non-blank) body text follows before the next heading; only a heading without it can be
 * folded into an immediately following equivalent heading. Grouping is display-only and
 * never removes logical chapters or text.
 */
data class ChapterHeadingOccurrence(
    val chapterId: String,
    val headingText: String,
    val sourceRange: SourceRange,
    val hasBodyAfter: Boolean,
    val volumeKey: String = "",
)

data class DisplayHeadingGroup(
    val chapterIds: List<String>,
    val headingTexts: List<String>,
    val headingRanges: List<SourceRange>,
    val displayTitle: String,
    val volumeKey: String,
)

data class ChapterNumberConflict(
    val volumeKey: String,
    val numberKey: String,
    val unit: String,
    val chapterIds: List<String>,
    val headingTexts: List<String>,
)

data class ChapterHeadingGrouping(
    val groups: List<DisplayHeadingGroup>,
    val conflicts: List<ChapterNumberConflict>,
    val logicalChapterCount: Int,
)

internal data class ChapterHeadingKey(
    val number: String,
    val unit: String,
    val subtitle: String,
)

/**
 * C02: adjacent equivalent headings only. Front-matter fields (number, unit, subtitle) are
 * compared in a canonical view so formatting differences (leading zeroes, full-width digits,
 * "章 " vs "章．" separator) do not hide an equivalent duplicate; different subtitles or a
 * heading that already has body text stay separate logical chapters and are reported for review.
 */
internal object ChapterHeadingGrouper {
    private const val NUMERALS = "〇零一二三四五六七八九十百千万两壹贰叁肆伍陆柒捌玖拾佰仟"
    private const val UNITS = "章节回卷集部篇"

    private data class ConflictKey(val volumeKey: String, val number: String, val unit: String)

    private fun isNumeralChar(c: Char): Boolean =
        c in '0'..'9' || NUMERALS.indexOf(c) >= 0

    private fun isSubtitleChar(c: Char): Boolean =
        c.isLetterOrDigit() || c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' ||
            c in '\u3040'..'\u30FF' || c in '\uAC00'..'\uD7AF'

    fun headingKey(headingText: String): ChapterHeadingKey? {
        val compact = StringBuilder()
        for (ch in headingText) {
            val normalized = ChapterMatchView.normalizeChar(ch)
            if (!ChapterMatchView.isHorizontalSpace(normalized)) compact.append(normalized)
        }
        val text = compact.toString()
        if (!text.startsWith("第")) return null
        var i = 1
        val numberStart = i
        while (i < text.length && isNumeralChar(text[i])) i += 1
        if (i == numberStart || i >= text.length) return null
        val unit = text[i]
        if (unit !in UNITS) return null
        val rawNumber = text.substring(numberStart, i)
        val number = if (rawNumber.all { it in '0'..'9' }) {
            rawNumber.trimStart('0').ifEmpty { "0" }
        } else {
            rawNumber
        }
        val subtitle = buildString {
            for (c in text.substring(i + 1)) if (isSubtitleChar(c)) append(c)
        }
        return ChapterHeadingKey(number, unit.toString(), subtitle)
    }

    fun group(headings: List<ChapterHeadingOccurrence>): ChapterHeadingGrouping {
        require(headings.all { it.chapterId.isNotBlank() }) { "Heading chapter ids must not be blank" }
        require(headings.map { it.chapterId }.distinct().size == headings.size) {
            "Heading chapter ids must be unique"
        }
        val keys = headings.map { headingKey(it.headingText) }
        val groups = ArrayList<DisplayHeadingGroup>()
        val groupIndexByChapter = HashMap<String, Int>()
        var i = 0
        while (i < headings.size) {
            val start = i
            val key = keys[i]
            if (key != null) {
                while (i + 1 < headings.size) {
                    val current = headings[i]
                    val next = headings[i + 1]
                    val nextKey = keys[i + 1]
                    if (nextKey == null || nextKey != key) break
                    if (current.volumeKey != next.volumeKey) break
                    if (current.hasBodyAfter) break
                    i += 1
                }
            }
            val items = headings.subList(start, i + 1)
            val group = DisplayHeadingGroup(
                chapterIds = items.map { it.chapterId },
                headingTexts = items.map { it.headingText },
                headingRanges = items.map { it.sourceRange },
                displayTitle = items.first().headingText,
                volumeKey = items.first().volumeKey,
            )
            groups += group
            val groupIndex = groups.lastIndex
            items.forEach { groupIndexByChapter[it.chapterId] = groupIndex }
            i += 1
        }

        val buckets = LinkedHashMap<ConflictKey, MutableList<Int>>()
        headings.forEachIndexed { index, heading ->
            val key = keys[index] ?: return@forEachIndexed
            buckets.getOrPut(ConflictKey(heading.volumeKey, key.number, key.unit)) { ArrayList() }.add(index)
        }
        val conflicts = ArrayList<ChapterNumberConflict>()
        for ((conflictKey, indices) in buckets) {
            if (indices.size <= 1) continue
            val groupIds = indices.map { groupIndexByChapter.getValue(headings[it].chapterId) }.distinct()
            if (groupIds.size <= 1) continue
            conflicts += ChapterNumberConflict(
                volumeKey = conflictKey.volumeKey,
                numberKey = conflictKey.number,
                unit = conflictKey.unit,
                chapterIds = indices.map { headings[it].chapterId },
                headingTexts = indices.map { headings[it].headingText },
            )
        }
        return ChapterHeadingGrouping(
            groups = groups,
            conflicts = conflicts,
            logicalChapterCount = headings.size,
        )
    }
}
