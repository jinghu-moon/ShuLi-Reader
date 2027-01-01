package reader.layout

import java.nio.charset.Charset

object CharsetSniffer {
    private val GB18030: Charset = Charset.forName("GB18030")

    fun sniff(head: ByteArray, len: Int): Charset {
        if (len >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) return Charsets.UTF_8
        if (len >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        if (len >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        return if (isValidUtf8(head, len)) Charsets.UTF_8 else GB18030
    }

    private fun isValidUtf8(b: ByteArray, len: Int): Boolean {
        var i = 0
        while (i < len) {
            val c = b[i].toInt() and 0xFF
            val need = when {
                c < 0x80 -> 0
                c in 0xC2..0xDF -> 1
                c in 0xE0..0xEF -> 2
                c in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (i + need >= len) return true
            for (k in 1..need) if ((b[i + k].toInt() and 0xC0) != 0x80) return false
            i += need + 1
        }
        return true
    }
}

internal fun trimmable(c: Char) = c <= ' ' || c == '\u3000' || c == '\u00A0' || c == '\uFEFF' ||
    (c >= '\u200B' && c <= '\u200D') || c == '\u2060'

internal fun isAsciiAlnum(c: Char) = (c in '0'..'9') || (c in 'a'..'z') || (c in 'A'..'Z')

private fun isTerminalChar(c: Char) = c == '。' || c == '！' || c == '？' || c == '…' || c == '.' || c == '!' || c == '?'

private fun isPeriodChar(c: Char) = c == '。' || c == '.'

private fun isCloser(c: Char) = c == '”' || c == '’' || c == '」' || c == '』' || c == '）' || c == '】' ||
    c == '》' || c == '"' || c == '\'' || c == ')' || c == ']'

internal fun endsTerminal(buf: CharArray, s: Int, e: Int): Boolean {
    val last = buf[e - 1]
    if (isTerminalChar(last)) return true
    return isCloser(last) && e - 2 >= s && isTerminalChar(buf[e - 2])
}

internal fun endsPeriod(buf: CharArray, s: Int, e: Int): Boolean {
    val last = buf[e - 1]
    if (isPeriodChar(last)) return true
    return isCloser(last) && e - 2 >= s && isPeriodChar(buf[e - 2])
}

internal object ChapterTitles {
    private const val NUMERALS = "〇零一二三四五六七八九十百千万两壹贰叁肆伍陆柒捌玖拾佰仟"
    private const val UNITS = "章节回卷集部篇幕话"
    private const val FIRST_CHARS = "序楔引前后尾终番大完附"
    private val SPECIAL = arrayOf("序章", "序言", "楔子", "引子", "前言", "后记", "尾声", "终章", "番外", "大结局", "完结感言", "附录", "序")

    private fun isNumeral(c: Char) = (c in '0'..'9') || (c in '０'..'９') || NUMERALS.indexOf(c) >= 0
    private fun isSeparator(c: Char) = c == ' ' || c == '\u3000' || c == ':' || c == '：' || c == '、' ||
        c == '.' || c == '．' || c == '-' || c == '—' || c == '(' || c == '（' || c == '·'

    fun matches(buf: CharArray, s: Int, e: Int): Boolean {
        // C01: compact only for this one-line heuristic check. Horizontal whitespace is not
        // part of a heading pattern; full-width digits match as ASCII; raw text is untouched.
        val compact = CharArray((e - s).coerceAtLeast(0))
        var n = 0
        for (i in s until e) {
            val c = buf[i]
            if (ChapterMatchView.isHorizontalSpace(c)) continue
            compact[n++] = ChapterMatchView.normalizeChar(c)
        }
        val len = n
        if (len == 0 || len > 40) return false
        val c0 = compact[0]
        if (c0 == '第') {
            var j = 1
            var digits = 0
            while (j < len && digits < 12 && isNumeral(compact[j])) {
                j += 1
                digits += 1
            }
            if (digits == 0 || j >= len || UNITS.indexOf(compact[j]) < 0) return false
            return j + 1 == len || !endsPeriod(compact, 0, len)
        }
        if (FIRST_CHARS.indexOf(c0) >= 0) {
            if (len > 30 || endsPeriod(compact, 0, len)) return false
            for (w in SPECIAL) {
                if (!startsWith(compact, 0, len, w)) continue
                val after = w.length
                if (after == len) return true
                val next = compact[after]
                if (w.length == 1) {
                    if (next == '：' || next == ':') return true else continue
                }
                if (isSeparator(next) || isNumeral(next) || next == '篇') return true
            }
            return false
        }
        if (c0 == 'C' || c0 == 'c') {
            if (len >= 8 && regionEqualsIgnoreCase(compact, 0, "chapter")) {
                val d = compact[7]
                return (d in '0'..'9') || d == 'I' || d == 'V' || d == 'X' || d == 'L'
            }
            return false
        }
        if (c0 == 'P' || c0 == 'p' || c0 == 'E' || c0 == 'e') {
            return len == 8 && regionEqualsIgnoreCase(compact, 0, "prologue") ||
                len == 8 && regionEqualsIgnoreCase(compact, 0, "epilogue")
        }
        return false
    }

    private fun startsWith(buf: CharArray, s: Int, e: Int, w: String): Boolean {
        if (e - s < w.length) return false
        for (i in w.indices) if (buf[s + i] != w[i]) return false
        return true
    }

    private fun regionEqualsIgnoreCase(buf: CharArray, s: Int, w: String): Boolean {
        for (i in w.indices) if (buf[s + i].lowercaseChar() != w[i]) return false
        return true
    }
}
