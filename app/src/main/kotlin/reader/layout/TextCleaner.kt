package reader.layout

/**
 * 段落级清洗的字符数组核心。不分配对象、不用正则，导入流程（[TextPreprocessor]）和
 * [TextNormalizer] 共用它。线程安全（没有共享状态）。
 */
object TextCleaner {

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\u00A0' || c == '\u3000' ||
        (c >= '\u2000' && c <= '\u200A') || c == '\u202F' || c == '\u205F'

    /** 直接丢弃的字符：控制字符、软连字符、零宽字符、方向控制符、BOM。 */
    private fun isDropped(c: Char) = c < ' ' || (c >= '\u007F' && c <= '\u009F') || c == '\u00AD' ||
        (c >= '\u200B' && c <= '\u200F') || (c >= '\u202A' && c <= '\u202E') || c == '\u2060' || c == '\uFEFF'

    /** 全角字母数字 → 半角。 */
    private fun mapChar(c: Char): Char =
        if (c < '\uFF10') c
        else if (c <= '\uFF19') (c.code - 0xFF10 + 0x30).toChar()
        else if (c in '\uFF21'..'\uFF3A') (c.code - 0xFF21 + 0x41).toChar()
        else if (c in '\uFF41'..'\uFF5A') (c.code - 0xFF41 + 0x61).toChar()
        else c

    /** 按码点判断 buf[i] 是否属于全角字符（正确区分增补平面汉字与 Emoji 代理项）。 */
    private fun isCjkAt(buf: CharArray, i: Int, n: Int): Boolean {
        val c = buf[i]
        if (Character.isHighSurrogate(c)) {
            return i + 1 < n && Character.isLowSurrogate(buf[i + 1]) &&
                CjkRules.isFullWidth(Character.toCodePoint(c, buf[i + 1]))
        }
        if (Character.isLowSurrogate(c)) {
            return i > 0 && Character.isHighSurrogate(buf[i - 1]) &&
                CjkRules.isFullWidth(Character.toCodePoint(buf[i - 1], c))
        }
        return CjkRules.isFullWidth(c.code)
    }

    private fun isAlnum(c: Char) = c < '\u2E80' && Character.isLetterOrDigit(c)

    /**
     * 第一步：空白与杂质。
     * - 丢弃控制字符、零宽字符、BOM；
     * - 全角字母数字转半角（Ａ１ → A1）；
     * - 连续空白合并成一个空格，且紧邻全角字符的空格直接去掉（除非 [keepCjkSpaces] 为 true）。
     *
     * @return dst 中的有效长度（不会超过 n）。dst 的容量至少为 n。
     */
    fun cleanSpaces(src: CharArray, n: Int, dst: CharArray, keepCjkSpaces: Boolean = false): Int =
        cleanSpaces(src, 0, n, dst, keepCjkSpaces)

    fun cleanSpaces(src: CharArray, offset: Int, n: Int, dst: CharArray, keepCjkSpaces: Boolean = false): Int {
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
                        CjkRules.isFullWidth(Character.toCodePoint(src[k], src[k + 1]))
                    } else {
                        CjkRules.isFullWidth(mapChar(src[k]).code)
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

    /** w 之前（输出区 [0, w)）是不是中文语境：紧贴全角字符，或紧贴一个西文词、而词前面是全角字符。 */
    private fun cjkBefore(buf: CharArray, w: Int): Boolean {
        var j = w - 1
        while (j >= 0 && (isAlnum(buf[j]) || buf[j] == '-')) j--
        return j >= 0 && isCjkAt(buf, j, w)
    }

    /**
     * 第二步：半角标点 → 全角，原地进行，返回新长度（只会变短或不变）。
     * 要求 buf 是一个不含换行的段落。
     */
    fun normalizePunct(buf: CharArray, n: Int): Int {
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
}
