package reader.layout

/**
 * C01: matching-only view for chapter heading detection. The view is 1:1 in UTF-16 code
 * units (full-width digits become ASCII digits, horizontal whitespace becomes ASCII space),
 * so regex match indices map back to the raw line without any offset translation. Candidate
 * tiling/length always uses the trimmed raw range.
 */
internal object ChapterMatchView {
    data class Candidate(
        val start: Int,
        val endExclusive: Int,
        val length: Int,
    )

    fun isHorizontalSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\u3000' || c == '\u00A0' || c == '\u2007' ||
            c == '\u202F' || (c != '\n' && c != '\r' && c.isWhitespace())

    fun isTrimmable(c: Char): Boolean =
        isHorizontalSpace(c) || c == '\uFEFF' || c == '\u200B' || c == '\u2060'

    /** Returns the trimmed title candidate only when 1 <= raw trimmed length <= maxTitleLength. */
    fun candidate(buf: CharArray, lineStart: Int, lineEndExclusive: Int, maxTitleLength: Int): Candidate? {
        var start = lineStart
        while (start < lineEndExclusive && isTrimmable(buf[start])) start += 1
        var end = lineEndExclusive
        while (end > start && isTrimmable(buf[end - 1])) end -= 1
        val length = end - start
        if (length <= 0 || length > maxTitleLength) return null
        return Candidate(start, end, length)
    }

    fun normalizeChar(c: Char): Char = when {
        c in '０'..'９' -> ('0'.code + (c.code - '０'.code)).toChar()
        isHorizontalSpace(c) -> ' '
        else -> c
    }

    fun normalizeCandidate(buf: CharArray, start: Int, endExclusive: Int, out: CharArray): Int {
        val length = endExclusive - start
        for (i in 0 until length) out[i] = normalizeChar(buf[start + i])
        return length
    }

    /** 1:1 normalized copy of decoded text used when selecting the best TOC rule. */
    fun normalizeText(text: String): String {
        val out = CharArray(text.length)
        for (i in text.indices) {
            val c = text[i]
            out[i] = if (c == '\n' || c == '\r') c else normalizeChar(c)
        }
        return String(out)
    }
}
