package reader.layout

/** Frozen v2 layout reference rows used by A03 and later L02 parity work. */
data class ReferenceParagraph(val index: Int, val isTitle: Boolean, val text: String)

data class ReferencePage(
    val width: Int,
    val page: Int,
    val startOffset: Int,
    val endOffset: Int,
    val lineCount: Int,
)

data class ReferenceLine(
    val width: Int,
    val page: Int,
    val line: Int,
    val paragraph: Int,
    val isTitle: Boolean,
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
)

data class ReferenceSnapshot(
    val paragraphs: List<ReferenceParagraph>,
    val pages: List<ReferencePage>,
    val lines: List<ReferenceLine>,
)

data class ReferenceDifference(
    val expected: String,
    val actual: String,
    val detail: String,
)

/** Return the first changed projection/page/line row, or null when snapshots are identical. */
fun firstReferenceDifference(expected: ReferenceSnapshot, actual: ReferenceSnapshot): ReferenceDifference? {
    fun diff(detail: String, expectedValue: Any?, actualValue: Any?) =
        ReferenceDifference(expectedValue.toString(), actualValue.toString(), detail)

    val actualParagraphs = actual.paragraphs.associateBy { it.index }
    for (p in expected.paragraphs) {
        val got = actualParagraphs[p.index]
        if (got == null) return diff("paragraph[${p.index}]", p.text, "<missing>")
        if (got.isTitle != p.isTitle) return diff("paragraph[${p.index}].isTitle", p.isTitle, got.isTitle)
        if (got.text != p.text) {
            val prefix = p.text.commonPrefixWith(got.text).length
            return diff("paragraph[${p.index}].text@$prefix", p.text, got.text)
        }
    }
    val expectedParagraphIndexes = expected.paragraphs.map { it.index }.toSet()
    for (p in actual.paragraphs) {
        if (p.index !in expectedParagraphIndexes) return diff("paragraph[${p.index}]", "<missing>", p.text)
    }

    val actualPages = actual.pages.associateBy { it.width to it.page }
    for (p in expected.pages) {
        val got = actualPages[p.width to p.page]
        val key = "page[width=${p.width},page=${p.page}]"
        if (got == null) return diff("$key.startOffset", p.startOffset, "<missing>")
        if (got.startOffset != p.startOffset) return diff("$key.startOffset", p.startOffset, got.startOffset)
        if (got.endOffset != p.endOffset) return diff("$key.endOffset", p.endOffset, got.endOffset)
        if (got.lineCount != p.lineCount) return diff("$key.lineCount", p.lineCount, got.lineCount)
    }
    val expectedPageKeys = expected.pages.map { it.width to it.page }.toSet()
    for (p in actual.pages) {
        if ((p.width to p.page) !in expectedPageKeys) return diff("page[width=${p.width},page=${p.page}]", "<missing>", p.startOffset)
    }

    val actualLines = actual.lines.associateBy { Triple(it.width, it.page, it.line) }
    for (l in expected.lines) {
        val got = actualLines[Triple(l.width, l.page, l.line)]
        val key = "line[width=${l.width},page=${l.page},line=${l.line}]"
        if (got == null) return diff("$key.endOffset", l.endOffset, "<missing>")
        if (got.paragraph != l.paragraph) return diff("$key.paragraph", l.paragraph, got.paragraph)
        if (got.isTitle != l.isTitle) return diff("$key.isTitle", l.isTitle, got.isTitle)
        if (got.startOffset != l.startOffset) return diff("$key.startOffset", l.startOffset, got.startOffset)
        if (got.endOffset != l.endOffset) return diff("$key.endOffset", l.endOffset, got.endOffset)
        if (got.text != l.text) {
            val prefix = l.text.commonPrefixWith(got.text).length
            return diff("$key.text@$prefix", l.text, got.text)
        }
    }
    val expectedLineKeys = expected.lines.map { Triple(it.width, it.page, it.line) }.toSet()
    for (l in actual.lines) {
        if (Triple(l.width, l.page, l.line) !in expectedLineKeys) {
            return diff("line[width=${l.width},page=${l.page},line=${l.line}]", "<missing>", l.endOffset)
        }
    }
    return null
}

/**
 * Frozen copy of the v2 trimming/cleaning rules. It intentionally does not call the
 * production cleaner, so a future v3 change cannot silently alter the reference.
 */
object LegacyProjection {
    data class Paragraph(val text: String, val isTitle: Boolean)

    private fun trimmable(c: Char): Boolean =
        c <= ' ' || c == '\u3000' || c == '\u00A0' || c == '\uFEFF' ||
            (c >= '\u200B' && c <= '\u200D') || c == '\u2060'

    private fun isSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\u00A0' || c == '\u3000' ||
            (c >= '\u2000' && c <= '\u200A') || c == '\u202F' || c == '\u205F'

    private fun isDropped(c: Char): Boolean =
        c < ' ' || (c >= '\u007F' && c <= '\u009F') || c == '\u00AD' ||
            (c >= '\u200B' && c <= '\u200F') || (c >= '\u202A' && c <= '\u202E') ||
            c == '\u2060' || c == '\uFEFF'

    private fun mapChar(c: Char): Char = when {
        c < '\uFF10' -> c
        c <= '\uFF19' -> (c.code - 0xFF10 + 0x30).toChar()
        c in '\uFF21'..'\uFF3A' -> (c.code - 0xFF21 + 0x41).toChar()
        c in '\uFF41'..'\uFF5A' -> (c.code - 0xFF41 + 0x61).toChar()
        else -> c
    }

    private fun isFullWidth(cp: Int): Boolean {
        if (cp in 0x4E00..0x9FFF) return true
        if (cp < 128) return false
        return when (cp) {
            in 0x2E80..0x4DFF, in 0xAC00..0xD7AF, in 0xF900..0xFAFF,
            in 0xFF01..0xFF60, in 0xFFE0..0xFFE6, in 0x20000..0x3FFFF -> true
            0x2014, 0x2025, 0x2026, 0x2018, 0x2019, 0x201C, 0x201D, 0x3000 -> true
            else -> false
        }
    }

    private fun isCjkAt(buf: CharArray, i: Int, n: Int): Boolean {
        val c = buf[i]
        if (Character.isHighSurrogate(c)) {
            return i + 1 < n && Character.isLowSurrogate(buf[i + 1]) &&
                isFullWidth(Character.toCodePoint(c, buf[i + 1]))
        }
        if (Character.isLowSurrogate(c)) {
            return i > 0 && Character.isHighSurrogate(buf[i - 1]) &&
                isFullWidth(Character.toCodePoint(buf[i - 1], c))
        }
        return isFullWidth(c.code)
    }

    private fun isAlnum(c: Char): Boolean = c < '\u2E80' && Character.isLetterOrDigit(c)

    private fun cleanSpaces(src: CharArray, offset: Int, n: Int, dst: CharArray, keepCjkSpaces: Boolean = false): Int {
        val end = offset + n
        var r = offset
        var w = 0
        while (r < end) {
            val c = src[r]
            if ((c >= '\u4E00' && c <= '\u9FFF') || (c in '!'..'~')) {
                dst[w++] = c
                r++
                continue
            }
            if (isSpace(c)) {
                var k = r + 1
                while (k < end && (isSpace(src[k]) || isDropped(src[k]))) k++
                if (w > 0 && k < end) {
                    val prevIsCjk = isCjkAt(dst, w - 1, w)
                    val nextIsCjk = if (k + 1 < end && Character.isHighSurrogate(src[k]) && Character.isLowSurrogate(src[k + 1])) {
                        isFullWidth(Character.toCodePoint(src[k], src[k + 1]))
                    } else {
                        isFullWidth(mapChar(src[k]).code)
                    }
                    if (keepCjkSpaces || (!prevIsCjk && !nextIsCjk)) dst[w++] = ' '
                }
                r = k
                continue
            }
            if (isDropped(c)) {
                r++
                continue
            }
            dst[w++] = mapChar(c)
            r++
        }
        return w
    }

    private fun cjkBefore(buf: CharArray, w: Int): Boolean {
        var j = w - 1
        while (j >= 0 && (isAlnum(buf[j]) || buf[j] == '-')) j--
        return j >= 0 && isCjkAt(buf, j, w)
    }

    private fun normalizePunct(buf: CharArray, n: Int): Int {
        var trigger = false
        var cjkTotal = 0
        var quotes = 0
        var stack: IntArray? = null
        var sp = 0
        for (i in 0 until n) {
            val c = buf[i]
            when (c) {
                '(' -> {
                    trigger = true
                    var st = stack ?: IntArray(16).also { stack = it }
                    if (sp + 2 > st.size) { st = st.copyOf(st.size * 2); stack = st }
                    st[sp++] = i
                    st[sp++] = cjkTotal
                }
                ')' -> {
                    trigger = true
                    if (sp > 0) {
                        val st = stack!!
                        val saved = st[--sp]
                        val o = st[--sp]
                        if (cjkTotal > saved) {
                            buf[o] = '（'
                            buf[i] = '）'
                        }
                    }
                }
                '"' -> { trigger = true; quotes++ }
                ',', '.', ';', ':', '!', '?', '-' -> trigger = true
                else -> if (c in '\u4E00'..'\u9FFF') cjkTotal++ else if (c >= '\u2014' && isCjkAt(buf, i, n)) cjkTotal++
            }
        }
        if (!trigger) return n
        if (quotes >= 2 && quotes % 2 == 0 && cjkTotal > 0) {
            var open = true
            for (i in 0 until n) if (buf[i] == '"') {
                buf[i] = if (open) '“' else '”'
                open = !open
            }
        }
        var r = 0
        var w = 0
        while (r < n) {
            val c = buf[r]
            when (c) {
                '.', '-' -> {
                    var e = r + 1
                    while (e < n && buf[e] == c) e++
                    val len = e - r
                    val ctx = cjkBefore(buf, w) || (e < n && isCjkAt(buf, e, n))
                    if (c == '.' && len >= 3 && ctx) {
                        repeat(maxOf(1, len / 6)) { buf[w++] = '…'; buf[w++] = '…' }
                    } else if (c == '-' && len >= 2 && ctx) {
                        repeat(maxOf(1, len / 2)) { buf[w++] = '—'; buf[w++] = '—' }
                    } else if (c == '.' && len == 1 && cjkBefore(buf, w) && !(e < n && isAlnum(buf[e]))) {
                        buf[w++] = '。'
                    } else {
                        for (m in r until e) buf[w++] = c
                    }
                    r = e
                }
                ',', ';', ':', '!', '?' -> {
                    val prev = if (w > 0) buf[w - 1] else '\u0000'
                    val next = if (r + 1 < n) buf[r + 1] else '\u0000'
                    val numeric = (c == ',' || c == ':' || c == ';') && isAlnum(prev) && isAlnum(next)
                    val urlScheme = c == ':' && r + 2 < n && buf[r + 1] == '/' && buf[r + 2] == '/'
                    if (!numeric && !urlScheme && cjkBefore(buf, w)) {
                        buf[w++] = when (c) {
                            ',' -> '，'
                            ';' -> '；'
                            ':' -> '：'
                            '!' -> '！'
                            else -> '？'
                        }
                    } else {
                        buf[w++] = c
                    }
                    r++
                }
                else -> {
                    buf[w++] = c
                    r++
                }
            }
        }
        return w
    }

    fun project(raw: String): List<Paragraph> {
        val out = ArrayList<Paragraph>()
        var first = true
        for (rawLine in raw.split('\n')) {
            val line = rawLine.removeSuffix("\r")
            var s = 0
            var e = line.length
            while (s < e && trimmable(line[s])) s++
            while (e > s && trimmable(line[e - 1])) e--
            if (s >= e) continue
            val src = line.toCharArray()
            val tmp = CharArray(e - s)
            var m = cleanSpaces(src, s, e - s, tmp, keepCjkSpaces = first)
            m = normalizePunct(tmp, m)
            if (m > 0) {
                out += Paragraph(String(tmp, 0, m), first)
                first = false
            }
        }
        return out
    }

    fun chapterText(raw: String): String = project(raw).joinToString("\n") { it.text }
}

object LegacyReference {
    val WIDTHS = intArrayOf(300, 340, 350, 420)

    private fun legacyMetrics(em: Float = 20f): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            else -> em
        }
    }

    fun capture(raw: String, widths: IntArray = WIDTHS): ReferenceSnapshot {
        val projected = LegacyProjection.project(raw)
        val chapter = projected.joinToString("\n") { it.text }.toCharArray()
        val paragraphs = projected.mapIndexed { i, p -> ReferenceParagraph(i, p.isTitle, p.text) }
        val pages = ArrayList<ReferencePage>()
        val lines = ArrayList<ReferenceLine>()
        val metrics = legacyMetrics(20f)
        for (width in widths) {
            val bodyCfg = LayoutConfig(
                fontSize = 20f,
                lineWidth = width.toFloat(),
                firstLineIndentEm = 2f,
                autoSpaceEm = 0.25f,
                align = TextAlign.JUSTIFY,
                compactPunct = true,
                elasticSqueeze = true,
                hangPunct = true,
                allowShortAsciiBreak = true,
            )
            val titleCfg = bodyCfg.copy(fontSize = 24f, firstLineIndentEm = 0f, align = TextAlign.START)
            val layouters = Layouters(
                body = ParagraphLayouter(bodyCfg, metrics),
                title = ParagraphLayouter(titleCfg, metrics),
            )
            val pageMetrics = PageMetrics(
                pageHeight = 680f,
                lineHeight = 34f,
                paragraphSpacing = 12f,
                titleLineHeight = 42f,
                titleSpacingAfter = 18f,
                widowOrphanControl = true,
            )
            val layout = ChapterLayout(
                chapter = 0,
                text = chapter,
                metrics = pageMetrics,
                layouters = layouters,
                hasTitle = projected.firstOrNull()?.isTitle == true,
            )
            val pageCount = layout.pageCount
            var lineSeq = 0
            for (pageIndex in 0 until pageCount) {
                val page = checkNotNull(layout.page(pageIndex))
                pages += ReferencePage(width, pageIndex, page.startOffset, page.endOffset, page.lines.size)
                for (pl in page.lines) {
                    val start = pl.line.startOffset
                    val end = pl.line.endOffset
                    val text = String(chapter, start, end - start)
                    lines += ReferenceLine(
                        width = width,
                        page = pageIndex,
                        line = lineSeq++,
                        paragraph = pl.paragraph,
                        isTitle = pl.isTitle,
                        startOffset = start,
                        endOffset = end,
                        text = text,
                    )
                }
            }
        }
        return ReferenceSnapshot(paragraphs, pages, lines)
    }

    fun encode(snapshot: ReferenceSnapshot): String = buildString {
        appendLine("# shuli legacy projection/layout golden v1")
        appendLine("# Generated from the frozen v2 reference at A03; do not edit by hand.")
        appendLine("@META\twidths\t${WIDTHS.joinToString(",")}")
        appendLine("@META\tfontSize\t20")
        appendLine("@META\tlineWidths\t300,340,350,420")
        appendLine("@META\tpageHeight\t680")
        appendLine("@META\tlineHeight\t34")
        appendLine("@META\tparagraphSpacing\t12")
        appendLine("@META\ttitleLineHeight\t42")
        appendLine("@META\ttitleSpacingAfter\t18")
        for (p in snapshot.paragraphs) {
            append("@PARAGRAPH\t${p.index}\t${p.isTitle}\t${p.text}\n")
        }
        for (p in snapshot.pages) {
            append("@PAGE\t${p.width}\t${p.page}\t${p.startOffset}\t${p.endOffset}\t${p.lineCount}\n")
        }
        for (l in snapshot.lines) {
            append("@LINE\t${l.width}\t${l.page}\t${l.line}\t${l.paragraph}\t${l.isTitle}\t")
            append("${l.startOffset}\t${l.endOffset}\t${l.text}\n")
        }
    }

    fun decode(encoded: String): ReferenceSnapshot {
        val paragraphs = ArrayList<ReferenceParagraph>()
        val pages = ArrayList<ReferencePage>()
        val lines = ArrayList<ReferenceLine>()
        for (raw in encoded.lineSequence()) {
            val row = raw.removeSuffix("\r")
            if (row.isBlank() || row.startsWith("#")) continue
            val cols = row.split('\t')
            when (cols[0]) {
                "@PARAGRAPH" -> paragraphs += ReferenceParagraph(
                    index = cols[1].toInt(),
                    isTitle = cols[2].toBooleanStrict(),
                    text = cols.subList(3, cols.size).joinToString("\t"),
                )
                "@PAGE" -> pages += ReferencePage(
                    width = cols[1].toInt(),
                    page = cols[2].toInt(),
                    startOffset = cols[3].toInt(),
                    endOffset = cols[4].toInt(),
                    lineCount = cols[5].toInt(),
                )
                "@LINE" -> lines += ReferenceLine(
                    width = cols[1].toInt(),
                    page = cols[2].toInt(),
                    line = cols[3].toInt(),
                    paragraph = cols[4].toInt(),
                    isTitle = cols[5].toBooleanStrict(),
                    startOffset = cols[6].toInt(),
                    endOffset = cols[7].toInt(),
                    text = cols.subList(8, cols.size).joinToString("\t"),
                )
                "@META" -> Unit
                else -> error("Unknown golden row: $row")
            }
        }
        return ReferenceSnapshot(
            paragraphs = paragraphs,
            pages = pages.sortedWith(compareBy({ it.width }, { it.page })),
            lines = lines.sortedWith(compareBy({ it.width }, { it.page }, { it.line })),
        )
    }
}
