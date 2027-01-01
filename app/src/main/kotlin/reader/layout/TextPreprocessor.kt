package reader.layout

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset
import java.util.regex.Pattern

/**
 * 导入阶段的流式文本预处理：字节流/字符流 → 干净的段落流 + 章节。
 *
 * - 单遍扫描、64K 读缓冲、缓冲内整行 **零拷贝** 切片（不再对 99.9% 行做 `System.arraycopy`）；
 * - 辅助模块已拆出至 [ChapterTitleMatcher] 与 [TextProfileAnalyzer]；
 * - 新增 [process] 的 [Reader] 重载，供重分章直接流式读取 UTF-16 章节缓存，消除 UTF-16→UTF-8→UTF-16 往返拷贝。
 */
interface PreprocessSink {
    fun onChapter(title: String, hasHeading: Boolean)
    fun onParagraph(buf: CharArray, len: Int)
}

class PreprocessedBook(
    val text: String,
    val chapterStarts: IntArray,
    val chapterTitles: List<String>,
    val chapterHasHeading: BooleanArray,
    val paragraphCount: Int,
)

class BookBuilder : PreprocessSink {
    private val text = StringBuilder()
    private var starts = IntArray(64)
    private var headings = BooleanArray(64)
    private var chapters = 0
    private val titles = ArrayList<String>()
    private var paragraphs = 0

    override fun onChapter(title: String, hasHeading: Boolean) {
        if (chapters == starts.size) {
            starts = starts.copyOf(chapters * 2)
            headings = headings.copyOf(chapters * 2)
        }
        starts[chapters] = if (text.isEmpty()) 0 else text.length + 1
        headings[chapters] = hasHeading
        chapters++
        titles += title
    }

    override fun onParagraph(buf: CharArray, len: Int) {
        if (paragraphs > 0) text.append('\n')
        text.append(buf, 0, len)
        paragraphs++
    }

    fun build() = PreprocessedBook(
        text = text.toString(),
        chapterStarts = starts.copyOf(chapters),
        chapterTitles = titles.toList(),
        chapterHasHeading = headings.copyOf(chapters),
        paragraphCount = paragraphs,
    )
}

data class PreprocessStats(
    val chars: Long,
    val paragraphs: Int,
    val chapters: Int,
    val mergedLines: Int,
    val wrapWidth: Int,
)

class TextPreprocessor(private val options: Options = Options()) {

    data class Options(
        val normalizePunctuation: Boolean = true,
        val detectChapters: Boolean = true,
        val mergeHardWraps: Boolean = true,
        val isChapterTitle: ((CharArray, Int, Int) -> Boolean)? = null,
        val tocRules: List<TocRule>? = null,
        val tocRuleId: Int? = null,
        val maxTitleLength: Int = 64,
        /** 无合格目录规则时的兜底分章字符数。 */
        val fallbackChapterChars: Int = 10_000,
        /** 内置/规则模式下单章硬上限：超长章节会在段落边界强制拆成虚拟续章（0 表示不限制）。 */
        val maxChapterChars: Int = 25_000,
        val fallbackTitle: (Int) -> String = { "第${it}节" },
    )

    class TocCandidate(val rule: TocRule, val matches: Int)

    class Profile(
        val charset: Charset,
        val columns: Boolean,
        val wrapWidth: Int,
        val fullAt: Int,
        val useIndent: Boolean,
        val explicitBreaks: Boolean,
        val prefersCrlf: Boolean = false,
        val tocRule: TocRule? = null,
        val tocPattern: Pattern? = null,
        val tocCandidates: List<TocCandidate> = emptyList(),
        val fallbackSplit: Boolean = false,
    )

    fun analyzeBytes(bytes: ByteArray, len: Int, truncated: Boolean): Profile {
        val cs = CharsetSniffer.sniff(bytes, len)
        val bomOffset = when {
            len >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> 3
            len >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> 2
            len >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> 2
            else -> 0
        }
        val text = String(bytes, bomOffset, (len - bomOffset).coerceAtLeast(0), cs)
        return analyzeDecodedText(text, cs, truncated)
    }

    /** 直接分析已解码字符序列（供重分章等内存/缓存场景跳过字节往返）。 */
    fun analyzeText(text: String, charset: Charset = Charsets.UTF_16LE, truncated: Boolean = false): Profile =
        analyzeDecodedText(text, charset, truncated)

    private fun analyzeDecodedText(text: String, cs: Charset, truncated: Boolean): Profile {
        var crlfCount = 0
        var lfCount = 0
        val colHist = IntArray(512)
        val chHist = IntArray(512)
        var nonBlank = 0
        var blank = 0
        var indented = 0
        val n = text.length
        var pos = 0
        while (pos < n && nonBlank < 4000) {
            var e = pos
            while (e < n && text[e] != '\n' && text[e] != '\r') e++
            if (e >= n && truncated) break
            var te = e
            while (te > pos && trimmable(text[te - 1])) te--
            var s = pos
            while (s < te && trimmable(text[s])) s++
            if (s >= te) blank++ else {
                nonBlank++
                var ideo = false
                for (k in pos until s) if (text[k] == '\u3000') ideo = true
                if (ideo || s - pos >= 2) indented++
                var cols = 0
                for (k in pos until te) cols += if (CjkRules.isFullWidth(text[k].code)) 2 else 1
                colHist[minOf(cols, 511)]++
                chHist[minOf(te - pos, 511)]++
            }
            pos = e
            if (pos < n) {
                if (text[pos] == '\r' && pos + 1 < n && text[pos + 1] == '\n') {
                    crlfCount++
                    pos += 2
                } else {
                    if (text[pos] == '\n') lfCount++
                    pos += 1
                }
            }
        }

        val (wCols, shareCols) = pickWrapWidth(colHist, nonBlank, 40, 3)
        val (wChars, shareChars) = pickWrapWidth(chHist, nonBlank, 20, 2)
        val useColumns = wCols > 0 && shareCols >= shareChars
        val w = if (useColumns) wCols else wChars
        val tol = if (useColumns) 3 else 2
        val indentRatio = if (nonBlank == 0) 0.0 else indented.toDouble() / nonBlank
        val blankRatio = if (nonBlank + blank == 0) 0.0 else blank.toDouble() / (nonBlank + blank)
        val toc = chooseTocRule(text, truncated, options)
        return Profile(
            charset = cs,
            columns = useColumns,
            wrapWidth = w,
            fullAt = if (w > 0) w - tol else 0,
            useIndent = indentRatio in 0.02..0.6,
            explicitBreaks = blankRatio >= 0.05 || indentRatio >= 0.02,
            prefersCrlf = crlfCount > lfCount,
            tocRule = toc.rule,
            tocPattern = toc.pattern,
            tocCandidates = toc.candidates,
            fallbackSplit = toc.fallback && options.fallbackChapterChars > 0,
        )
    }

    fun analyze(head: InputStream): Profile {
        val bytes = ByteArray(SAMPLE_LIMIT)
        var got = 0
        while (got < SAMPLE_LIMIT) {
            val r = head.read(bytes, got, SAMPLE_LIMIT - got)
            if (r < 0) break
            got += r
        }
        return analyzeBytes(bytes, got, truncated = got == SAMPLE_LIMIT)
    }

    fun process(input: InputStream, profile: Profile, sink: PreprocessSink): PreprocessStats =
        process(InputStreamReader(input, profile.charset), profile, sink)

    /** 流式字符输入处理：缓冲内整行零拷贝切片直接进入 [Run.line]。 */
    fun process(reader: Reader, profile: Profile, sink: PreprocessSink): PreprocessStats {
        val run = Run(profile, sink)
        val buf = CharArray(1 shl 16)
        var line = CharArray(512)
        var ll = 0
        var skipLF = false
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            var i = 0
            if (skipLF) {
                skipLF = false
                if (n > 0 && buf[0] == '\n') i = 1
            }
            while (i < n) {
                var j = i
                while (j < n) {
                    val c = buf[j]
                    if (c == '\n' || c == '\r') break
                    j++
                }
                val seg = j - i
                if (j < n && ll == 0) {
                    // 整行完整落在读缓冲内，直接传零拷贝切片（消除 99.9% 的行复制）
                    run.line(buf, i, seg)
                    if (buf[j] == '\r') {
                        if (j + 1 < n) j += if (buf[j + 1] == '\n') 2 else 1 else { j++; skipLF = true }
                    } else j++
                } else {
                    if (ll + seg > line.size) line = line.copyOf(maxOf(line.size * 2, ll + seg))
                    System.arraycopy(buf, i, line, ll, seg)
                    ll += seg
                    if (j < n) {
                        run.line(line, 0, ll)
                        ll = 0
                        if (buf[j] == '\r') {
                            if (j + 1 < n) j += if (buf[j + 1] == '\n') 2 else 1 else { j++; skipLF = true }
                        } else j++
                    }
                }
                i = j
            }
        }
        if (ll > 0) run.line(line, 0, ll)
        return run.finish()
    }

    fun processFile(file: File, sink: PreprocessSink): PreprocessStats {
        val profile = file.inputStream().use { analyze(it) }
        return file.inputStream().use { process(it, profile, sink) }
    }

    fun processBytes(bytes: ByteArray, sink: PreprocessSink): PreprocessStats =
        process(ByteArrayInputStream(bytes), analyze(ByteArrayInputStream(bytes)), sink)

    private class SentinelLine : CharSequence {
        var buf: CharArray = CharArray(0)
        var offset = 0
        var n = 0
        fun set(b: CharArray, start: Int, len: Int) {
            buf = b
            offset = start
            n = len
        }
        override val length: Int get() = n + 1
        override fun get(index: Int): Char = if (index == 0) '\n' else buf[offset + index - 1]
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            val sb = StringBuilder(endIndex - startIndex)
            for (k in startIndex until endIndex) sb.append(get(k))
            return sb
        }
        override fun toString(): String = subSequence(0, length).toString()
    }

    private inner class Run(private val profile: Profile, private val sink: PreprocessSink) {
        private val seq = SentinelLine()
        private val matcher = profile.tocPattern?.matcher(seq)
        private var nextFrom = 0
        private var nextTo = 0
        private var titleFrom = 0
        private var titleTo = 0
        private var sinceCut = 0
        private var curChapterTitle = ""
        private var virtualPart = 1
        private var para = CharArray(4096)
        private var paraLen = 0
        private var tmp = CharArray(4096)
        private var matchBuf = CharArray(64)
        private var titleTmp = CharArray(256)
        private var prevFull = false
        private var prevTerminal = false
        private var prevTitle = false
        private var curTitle = false
        private var chars = 0L
        private var paragraphs = 0
        private var chapters = 0
        private var merged = 0

        fun line(buf: CharArray, start: Int, len: Int) {
            chars += len + 1
            val end = start + len
            var s = start
            while (s < end && trimmable(buf[s])) s++
            var e = end
            while (e > s && trimmable(buf[e - 1])) e--
            if (s >= e) {
                flush()
                return
            }

            val title = options.detectChapters && detectTitle(buf, s, e)
            if (paraLen > 0) {
                val merge = options.mergeHardWraps && profile.fullAt > 0 && prevFull && !title && !prevTitle &&
                    !(profile.useIndent && indentedAt(buf, start, s)) &&
                    !(!profile.explicitBreaks && prevTerminal && startsDialogue(buf[s]))
                if (merge) {
                    merged++
                    if (isAsciiAlnum(para[paraLen - 1]) && isAsciiAlnum(buf[s])) append(' ')
                } else {
                    flush()
                }
            }
            if (paraLen == 0) {
                curTitle = title
                titleFrom = nextFrom
                titleTo = nextTo
            }
            appendRange(buf, s, e)

            prevFull = profile.fullAt > 0 && width(buf, start, e) >= profile.fullAt
            prevTerminal = endsTerminal(buf, s, e)
            prevTitle = title
        }

        private fun detectTitle(buf: CharArray, s: Int, e: Int): Boolean {
            val titleLength = e - s
            if (titleLength <= 0 || titleLength > options.maxTitleLength) return false
            nextFrom = 0
            nextTo = titleLength
            options.isChapterTitle?.let { return it(buf, s, e) }
            val m = matcher
            if (m != null) {
                if (matchBuf.size < titleLength) matchBuf = CharArray(maxOf(titleLength, matchBuf.size * 2))
                ChapterMatchView.normalizeCandidate(buf, s, e, matchBuf)
                seq.set(matchBuf, 0, titleLength)
                m.reset(seq)
                if (!m.find()) return false
                val from = maxOf(0, m.start() - 1)
                val to = minOf(titleLength, maxOf(0, m.end() - 1))
                if (to > from) {
                    nextFrom = from
                    nextTo = to
                }
                return true
            }
            if (profile.fallbackSplit || options.tocRules != null) return false
            return ChapterTitles.matches(buf, s, e)
        }

        private fun indentedAt(buf: CharArray, lineStart: Int, s: Int): Boolean {
            if (s - lineStart >= 2) return true
            return s - lineStart == 1 && buf[lineStart] == '\u3000'
        }

        private fun startsDialogue(c: Char) = c == '“' || c == '「' || c == '『' || c == '‘' || c == '—' || c == '"'

        private fun width(buf: CharArray, lineStart: Int, e: Int): Int {
            if (!profile.columns) return e - lineStart
            var w = 0
            for (i in lineStart until e) {
                val c = buf[i]
                w += when {
                    c < '\u0080' -> 1
                    c in '\u4E00'..'\u9FFF' -> 2
                    CjkRules.isFullWidth(c.code) -> 2
                    else -> 1
                }
            }
            return w
        }

        private fun append(c: Char) {
            if (paraLen == para.size) para = para.copyOf(para.size * 2)
            para[paraLen++] = c
        }

        private fun appendRange(buf: CharArray, s: Int, e: Int) {
            val n = e - s
            if (paraLen + n > para.size) para = para.copyOf(maxOf(para.size * 2, paraLen + n))
            System.arraycopy(buf, s, para, paraLen, n)
            paraLen += n
        }

        fun flush() {
            if (paraLen == 0) return
            if (tmp.size < paraLen) tmp = CharArray(maxOf(paraLen, tmp.size * 2))
            var m = TextCleaner.cleanSpaces(para, 0, paraLen, tmp, keepCjkSpaces = curTitle)
            if (options.normalizePunctuation) m = TextCleaner.normalizePunct(tmp, m)
            val wasTitle = curTitle
            val rawLen = paraLen
            paraLen = 0
            curTitle = false
            if (m == 0) return
            if (wasTitle) {
                val whole = titleFrom == 0 && titleTo >= rawLen
                val resolvedTitle = if (whole) String(tmp, 0, m) else cleanTitle(titleFrom, titleTo, tmp, m)
                curChapterTitle = resolvedTitle
                virtualPart = 1
                sink.onChapter(title = resolvedTitle, hasHeading = true)
                chapters++
                sinceCut = 0
            } else if (profile.fallbackSplit) {
                if (chapters == 0 || sinceCut >= options.fallbackChapterChars) {
                    chapters++
                    curChapterTitle = options.fallbackTitle(chapters)
                    virtualPart = 1
                    sink.onChapter(title = curChapterTitle, hasHeading = false)
                    sinceCut = 0
                }
            } else if (chapters == 0) {
                curChapterTitle = "前言"
                virtualPart = 1
                sink.onChapter(title = curChapterTitle, hasHeading = false)
                chapters++
            } else if (options.maxChapterChars > 0 && sinceCut >= options.maxChapterChars) {
                virtualPart++
                chapters++
                val baseTitle = curChapterTitle.ifEmpty { "第${chapters}节" }
                sink.onChapter(title = "$baseTitle（续$virtualPart）", hasHeading = false)
                sinceCut = 0
            }
            if (options.maxChapterChars > 0 && !wasTitle && m > options.maxChapterChars) {
                emitOversizedParagraph(tmp, m)
            } else {
                sink.onParagraph(tmp, m)
                sinceCut += m
                paragraphs++
            }
        }

        /** 对无换行的超长单段在句号/分号/换行边界安全切块，防止单章 OOM 与排版卡顿。 */
        private fun emitOversizedParagraph(buf: CharArray, totalLen: Int) {
            val limit = options.maxChapterChars
            var offset = 0
            var firstChunk = true
            while (offset < totalLen) {
                // 每个超长块单独成为虚拟续章，避免标点切分后剩余几个字被塞回同一章
                // 形成碎片段（同时保证单章严格不超过上限）。
                if (sinceCut >= limit || (!firstChunk && sinceCut > 0)) {
                    virtualPart++
                    chapters++
                    val baseTitle = curChapterTitle.ifEmpty { "第${chapters}节" }
                    sink.onChapter(title = "$baseTitle（续$virtualPart）", hasHeading = false)
                    sinceCut = 0
                }
                val remaining = totalLen - offset
                val takeMax = minOf(remaining, (limit - sinceCut).coerceAtLeast(1))
                var cut = offset + takeMax
                if (cut < totalLen) {
                    val searchStart = maxOf(offset + takeMax / 2, offset + 1)
                    for (k in cut - 1 downTo searchStart) {
                        val c = buf[k]
                        if (c == '。' || c == '！' || c == '？' || c == '；' || c == '!' || c == '?') {
                            cut = k + 1
                            break
                        }
                    }
                }
                val chunkLen = cut - offset
                if (offset == 0) {
                    sink.onParagraph(buf, chunkLen)
                } else {
                    val slice = CharArray(chunkLen)
                    System.arraycopy(buf, offset, slice, 0, chunkLen)
                    sink.onParagraph(slice, chunkLen)
                }
                sinceCut += chunkLen
                paragraphs++
                firstChunk = false
                offset = cut
            }
        }

        private fun cleanTitle(from: Int, to: Int, fallbackBuf: CharArray, fallbackLen: Int): String {
            val len = to - from
            if (len <= 0) return String(fallbackBuf, 0, fallbackLen)
            if (titleTmp.size < len) titleTmp = CharArray(maxOf(len, titleTmp.size * 2))
            var k = TextCleaner.cleanSpaces(para, from, len, titleTmp, keepCjkSpaces = true)
            if (options.normalizePunctuation) k = TextCleaner.normalizePunct(titleTmp, k)
            return if (k == 0) String(fallbackBuf, 0, fallbackLen) else String(titleTmp, 0, k)
        }

        fun finish(): PreprocessStats {
            flush()
            return PreprocessStats(chars, paragraphs, chapters, merged, profile.wrapWidth)
        }
    }

    companion object {
        const val SAMPLE_LIMIT = 1 shl 20
    }
}
