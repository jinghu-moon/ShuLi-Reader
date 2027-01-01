package com.shuli.reader.data

import reader.layout.ChapterMatchView
import reader.layout.RealNovelLabel

/**
 * C08 audit candidate for one physical source line (1-based line number). Rejected candidates
 * stay visible with a reason; [accepted] is the structural decision.
 */
data class TocAuditCandidate(
    val line: Int,
    val title: String,
    val number: Int?,
    val unit: String,
    val subtitle: String,
    val kind: String,
    val spacedNumber: Boolean,
    val hasBodyAfter: Boolean,
    val accepted: Boolean,
    val reason: String,
)

data class TocAuditBoundary(
    val line: Int,
    val title: String,
    val number: Int?,
    val unit: String,
    val subtitle: String,
    val spacedNumber: Boolean,
    val kind: String,
    val volumeKey: String,
    val groupId: String,
)

data class TocAuditDisplayGroup(
    val groupId: String,
    val lines: List<Int>,
    val title: String,
    val number: Int?,
    val subtitle: String,
    val reviewConflict: Boolean,
)

data class TocAuditDiagnostic(
    val line: Int,
    val code: String,
    val detail: String,
)

data class TocAuditReport(
    val candidates: List<TocAuditCandidate>,
    val boundaries: List<TocAuditBoundary>,
    val groups: List<TocAuditDisplayGroup>,
    val diagnostics: List<TocAuditDiagnostic>,
    val rejectedFrontTocLines: List<Int>,
    val lastChapterNumber: Int?,
)

/**
 * C08 real-novel TOC auditor. Evaluates every heading-like line with number form, title
 * context, volume, front-matter density and whole-book distribution:
 *  - a dense run of short heading lines with no body after each at the front is a TOC list,
 *    not chapter structure (rejected with `front-matter-toc`);
 *  - spaced/full-width chapter numbers (e.g. "第 6950 章") are normal chapter headings;
 *  - adjacent equivalent headings with no effective body merge into one display group while
 *    keeping both source lines; same-number headings with different subtitles or with body
 *    after the first stay separate chapters and are flagged for review.
 * The report deliberately exposes raw candidates, accepted boundaries, display groups,
 * rejected lines and last number separately, so correctness is checked against the hand
 * labelled boundary set rather than the raw candidate count or the last chapter number.
 */
object RealNovelTocAuditor {
    private const val MAX_TITLE_LENGTH = 40
    private const val FRONT_REGION_LINES = 2000
    private const val DENSE_FRONT_RUN = 5
    private const val PERIOD_TAIL_REJECT = "body-reference"
    private const val FRONT_TOC_REJECT = "front-matter-toc"
    private const val MAX_NUMBER_DIGITS = 7
    private val SPECIAL_TITLES = arrayOf(
        "序章", "序言", "楔子", "引子", "前言", "后记", "尾声", "终章", "番外", "大结局", "完结感言", "附录",
    )

    private data class RawHeading(
        val lineIndex: Int,
        val title: String,
        val number: Int?,
        val unit: String,
        val subtitle: String,
        val kind: String,
        val spacedNumber: Boolean,
        val bodyReference: Boolean,
        val special: Boolean,
    )

    fun audit(lines: List<String>): TocAuditReport {
        val raw = ArrayList<RawHeading>()
        for (i in lines.indices) {
            val heading = parseHeading(i, lines[i]) ?: continue
            raw += heading
        }
        if (raw.isEmpty()) {
            return TocAuditReport(
                candidates = emptyList(),
                boundaries = emptyList(),
                groups = emptyList(),
                diagnostics = emptyList(),
                rejectedFrontTocLines = emptyList(),
                lastChapterNumber = null,
            )
        }

        // Determine which candidates have effective body text before the next candidate.
        val hasBodyAfter = BooleanArray(raw.size)
        for (j in raw.indices) {
            val from = raw[j].lineIndex + 1
            val to = if (j + 1 < raw.size) raw[j + 1].lineIndex else lines.size
            var body = false
            var k = from
            while (k < to) {
                if (lines[k].isNotBlank() && !ChapterMatchView.isTrimmable(lines[k].trim()[0])) {
                    body = true
                    break
                }
                k++
            }
            hasBodyAfter[j] = body
        }

        // Dense front-matter TOC detection: a run of >= DENSE_FRONT_RUN heading candidates
        // within the front region where no body follows the earlier headings.
        val rejectFront = BooleanArray(raw.size)
        var j = 0
        while (j < raw.size) {
            var end = j
            while (end + 1 < raw.size &&
                raw[end + 1].lineIndex == raw[end].lineIndex + 1 &&
                raw[end + 1].lineIndex < FRONT_REGION_LINES &&
                !hasBodyAfter[end] &&
                !raw[end].bodyReference &&
                !raw[end + 1].bodyReference
            ) {
                end++
            }
            if (raw[j].lineIndex < FRONT_REGION_LINES && end - j + 1 >= DENSE_FRONT_RUN) {
                for (k in j..end) rejectFront[k] = true
            }
            j = if (end > j) end + 1 else j + 1
        }

        val candidates = ArrayList<TocAuditCandidate>(raw.size)
        val acceptedRaw = ArrayList<Pair<RawHeading, Boolean>>()
        val diagnostics = ArrayList<TocAuditDiagnostic>()
        val rejectedFront = ArrayList<Int>()
        for (idx in raw.indices) {
            val h = raw[idx]
            val lineNo = h.lineIndex + 1
            val accepted: Boolean
            val reason: String
            when {
                h.bodyReference -> {
                    accepted = false
                    reason = PERIOD_TAIL_REJECT
                    diagnostics += TocAuditDiagnostic(lineNo, PERIOD_TAIL_REJECT, "line ends like a body reference, not a heading")
                }
                rejectFront[idx] -> {
                    accepted = false
                    reason = FRONT_TOC_REJECT
                    rejectedFront += lineNo
                    diagnostics += TocAuditDiagnostic(lineNo, FRONT_TOC_REJECT, "dense front-matter TOC entry without body")
                }
                else -> {
                    accepted = true
                    reason = if (h.kind == "volume") "volume-heading" else if (h.special) "special-heading" else "chapter-heading"
                }
            }
            candidates += TocAuditCandidate(
                line = lineNo,
                title = h.title,
                number = h.number,
                unit = h.unit,
                subtitle = h.subtitle,
                kind = h.kind,
                spacedNumber = h.spacedNumber,
                hasBodyAfter = hasBodyAfter[idx],
                accepted = accepted,
                reason = reason,
            )
            if (accepted) acceptedRaw += h to hasBodyAfter[idx]
        }

        // Build accepted boundaries with volume and display grouping (adjacent equivalents).
        val boundaries = ArrayList<TocAuditBoundary>()
        val groups = ArrayList<TocAuditDisplayGroup>()
        var currentVolume = ""
        var p = 0
        var groupCounter = 0
        while (p < acceptedRaw.size) {
            val (first, _) = acceptedRaw[p]
            val groupLines = ArrayList<Int>()
            val startP = p
            if (!first.special && first.number != null) {
                while (p + 1 < acceptedRaw.size) {
                    val (current, currentHasBody) = acceptedRaw[p]
                    val (next, _) = acceptedRaw[p + 1]
                    if (currentHasBody) break
                    if (next.number != first.number || next.unit != first.unit || next.subtitle != first.subtitle) break
                    if (next.special) break
                    p++
                }
            }
            val groupId = "g-$groupCounter"
            groupCounter++
            for (k in startP..p) {
                val h = acceptedRaw[k].first
                if (h.kind == "volume") currentVolume = "${h.number ?: ""}${h.unit}"
                val boundary = TocAuditBoundary(
                    line = h.lineIndex + 1,
                    title = h.title,
                    number = h.number,
                    unit = h.unit,
                    subtitle = h.subtitle,
                    spacedNumber = h.spacedNumber,
                    kind = h.kind,
                    volumeKey = if (h.kind == "volume") currentVolume else currentVolume,
                    groupId = if (k == startP) groupId else groupId,
                )
                boundaries += boundary
                groupLines += h.lineIndex + 1
            }
            groups += TocAuditDisplayGroup(
                groupId = groupId,
                lines = groupLines.toList(),
                title = first.title,
                number = first.number,
                subtitle = first.subtitle,
                reviewConflict = false,
            )
            p++
        }

        // Same number within the same volume but not merged into one display group: flag.
        val groupByNumber = LinkedHashMap<Pair<String, Int>, MutableList<Int>>()
        for ((index, group) in groups.withIndex()) {
            val number = group.number ?: continue
            val boundary = boundaries.first { it.groupId == group.groupId }
            if (boundary.kind != "chapter") continue
            groupByNumber.getOrPut(boundary.volumeKey to number) { ArrayList() }.add(index)
        }
        val conflictGroups = HashSet<Int>()
        for ((key, indices) in groupByNumber) {
            if (indices.size <= 1) continue
            for (idx in indices) conflictGroups += idx
            val lineList = indices.flatMap { groups[it].lines }
            diagnostics += TocAuditDiagnostic(
                line = lineList.min(),
                code = "same-number-conflict",
                detail = "chapter number ${key.second} appears ${indices.size} times with different subtitles or body in volume '${key.first}'",
            )
        }
        val finalGroups = groups.mapIndexed { index, group ->
            if (index in conflictGroups) group.copy(reviewConflict = true) else group
        }

        val lastNumber = boundaries.lastOrNull { it.kind == "chapter" && it.number != null }?.number
        return TocAuditReport(
            candidates = candidates,
            boundaries = boundaries,
            groups = finalGroups,
            diagnostics = diagnostics,
            rejectedFrontTocLines = rejectedFront,
            lastChapterNumber = lastNumber,
        )
    }

    private fun parseHeading(lineIndex: Int, rawLine: String): RawHeading? {
        val trimmed = trimTrimmable(rawLine)
        if (trimmed.isEmpty() || trimmed.length > MAX_TITLE_LENGTH) return null
        val norm = normalize(trimmed)
        // Special headings.
        for (special in SPECIAL_TITLES) {
            if (norm.startsWith(special)) {
                val rest = norm.substring(special.length)
                if (rest.isEmpty() || rest.startsWith("：") || rest.startsWith(":") || rest.startsWith(" ") ||
                    rest.first().let { it in '0'..'9' || it in '\u4E00'..'\u9FFF' }
                ) {
                    return RawHeading(
                        lineIndex = lineIndex,
                        title = trimmed,
                        number = null,
                        unit = "",
                        subtitle = rest.trim(),
                        kind = "special",
                        spacedNumber = false,
                        bodyReference = false,
                        special = true,
                    )
                }
            }
        }
        if (!norm.startsWith("第")) return null
        var i = 1
        var spaced = false
        while (i < norm.length && norm[i] == ' ') {
            i++
        }
        val numberStart = i
        while (i < norm.length && isNumberChar(norm[i])) i++
        if (i == numberStart || i - numberStart > MAX_NUMBER_DIGITS) return null
        val rawNumber = norm.substring(numberStart, i)
        val number = parseNumber(rawNumber) ?: return null
        val beforeSpaces = i
        while (i < norm.length && norm[i] == ' ') i++
        if (i > beforeSpaces) spaced = true
        if (i >= norm.length) return null
        val unit = norm[i]
        if (unit !in "章节回卷集部篇") return null
        i++
        val restRaw = norm.substring(i)
        val rest = trimLeadingPunctuation(restRaw)
        // A title ending in sentence period with a long tail is a body reference.
        val bodyRef = restRaw.trimEnd().endsWith("。") || restRaw.trimEnd().endsWith(".")
        val kind = when (unit) {
            '卷' -> "volume"
            else -> "chapter"
        }
        if (bodyRef) {
            return RawHeading(
                lineIndex = lineIndex,
                title = trimmed,
                number = number,
                unit = unit.toString(),
                subtitle = stripSubtitlePunctuation(rest),
                kind = kind,
                spacedNumber = spaced,
                bodyReference = true,
                special = false,
            )
        }
        // Title-context filter: chapter lines need a plausible short title (or none), not a
        // long prose sentence that merely starts with a chapter number.
        if (rest.length > 30 && rest.contains('。')) return null
        return RawHeading(
            lineIndex = lineIndex,
            title = trimmed,
            number = number,
            unit = unit.toString(),
            subtitle = stripSubtitlePunctuation(rest),
            kind = kind,
            spacedNumber = spaced,
            bodyReference = false,
            special = false,
        )
    }

    private fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            val n = ChapterMatchView.normalizeChar(ch)
            if (n == '\u3000' || n == '\u00A0' || n == '\t' || n == '\u202F' || n == '\u2007') out.append(' ') else out.append(n)
        }
        return out.toString()
    }

    private fun trimTrimmable(text: String): String {
        var s = 0
        var e = text.length
        while (s < e && ChapterMatchView.isTrimmable(text[s])) s++
        while (e > s && ChapterMatchView.isTrimmable(text[e - 1])) e--
        return text.substring(s, e)
    }

    private fun isNumberChar(ch: Char): Boolean =
        ch in '0'..'9' || ch in "零〇一二两三四五六七八九十百千"

    private fun parseNumber(text: String): Int? {
        if (text.isEmpty()) return null
        if (text.all { it in '0'..'9' }) {
            return text.toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
        }
        val digits = "零〇一二两三四五六七八九"
        var total = 0
        var current = 0
        var saw = false
        for (ch in text) {
            val digit = digits.indexOf(ch)
            if (digit >= 0) {
                current = if (ch == '两') 2 else if (digit == 0) 0 else digitsValue(ch)
                saw = true
                continue
            }
            val unit = when (ch) {
                '十' -> 10
                '百' -> 100
                '千' -> 1000
                else -> return null
            }
            saw = true
            if (current == 0 && unit == 10) current = 1
            total += current * unit
            current = 0
        }
        return if (saw) total + current else null
    }

    private fun digitsValue(ch: Char): Int = when (ch) {
        '一' -> 1
        '二' -> 2
        '三' -> 3
        '四' -> 4
        '五' -> 5
        '六' -> 6
        '七' -> 7
        '八' -> 8
        '九' -> 9
        else -> 0
    }

    private fun trimLeadingPunctuation(text: String): String {
        var s = 0
        while (s < text.length && (text[s] == ' ' || text[s] == '．' || text[s] == '.' || text[s] == '·' ||
                text[s] == ':' || text[s] == '：' || text[s] == '、' || text[s] == '-' || text[s] == '—')) s++
        return text.substring(s)
    }

    private fun stripSubtitlePunctuation(text: String): String {
        val out = StringBuilder()
        for (ch in text) {
            if (ChapterMatchView.isHorizontalSpace(ch)) continue
            if (ch.isLetterOrDigit() || ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' ||
                ch in '\u3040'..'\u30FF'
            ) out.append(ch)
        }
        return out.toString()
    }

    /** C08: diff accepted boundaries against a hand-labelled boundary set. */
    fun diffAgainstLabels(
        report: TocAuditReport,
        labels: List<RealNovelLabel>,
    ): TocAuditDiff {
        val byLine = report.boundaries.associateBy { it.line }
        val labelledLines = labels.map { it.line }.toSet()
        val missing = ArrayList<RealNovelLabel>()
        val mismatched = ArrayList<String>()
        for (label in labels) {
            val boundary = byLine[label.line]
            if (boundary == null) {
                missing += label
                continue
            }
            if (boundary.number != label.number) {
                mismatched += "line ${label.line}: expected number ${label.number}, got ${boundary.number}"
            }
            if ((label.spacer == "space") != boundary.spacedNumber) {
                mismatched += "line ${label.line}: spacer mismatch expected ${label.spacer}"
            }
        }
        val extra = report.boundaries.filter { it.line !in labelledLines }.map { it.line }
        return TocAuditDiff(missing = missing, extra = extra, mismatched = mismatched)
    }
}

data class TocAuditDiff(
    val missing: List<RealNovelLabel>,
    val extra: List<Int>,
    val mismatched: List<String>,
) {
    val isClean: Boolean get() = missing.isEmpty() && extra.isEmpty() && mismatched.isEmpty()
}
